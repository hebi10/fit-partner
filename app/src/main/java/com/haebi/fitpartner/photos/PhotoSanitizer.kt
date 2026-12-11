package com.haebi.fitpartner.photos

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream

private const val MAX_INPUT=8*1024*1024
internal const val MAX_PRIVATE_PNG=8*1024*1024
private const val MAX_PNG=MAX_PRIVATE_PNG
private const val MAX_DIM=1600

private fun readBounded(input:InputStream,limit:Int):ByteArray{
    val output=ByteArrayOutputStream()
    val buffer=ByteArray(8192)
    var total=0
    while(true){
        val n=input.read(buffer)
        if(n<0)break
        if(n==0){val b=input.read();if(b<0)break;total++;require(total<=limit);output.write(b)}
        else{total+=n;require(total<=limit){"File exceeds size limit"};output.write(buffer,0,n)}
    }
    return output.toByteArray()
}

/** Copy decoded pixels, not source file metadata. Bound encoded size, dimensions and allocation. */
internal object PhotoSanitizer{
    data class Sanitized(val png:ByteArray,val width:Int,val height:Int)
    fun sanitize(source:InputStream):Sanitized{
        val bytes=readBounded(source,MAX_INPUT)
        return try{sanitizeBytes(bytes)}finally{bytes.fill(0)}
    }
    private fun sanitizeBytes(bytes:ByteArray):Sanitized{
        require(bytes.isNotEmpty())
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
        require(bounds.outMimeType in setOf("image/jpeg","image/png")){"Only JPEG/PNG is accepted"}
        require(bounds.outWidth in 1..8192&&bounds.outHeight in 1..8192&&bounds.outWidth.toLong()*bounds.outHeight<=16_000_000L){"Invalid image dimensions"}
        var sample=1
        while(maxOf(bounds.outWidth,bounds.outHeight)/sample>MAX_DIM*2)sample*=2
        val orientation=runCatching{ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL)}.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val decoded=requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,BitmapFactory.Options().apply{
            inSampleSize=sample;inPreferredConfig=Bitmap.Config.ARGB_8888
        }))
        var oriented:Bitmap=decoded
        var scaled:Bitmap=decoded
        try{
            val matrix=Matrix()
            when(orientation){
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL->matrix.setScale(-1f,1f)
                ExifInterface.ORIENTATION_ROTATE_180->matrix.setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL->matrix.setScale(1f,-1f)
                ExifInterface.ORIENTATION_TRANSPOSE->{matrix.setRotate(90f);matrix.postScale(-1f,1f)}
                ExifInterface.ORIENTATION_ROTATE_90->matrix.setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE->{matrix.setRotate(-90f);matrix.postScale(-1f,1f)}
                ExifInterface.ORIENTATION_ROTATE_270->matrix.setRotate(-90f)
            }
            if(!matrix.isIdentity)oriented=Bitmap.createBitmap(decoded,0,0,decoded.width,decoded.height,matrix,true)
            val factor=minOf(1.0,MAX_DIM.toDouble()/maxOf(oriented.width,oriented.height))
            scaled=if(factor==1.0)oriented else Bitmap.createScaledBitmap(oriented,maxOf(1,(oriented.width*factor).toInt()),maxOf(1,(oriented.height*factor).toInt()),true)
            val output=ByteArrayOutputStream()
            check(scaled.compress(Bitmap.CompressFormat.PNG,100,output))
            val png=output.toByteArray()
            require(png.size in 45..MAX_PNG){"Sanitized copy exceeds limit"}
            // The shared server accepts only noninterlaced RGB/RGBA 8-bit PNG.
            require(png[24].toInt()==8&&png[25].toInt() in setOf(2,6)&&png[28].toInt()==0){"Unsupported sanitized PNG"}
            return Sanitized(png,scaled.width,scaled.height)
        }finally{
            if(scaled!==oriented&&scaled!==decoded)scaled.recycle()
            if(oriented!==decoded)oriented.recycle()
            decoded.recycle()
        }
    }
}
