package com.haebi.fitpartner.photos

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val MAX_RECORD_BYTES=12*1024*1024
private const val MAX_TOTAL_BYTES=64L*1024*1024
private val MAGIC=byteArrayOf(70,80,80,2)
private fun sha(value:ByteArray)=MessageDigest.getInstance("SHA-256").digest(value).joinToString(""){"%02x".format(it.toInt() and 255)}

/** Account-scoped debug vault. The caller must establish verified fixture identity and consent.
 * No public URLs, original file writes, cloud, general storage permission or plaintext disk cache.
 */
internal class EncryptedPhotoVault(context:Context,private val owner:String,private val namespace:String="fp-demo-encrypted-photos-v2"){
    init{
        require(owner.matches(Regex("fixture-photo-[a-f0-9]{64}")))
        require(namespace.matches(Regex("fp-demo-[a-zA-Z0-9_-]{1,100}")))
    }
    private val ownerHash=sha(owner.toByteArray(Charsets.UTF_8))
    private val directory=File(File(context.applicationContext.noBackupFilesDir,namespace),ownerHash)
    private val alias="fp-photo-v2-"+sha("$namespace:$owner".toByteArray(Charsets.UTF_8))
    private fun keystore()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
    private fun key(create:Boolean):SecretKey{
        val store=keystore()
        (store.getKey(alias,null) as? SecretKey)?.let{return it}
        check(create&&!entries().any()){"Existing vault key unavailable"}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }
    private fun path(id:String):File{
        require(id.matches(Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")))
        return File(directory,"$id.bin")
    }
    private fun entries()=directory.listFiles().orEmpty().filter{it.isFile&&it.name.matches(Regex("[a-f0-9-]{36}[.]bin"))}
    private fun aad(id:String)="fp-photo-v2:$namespace:$ownerHash:$id".toByteArray(Charsets.UTF_8)
    private fun bounded(input:InputStream):ByteArray{
        val out=ByteArrayOutputStream();val b=ByteArray(8192)
        while(true){
            val n=input.read(b);if(n<0)break
            if(n==0)throw IllegalStateException("Invalid image stream")
            require(out.size()+n<=MAX_RECORD_BYTES+64)
            out.write(b,0,n)
        }
        return out.toByteArray()
    }
    private fun encrypt(id:String,bytes:ByteArray):ByteArray{
        require(bytes.size<=MAX_RECORD_BYTES)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key(true));cipher.updateAAD(aad(id))
        val iv=cipher.iv;check(iv.size==12)
        return MAGIC+iv+cipher.doFinal(bytes)
    }
    private fun decrypt(id:String,bytes:ByteArray):ByteArray{
        require(bytes.size in 32..(MAX_RECORD_BYTES+64)&&bytes.copyOfRange(0,4).contentEquals(MAGIC))
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,bytes.copyOfRange(4,16)));cipher.updateAAD(aad(id))
        return cipher.doFinal(bytes,16,bytes.size-16)
    }
    private fun read(id:String):PhotoCopy?{
        val file=AtomicFile(path(id))
        val encoded=try{file.openRead().use(::bounded)}catch(_:java.io.FileNotFoundException){return null}
        val plain=decrypt(id,encoded)
        try{
            val j=JSONObject(plain.toString(Charsets.UTF_8))
            check(j.getInt("schema")==2&&j.getString("id")==id)
            val png=Base64.decode(j.getString("png"),Base64.NO_WRAP)
            check(png.size<=8*1024*1024&&sha(png)==j.getString("sha256"))
            val r=PrivatePhoto(id,LocalDate.parse(j.getString("date")),j.getString("memo"),j.getLong("revision"),j.getInt("width"),j.getInt("height"))
            check(r.revision>=1&&r.width in 1..1600&&r.height in 1..1600&&r.memo.length<=200)
            return PhotoCopy(r,png)
        }finally{plain.fill(0)}
    }
    private fun write(copy:PhotoCopy){
        val r=copy.record
        val bytes=JSONObject().put("schema",2).put("id",r.id).put("date",r.date.toString()).put("memo",r.memo)
            .put("revision",r.revision).put("width",r.width).put("height",r.height)
            .put("sha256",sha(copy.png)).put("png",Base64.encodeToString(copy.png,Base64.NO_WRAP)).toString().toByteArray(Charsets.UTF_8)
        val protected=try{encrypt(r.id,bytes)}finally{bytes.fill(0)}
        check(directory.isDirectory||directory.mkdirs())
        val current=entries().sumOf{it.length()}-path(r.id).takeIf{it.exists()}?.length().let{it?:0L}
        check(current+protected.size<=MAX_TOTAL_BYTES){"Vault capacity reached"}
        val atomic=AtomicFile(path(r.id));val output=atomic.startWrite()
        try{output.write(protected);atomic.finishWrite(output)}catch(e:Exception){atomic.failWrite(output);throw e}
    }
    private fun requireConsent(consent:Boolean){check(consent){"Photo consent required"}}
    fun importSelected(consent:Boolean,date:LocalDate,source:InputStream):PrivatePhoto{
        requireConsent(consent)
        val clean=PhotoSanitizer.sanitize(source)
        try{
            return synchronized(lock){
                check(entries().size<30){"Vault capacity reached"}
                val id=UUID.randomUUID().toString();check(!path(id).exists())
                val record=PrivatePhoto(id,date,"선택한 테스트 사진",1,clean.width,clean.height)
                write(PhotoCopy(record,clean.png));record
            }
        }finally{clean.png.fill(0)}
    }
    fun list(consent:Boolean):List<PrivatePhoto> = synchronized(lock){
        requireConsent(consent)
        entries().mapNotNull{file->read(file.nameWithoutExtension)?.let{copy->try{copy.record}finally{copy.png.fill(0)}}}
            .sortedWith(compareByDescending<PrivatePhoto>{it.date}.thenBy{it.id})
    }
    fun get(consent:Boolean,id:String):PhotoCopy?=synchronized(lock){requireConsent(consent);read(id)}
    fun delete(id:String,expectedRevision:Long):Boolean=synchronized(lock){
        val copy=read(id)?:return@synchronized false
        try{
            if(copy.record.revision!=expectedRevision)return@synchronized false
            AtomicFile(path(id)).delete();!path(id).exists()
        }finally{copy.png.fill(0)}
    }
    /** Explicit owner purge can remove unreadable encrypted files after key loss or consent withdrawal. */
    fun purgeAll():Boolean=synchronized(lock){
        if(directory.exists()&&!directory.deleteRecursively())return@synchronized false
        val store=keystore();if(store.containsAlias(alias))store.deleteEntry(alias)
        !directory.exists()&&!store.containsAlias(alias)
    }
    private companion object{val lock=Any()}
}
