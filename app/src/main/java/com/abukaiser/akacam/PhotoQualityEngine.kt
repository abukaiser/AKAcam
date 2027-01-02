package com.abukaiser.akacam

import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
                              bytes: ByteArray? = null, rotation: Int = 0, existing: File? = null): Uri {
    val original = existing ?: File.createTempFile("aka-original-", ".jpg", context.cacheDir)
    var enhanced: File? = null
    try {
        if (bytes != null) {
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
        if (enhance) enhanced = enhanceJpeg(context, original)
        val source = enhanced ?: original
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

private fun enhanceJpeg(context: Context, original: File): File? {
    var bitmap: Bitmap? = null
    var output: File? = null
    try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(original.absolutePath, bounds)
        val pixels = bounds.outWidth.toLong() * bounds.outHeight
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        // Leave ample headroom on Android 10 and older/low-memory models.
        val runtime = Runtime.getRuntime()
        val available = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        if (pixels <= 0 || pixels * 4 > minOf(available / 3, manager.memoryClass.toLong() * 1024 * 1024 / 3)) return null
        bitmap = BitmapFactory.decodeFile(original.absolutePath, BitmapFactory.Options().apply {
            inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: return null
        val image = bitmap
        val width = image.width; val height = image.height
        if (width < 3 || height < 3) return null
        var top = IntArray(width); var mid = IntArray(width); var bottom = IntArray(width)
        val row = IntArray(width); val neighbors = IntArray(8)
        image.getPixels(top,0,width,0,0,width,1)
        image.getPixels(mid,0,width,0,1,width,1)
        for (y in 1 until height-1) {
            image.getPixels(bottom,0,width,0,y+1,width,1)
            row[0] = mid[0]; row[width-1] = mid[width-1]
            for (x in 1 until width-1) {
                neighbors[0]=top[x-1];neighbors[1]=top[x];neighbors[2]=top[x+1]
                neighbors[3]=mid[x-1];neighbors[4]=mid[x+1]
                neighbors[5]=bottom[x-1];neighbors[6]=bottom[x];neighbors[7]=bottom[x+1]
                row[x]=detailPixel(mid[x],neighbors)
            }
            image.setPixels(row,0,width,0,y,width,1)
            val old=top;top=mid;mid=bottom;bottom=old
        }
        val file = File.createTempFile("aka-detail-", ".jpg", context.cacheDir)
        output = file
        check(file.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 98, it) })
        val inputExif = ExifInterface(original.absolutePath)
        val exif = ExifInterface(file.absolutePath)
        for (tag in listOf("Orientation","Make","Model","DateTime","DateTimeOriginal","DateTimeDigitized",
            "SubSecTime","SubSecTimeOriginal","SubSecTimeDigitized","ExposureTime","FNumber","PhotographicSensitivity",
            "ISOSpeedRatings","FocalLength","FocalLengthIn35mmFilm","WhiteBalance","Flash","ExposureBiasValue",
            "MeteringMode","GPSLatitude","GPSLatitudeRef","GPSLongitude","GPSLongitudeRef","GPSAltitude",
            "GPSAltitudeRef","GPSDateStamp","GPSTimeStamp","GPSProcessingMethod")) {
            inputExif.getAttribute(tag)?.let { exif.setAttribute(tag,it) }
        }
        exif.saveAttributes()
        output = null
        return file
    } catch (_: Exception) {
        return null
    } catch (_: OutOfMemoryError) {
        return null
    } finally {
        bitmap?.recycle()
        output?.delete()
    }
}
