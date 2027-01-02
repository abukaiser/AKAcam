package com.abukaiser.akacam

import android.content.ContentValues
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

// Use the same full-resolution, memory-bounded computational pipeline as Smart photo.
// Only one JPEG is published, even if no additional exposure passes alignment.
internal fun processNightBurst(activity: ComponentActivity,frames: List<NightFrame>,name: String): NightResult {
    val result=saveComputationalPhoto(activity,frames,name+"_night.jpg",true)
    return NightResult(result.uri,result.used,frames.size,result.width,result.height)
}

// Fast Night preserves original dimensions and metadata; no burst or alignment pass.
internal fun processFastNight(activity:ComponentActivity,original:File,name:String):Pair<Uri,Boolean> {
    val enhanced=renderFastPhoto(activity,original,SelfieOptions(),night=true)
    try {
        val source=enhanced ?: original
        val uri=persistNightFile(activity,name) { output -> source.inputStream().use { it.copyTo(output) } }
        return uri to (enhanced!=null)
    } finally { enhanced?.delete() }
}
