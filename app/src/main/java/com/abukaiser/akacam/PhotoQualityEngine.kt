package com.abukaiser.akacam

import android.content.ContentValues
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.media.ExifInterface
import android.net.Uri
import android.provider.MediaStore
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraInfo
import java.io.File
import java.util.concurrent.Future
import kotlin.math.abs

// Respect the public camera HAL: unsupported requests must never be forced.
@androidx.annotation.OptIn(markerClass = [ExperimentalCamera2Interop::class])
internal fun preparePhotoProcessing(info: CameraInfo?, control: CameraControl?, motion: Boolean): Future<*>? {
    if (info == null || control == null) return null
    return runCatching {
        val camera = Camera2CameraInfo.from(info)
        val options = CaptureRequestOptions.Builder()
        if (camera.getCameraCharacteristic(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
                ?.contains(CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY) == true)
            options.setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
        if (camera.getCameraCharacteristic(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
                ?.contains(CaptureRequest.EDGE_MODE_HIGH_QUALITY) == true)
            options.setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
        if (camera.getCameraCharacteristic(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES)
                ?.contains(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY) == true)
            options.setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY)
        if (camera.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
                ?.contains(CaptureRequest.CONTROL_AWB_MODE_AUTO) == true)
            options.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
        if (motion) {
            val range = camera.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?.firstOrNull { it.lower == 30 && it.upper == 30 }
            if (range != null) options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
        }
        Camera2CameraControl.from(control).setCaptureRequestOptions(options.build())
    }.getOrNull()
}

@androidx.annotation.OptIn(markerClass = [ExperimentalCamera2Interop::class])
internal fun resetPhotoProcessing(control: CameraControl?) {
    if (control != null) runCatching { Camera2CameraControl.from(control).clearCaptureRequestOptions() }
}

internal fun saveQualityPhoto(context: Context, name: String, enhance: Boolean,
                              bytes: ByteArray? = null, rotation: Int = 0, existing: File? = null,selfie:SelfieOptions=SelfieOptions(),
                              fast:Boolean=false,onFastFallback:()->Unit={}): Uri {
    val original = existing ?: File.createTempFile("aka-original-", ".jpg", context.cacheDir)
    var enhanced: File? = null
    try {
        if (bytes != null) {
            writeFullPhotoJpeg(original,bytes,rotation)
        }
        if (enhance) {
            enhanced=if(fast) renderFastPhoto(context,original,selfie) else renderComputationalPhoto(context,listOf(NightFrame(original)),false,selfie)?.file
            if(fast && enhanced==null) onFastFallback()
        }
        val source = enhanced ?: original
        if(selfie.mirror) mirrorSelfieFile(source)
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AKAcam")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }) ?: error("Could not create photo")
        try {
            resolver.openOutputStream(uri)?.use { out -> source.inputStream().use { it.copyTo(out) } }
                ?: error("Could not save photo")
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) > 0)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    } finally {
        enhanced?.delete()
        original.delete()
    }
}

// A small bilateral filter with a hard edge threshold. A flat pixel remains unchanged,
// strong edges are excluded, and chroma is smoothed more than luminance.
internal fun detailPixel(center: Int, neighbors: IntArray): Int {
    fun luma(p: Int): Int = (77 * ((p shr 16) and 255) + 150 * ((p shr 8) and 255) + 29 * (p and 255)) shr 8
    val cy = luma(center)
    val cr = (center shr 16) and 255
    val cg = (center shr 8) and 255
    val cb = center and 255
    var total = 4
    var rr = cr * 4
    var gg = cg * 4
    var bb = cb * 4
    for (p in neighbors) {
        val d = abs(luma(p) - cy)
        val r = (p shr 16) and 255
        val g = (p shr 8) and 255
        val b = p and 255
        if (d > 18 || maxOf(abs(r-cr), abs(g-cg), abs(b-cb)) > 42) continue
        val w = if (d < 8) 2 else 1
        total += w; rr += r*w; gg += g*w; bb += b*w
    }
    val r = rr / total; val g = gg / total; val b = bb / total
    val averageLuma = (77*r + 150*g + 29*b) shr 8
    // Retain 75% of original luma, 50% of original chroma; no sharpening halos.
    val delta = (cy - averageLuma) / 4
    fun channel(a: Int, v: Int) = ((a + v) / 2 + delta).coerceIn(0,255)
    return (0xff shl 24) or (channel(cr,r) shl 16) or (channel(cg,g) shl 8) or channel(cb,b)
}


internal fun writeFullPhotoJpeg(original: File, bytes: ByteArray, rotation: Int) {
    original.writeBytes(bytes)
    // CameraX reports rotation independently of viewport crop. Keep full JPEG data and EXIF.
    val exif = ExifInterface(original.absolutePath)
    val orientation = when (rotation) { 90 -> 6; 180 -> 3; 270 -> 8; else -> 1 }
    val old = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)
    if (old != orientation && old !in listOf(2,4,5,7)) {
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
        exif.saveAttributes()
    }
}
