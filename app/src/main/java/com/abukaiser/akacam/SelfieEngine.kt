package com.abukaiser.akacam

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.media.FaceDetector
import java.io.File
import kotlin.math.roundToInt

internal data class SelfieOptions(val enabled:Boolean=false,val mirror:Boolean=false,val beauty:Int=0,val frontCamera:Boolean=false)
internal data class FaceMask(val x:Float,val y:Float,val rx:Float,val ry:Float) {
    fun weight(px:Float,py:Float):Float {
        val dx=(px-x)/rx;val dy=(py-y)/ry
        val d=dx*dx+dy*dy
        return ((1f-d)/.45f).coerceIn(0f,1f)
    }
}

internal fun mirrorSelfieOrientation(o:Int):Int=when(o) {
    1->2;2->1;3->4;4->3;5->6;6->5;7->8;8->7;else->2
}
internal fun rawFaceMask(face:FaceMask,o:Int):FaceMask {
    val (x,y)=when(o) {
        2->1f-face.x to face.y
        3->1f-face.x to 1f-face.y
        4->face.x to 1f-face.y
        5->face.y to face.x
        6->face.y to 1f-face.x
        7->1f-face.y to 1f-face.x
        8->1f-face.y to face.x
        else->face.x to face.y
    }
    return if(o in 5..8) FaceMask(x,y,face.ry,face.rx) else FaceMask(x,y,face.rx,face.ry)
}

internal fun mirrorSelfieFile(file:File) {
    val exif=ExifInterface(file.absolutePath)
    exif.setAttribute(ExifInterface.TAG_ORIENTATION,mirrorSelfieOrientation(exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,1)).toString())
    exif.saveAttributes()
}

// Local, bounded face detection. No identity recognition or network calls.
internal fun detectSelfieFaces(bitmap:Bitmap):List<FaceMask> {
    var scaled:Bitmap?=null
    var rgb:Bitmap?=null
    try {
        val scale=minOf(1f,640f/maxOf(bitmap.width,bitmap.height))
        val w=((bitmap.width*scale).roundToInt()/2*2).coerceAtLeast(2)
        val h=(bitmap.height*scale).roundToInt().coerceAtLeast(2)
        val small=Bitmap.createScaledBitmap(bitmap,w,h,true)
        scaled=small
        val input=small.copy(Bitmap.Config.RGB_565,false) ?: return emptyList()
        rgb=input
        val faces=arrayOfNulls<FaceDetector.Face>(3)
        val count=FaceDetector(w,h,faces.size).findFaces(input,faces)
        return (0 until count).mapNotNull { i ->
            val f=faces[i] ?: return@mapNotNull null
            val d=f.eyesDistance()
            if(f.confidence()<.45f || d<10f) return@mapNotNull null
            val p=android.graphics.PointF()
            f.getMidPoint(p)
            FaceMask((p.x/w).coerceIn(0f,1f),((p.y+d*.43f)/h).coerceIn(0f,1f),
                (d*1.28f/w).coerceIn(.02f,.65f),(d*1.65f/h).coerceIn(.02f,.65f))
        }
    } catch(_:Exception){return emptyList()}
    catch(_:OutOfMemoryError){return emptyList()}
    finally {
        if(rgb!==scaled && rgb!==bitmap)rgb?.recycle()
        if(scaled!==bitmap)scaled?.recycle()
    }
}

internal fun detectSelfieMasks(file:File):List<FaceMask> = try {
    val o=ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION,1)
    val image=ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder,info,_ ->
        decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
        val s=info.size
        val scale=minOf(1f,640f/maxOf(s.width,s.height))
        decoder.setTargetSize((s.width*scale).roundToInt().coerceAtLeast(2),(s.height*scale).roundToInt().coerceAtLeast(2))
    }
    try { detectSelfieFaces(image).map{rawFaceMask(it,o)} } finally { image.recycle() }
} catch(_:Exception){emptyList()} catch(_:OutOfMemoryError){emptyList()}

internal fun selfieFaceNeedsBracket(file:File):Boolean {
    val masks=detectSelfieMasks(file)
    if(masks.isEmpty())return false
    val b=BitmapFactory.decodeFile(file.absolutePath,BitmapFactory.Options().apply{inSampleSize=8}) ?: return false
    try {
        val p=IntArray(b.width*b.height)
        b.getPixels(p,0,b.width,0,0,b.width,b.height)
        return masks.any { mask ->
            var n=0;var dark=0;var bright=0
            for(y in 0 until b.height) for(x in 0 until b.width) {
                if(mask.weight(x.toFloat()/b.width,y.toFloat()/b.height)<.65f)continue
                val l=smartLuma(p[y*b.width+x]);n++
                if(l<85)dark++
                if(l>=215)bright++
            }
            n>20 && dark>n/8 && bright>n/30
        }
    } finally { b.recycle() }
}

// Conservative local shadow lift and cool-cast correction without clipping or changing face shape.
internal fun selfieTonePixel(p:Int,weight:Float):Int {
    if(weight<=0f)return p
    val y=smartLuma(p)
    if(y<=8 || y>=247)return p
    val r=(p ushr 16) and 255;val g=(p ushr 8) and 255;val b=p and 255
    val shadow=.48f*y*(1f-y/255f)*(1f-y/255f)*weight
    val warm=(if(b>r) 4f else if(r-b<18) 2f else .5f)*weight*(minOf(y,255-y)/64f).coerceIn(0f,1f)
    val lift=shadow.coerceAtMost((255-maxOf(r,g,b)).toFloat()*.7f)
    fun c(v:Float)=v.roundToInt().coerceIn(0,255)
    return (p and 0xff000000.toInt()) or (c(r+lift+warm) shl 16) or (c(g+lift) shl 8) or c(b+lift-warm)
}
