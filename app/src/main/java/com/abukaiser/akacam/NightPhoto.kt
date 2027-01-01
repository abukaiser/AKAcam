package com.abukaiser.akacam

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import java.io.File

private fun persistNightFile(activity: ComponentActivity, name: String, write: (java.io.OutputStream) -> Unit): Uri {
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

internal fun enhanceNightPhoto(activity: ComponentActivity, file: File, name: String): Uri {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.isMutableRequired = true
        val (w,h) = boundedPhotoSize(info.size.width, info.size.height, 4096)
        decoder.setTargetSize(w,h)
    }
    try {
        val w = bitmap.width; val h = bitmap.height
        val sample = IntArray(w)
        var total = 0L; var count = 0
        val step = (w / 80).coerceAtLeast(1)
        for (row in 0 until h step (h / 80).coerceAtLeast(1)) {
            bitmap.getPixels(sample,0,w,0,row,w,1)
            for (x in 0 until w step step) { total += luma(sample[x]); count++ }
        }
        val tone = nightTone((total / count.coerceAtLeast(1)).toInt())
        var current = IntArray(w); var previous = IntArray(w); var next = IntArray(w)
        val result = IntArray(w)
        bitmap.getPixels(current,0,w,0,0,w,1)
        current.copyInto(previous)
        for (y in 0 until h) {
            if (y+1 < h) bitmap.getPixels(next,0,w,0,y+1,w,1) else current.copyInto(next)
            for (x in 0 until w) result[x] = nightPixel(current[x],current[(x-1).coerceAtLeast(0)],
                current[(x+1).coerceAtMost(w-1)],previous[x],next[x],tone)
            bitmap.setPixels(result,0,w,0,y,w,1)
            val old = previous; previous = current; current = next; next = old
        }
        return persistNightFile(activity,name + "_enhanced") { output ->
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 98, output)) { "Night JPEG encoding failed" }
        }
    } finally { bitmap.recycle() }
}
