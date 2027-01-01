package com.abukaiser.akacam

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import java.io.File

internal fun persistNightFile(activity: ComponentActivity, name: String, write: (java.io.OutputStream) -> Unit): Uri {
    val resolver = activity.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name + ".jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AKAcam")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }) ?: error("No photo destination")
    try {
        resolver.openOutputStream(uri)?.use(write) ?: error("No photo stream")
        check(resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) == 1)
        return uri
    } catch(e: Throwable) {
        runCatching { resolver.delete(uri,null,null) }
        throw e
    }
}

internal fun preserveNightOriginal(activity: ComponentActivity, file: File, name: String): Uri =
    persistNightFile(activity, name + "_original") { output -> file.inputStream().use { it.copyTo(output) } }


internal data class NightFrame(val file: File, val bracket: Boolean=false)
internal data class NightResult(val uri: Uri, val used: Int, val total: Int, val width: Int, val height: Int)

private fun decodeNight(file: File, maxEdge: Int): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder,info,_ ->
        decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.isMutableRequired=true
        val (w,h)=boundedPhotoSize(info.size.width,info.size.height,maxEdge)
        decoder.setTargetSize(w,h)
    }

private fun thumbnailLuma(bitmap: Bitmap,w: Int,h: Int): IntArray {
    val small=Bitmap.createScaledBitmap(bitmap,w,h,true)
    try {
        val pixels=IntArray(w*h);small.getPixels(pixels,0,w,0,0,w,h)
        return IntArray(pixels.size){luma(pixels[it])}
    } finally { if(small!==bitmap) small.recycle() }
}

internal fun processNightBurst(activity: ComponentActivity,frames: List<NightFrame>,name: String): NightResult {
    require(frames.isNotEmpty())
    val memory=activity.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
    // Keep three decoded images + bounded per-pixel weights within typical Android heap sizes.
    val edge=when { memory.isLowRamDevice || memory.memoryClass<128 -> 1440
        memory.memoryClass<192 -> 1920; memory.memoryClass<256 -> 2304
        memory.memoryClass<384 -> 3072; else -> 4096 }
    val reference=decodeNight(frames.first().file,edge)
    var output: Bitmap?=null
    try {
        val w=reference.width;val h=reference.height
        val running=reference.copy(Bitmap.Config.ARGB_8888,true) ?: error("Could not allocate night output")
        output=running
        val tw=if(w>=h) 160 else (160f*w/h).toInt().coerceAtLeast(16)
        val th=if(h>=w) 160 else (160f*h/w).toInt().coerceAtLeast(16)
        val refThumb=thumbnailLuma(reference,tw,th)
        val counts=ByteArray(w*h){1}
        val refRow=IntArray(w);val runRow=IntArray(w);val candidateRow=IntArray(w)
        var used=1
        for(frame in frames.drop(1)) {
            val candidate=runCatching { decodeNight(frame.file,edge) }.getOrNull() ?: continue
            try {
                if(candidate.width!=w || candidate.height!=h) continue
                val thumb=thumbnailLuma(candidate,tw,th)
                val gain=nightExposureGain(refThumb,thumb)
                val normalized=IntArray(thumb.size){(thumb[it]*gain).toInt().coerceIn(0,255)}
                val shift=nightAlignment(refThumb,normalized,tw,th)
                // Reject low-confidence or excessive-motion frames instead of smearing the scene.
                if(shift.error>.49f || kotlin.math.abs(shift.x)>7 || kotlin.math.abs(shift.y)>7) continue
                val dx=(shift.x.toFloat()*w/tw).toInt();val dy=(shift.y.toFloat()*h/th).toInt()
                var accepted=0L
                for(y in maxOf(0,-dy) until minOf(h,h-dy)) {
                    reference.getPixels(refRow,0,w,0,y,w,1);running.getPixels(runRow,0,w,0,y,w,1)
                    candidate.getPixels(candidateRow,0,w,0,y+dy,w,1)
                    for(x in maxOf(0,-dx) until minOf(w,w-dx)) {
                        val i=y*w+x;val count=counts[i].toInt().coerceAtLeast(1)
                        val fused=nightFusePixel(refRow[x],runRow[x],candidateRow[x+dx],gain,count,frame.bracket)
                        if(fused!=null) {runRow[x]=fused;counts[i]=(count+1).toByte();accepted++}
                    }
                    running.setPixels(runRow,0,w,0,y,w,1)
                }
                if(accepted>w.toLong()*h/10) used++
            } finally { candidate.recycle() }
        }
        val histogram=IntArray(256)
        val row=IntArray(w)
        for(y in 0 until h step maxOf(1,h/120)) {
            running.getPixels(row,0,w,0,y,w,1)
            for(x in 0 until w step maxOf(1,w/120)) histogram[luma(row[x])]++
        }
        val total=histogram.sum()
        fun percentile(f:Double):Int {
            var sum=0
            for(i in histogram.indices) {sum+=histogram[i];if(sum>=total*f) return i}
            return 255
        }
        val tone=nightAdaptiveTone(percentile(.5),percentile(.95))
        var current=IntArray(w);var previous=IntArray(w);var next=IntArray(w)
        running.getPixels(current,0,w,0,0,w,1);current.copyInto(previous)
        for(y in 0 until h) {
            if(y+1<h) running.getPixels(next,0,w,0,y+1,w,1) else current.copyInto(next)
            for(x in 0 until w) row[x]=nightCleanPixel(current[x],current[(x-1).coerceAtLeast(0)],
                current[(x+1).coerceAtMost(w-1)],previous[x],next[x],tone)
            running.setPixels(row,0,w,0,y,w,1)
            val old=previous;previous=current;current=next;next=old
        }
        val uri=persistNightFile(activity,name+"_night") { stream ->
            check(running.compress(Bitmap.CompressFormat.JPEG,98,stream)) { "Night JPEG encoding failed" }
        }
        return NightResult(uri,used,frames.size,w,h)
    } finally {output?.recycle();reference.recycle()}
}

