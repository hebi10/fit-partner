package com.haebi.fitpartner.records

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal fun accountHash(uid:String):String{
    require(uid.isNotBlank()&&uid.length<=128)
    return MessageDigest.getInstance("SHA-256").digest(("fp-records-v1:"+uid).toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it.toInt() and 255)}
}
internal class RecordCipher(private val owner:String){
    init{require(owner.matches(Regex("[a-f0-9]{64}")))}
    private val alias="fp-private-records-v1-$owner"
    private fun store()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
    private fun key(allowCreate:Boolean):SecretKey{
        (store().getKey(alias,null) as? SecretKey)?.let{return it}
        check(allowCreate){"Existing record key unavailable"}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }
    private fun aad(slot:String,revision:Long):ByteArray{
        require(slot.matches(Regex("[a-f0-9-]{36}"))&&revision>=1)
        return "fp-private-record-v1:$owner:$slot:$revision".toByteArray(Charsets.UTF_8)
    }
    fun encrypt(slot:String,revision:Long,raw:String,allowCreate:Boolean):ByteArray{
        val bytes=raw.toByteArray(Charsets.UTF_8)
        try{
            require(bytes.size in 1..16_384)
            val c=Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE,key(allowCreate));c.updateAAD(aad(slot,revision))
            check(c.iv.size==12)
            return byteArrayOf(1)+c.iv+c.doFinal(bytes)
        }finally{bytes.fill(0)}
    }
    fun decrypt(row:PrivateRecordRow):String{
        require(row.owner==owner&&row.encrypted.size in 30..16_413&&row.encrypted[0]==1.toByte())
        val c=Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,row.encrypted.copyOfRange(1,13)))
        c.updateAAD(aad(row.slot,row.revision))
        val bytes=c.doFinal(row.encrypted,13,row.encrypted.size-13)
        try{return bytes.toString(Charsets.UTF_8)}finally{bytes.fill(0)}
    }
    fun destroyKey(){val ks=store();if(ks.containsAlias(alias))ks.deleteEntry(alias);check(!store().containsAlias(alias))}
}
