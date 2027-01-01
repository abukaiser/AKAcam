package com.abukaiser.akacam

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

internal data class NativePhotoMode(val cameraId: String, val jpeg: Size, val preview: Size, val maximumSensor: Boolean,
    val sensorOrientation: Int, val front: Boolean, val afModes: IntArray)
internal data class PhotoCapabilities(val regular: Size?, val largest: Size?, val native: NativePhotoMode?,
    val activeId: String="", val diagnostic: String="Camera capability scan pending")

private fun Size.pixels() = width.toLong() * height
private fun maxJpeg(map: StreamConfigurationMap?, high: Boolean): Size? {
    if (map == null) return null
    val normal = runCatching { map.getOutputSizes(ImageFormat.JPEG).orEmpty().toList() }.getOrDefault(emptyList())
    val slow = if (high) runCatching { map.getHighResolutionOutputSizes(ImageFormat.JPEG).orEmpty().toList() }.getOrDefault(emptyList()) else emptyList()
    return (normal + slow).maxByOrNull { it.pixels() }
}
private fun previewSize(map: StreamConfigurationMap?): Size? =
    runCatching { map?.getOutputSizes(ImageFormat.YUV_420_888)?.filter {
        maxOf(it.width,it.height)<=1920 && minOf(it.width,it.height)>=240
    }?.minByOrNull { abs(it.pixels() - 640L * 480L) } }.getOrNull()

private data class LensReport(val id:String,val facing:Int?,val regular:Size?,val largest:Size?,
    val mode:NativePhotoMode?,val text:String)

@SuppressLint("NewApi")
private fun scanLens(id:String, c:CameraCharacteristics):LensReport {
    val standardMap=c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
    val regular=maxJpeg(standardMap,false)
    val high=maxJpeg(standardMap,true)
    val maxMap=if(Build.VERSION.SDK_INT>=31) runCatching {
        c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
    }.getOrNull() else null
    val maximum=maxJpeg(maxMap,true)
    val ultra=Build.VERSION.SDK_INT>=31 && c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
        ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR)==true
    val pixelMode=Build.VERSION.SDK_INT>=31 && runCatching {
        c.availableCaptureRequestKeys?.contains(CaptureRequest.SENSOR_PIXEL_MODE)==true
    }.getOrDefault(false)
    val facing=c.get(CameraCharacteristics.LENS_FACING)
    val preview=previewSize(standardMap)
    val candidates=listOfNotNull(high?.let {it to false},maximum?.takeIf{ultra || pixelMode}?.let{it to true})
        .sortedByDescending {it.first.pixels()}
    val largest=listOfNotNull(high,maximum).maxByOrNull { it.pixels() }
    // A non-4:3 advertised JPEG is still a genuine sensor output. Preview may differ.
    val native=candidates.firstOrNull{(jpeg,_)->jpeg.pixels()>=20_000_000L && preview!=null}?.let{(jpeg,maxMode)->
        NativePhotoMode(id,jpeg,requireNotNull(preview),maxMode,c.get(CameraCharacteristics.SENSOR_ORIENTATION)?:0,
            facing==CameraCharacteristics.LENS_FACING_FRONT,c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?:intArrayOf())
    }
    fun desc(size:Size?)=size?.let { "${it.width}×${it.height} ("+megapixelLabel(it)+")" } ?: "not reported"
    val pixels=c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
    val maxPixels=if(Build.VERSION.SDK_INT>=31) runCatching {c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE_MAXIMUM_RESOLUTION)}.getOrNull() else null
    val facingLabel=when(facing){CameraCharacteristics.LENS_FACING_BACK->"rear";CameraCharacteristics.LENS_FACING_FRONT->"front";else->"other"}
    val lines=listOf("Camera ID "+id+" · "+facingLabel,
        "Standard JPEG: "+desc(regular),"Including slow JPEG: "+desc(high),"Maximum sensor JPEG: "+desc(maximum),
        "Pixel array: "+desc(pixels),"Maximum pixel array: "+desc(maxPixels),
        "Ultra-high-resolution flag: "+ultra+", pixel-mode request: "+pixelMode,
        "Metering YUV: "+desc(preview),"Physical IDs: "+c.physicalCameraIds.sorted().joinToString(", ").ifBlank{"none listed"},
        "Native capture candidate: "+desc(native?.jpeg))
    return LensReport(id,facing,regular,largest,native,lines.joinToString("\n"))
}

@OptIn(ExperimentalCamera2Interop::class)
internal fun inspectPhotoCapabilities(context: Context,info: CameraInfo): PhotoCapabilities {
    val activeId=Camera2CameraInfo.from(info).cameraId
    val manager=context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    val ids=(listOf(activeId)+runCatching { manager.cameraIdList.toList() }.getOrDefault(emptyList())).distinct()
    val reports=ids.mapNotNull { id->runCatching{scanLens(id,manager.getCameraCharacteristics(id))}.getOrNull() }
    val active=reports.firstOrNull{it.id==activeId}
    // Only publicly openable camera IDs and the same facing direction. Alternate
    // optics are explicitly labeled in the UI rather than secretly replacing the preview.
    val eligible=if(active?.facing==null) listOfNotNull(active?.mode) else reports.filter{it.facing==active.facing}.mapNotNull{it.mode}
    val native=eligible.sortedWith(compareByDescending<NativePhotoMode>{it.jpeg.pixels()}.thenBy{it.cameraId!=activeId}).firstOrNull()
    val diag="AKAcam camera capability report\nDevice: "+Build.MANUFACTURER+" "+Build.MODEL+" · Android "+Build.VERSION.RELEASE+
        "\nActive camera ID: "+activeId+"\nPublic camera IDs: "+ids.joinToString(", ")+"\n\n"+
        reports.joinToString("\n\n"){it.text}+
        "\n\nSelected native candidate: "+(native?.let{it.cameraId+" · "+megapixelLabel(it.jpeg)}?:"none")+
        "\nA reported sensor array alone is not a supported JPEG stream."
    return PhotoCapabilities(active?.regular,active?.largest,native,activeId,diag)
}

internal fun megapixelLabel(size: Size?): String = size?.let {
    val mp = it.pixels()/1_000_000.0
    if (mp >= 20) String.format(java.util.Locale.US, "%.0f MP", mp)
    else String.format(java.util.Locale.US, "%.1f MP", mp)
} ?: "Auto"

internal fun jpegOrientation(sensorOrientation: Int, front: Boolean, displayRotation: Int): Int {
    val rotation = when(displayRotation) { Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0 }
    return (sensorOrientation + (if(front) rotation else -rotation) + 360) % 360
}

/**
 * Separate still-only Camera2 session. No enlargement, no invented sensor dimensions.
 * CameraX must be released before use. Meters using a bounded YUV stream; a
 * rejected stream combination or timeout fails back to CameraX at the caller.
 */
@SuppressLint("MissingPermission", "NewApi")
internal suspend fun captureNativeJpeg(context: Context, mode: NativePhotoMode, rotation: Int): ByteArray =
    withTimeout(12000) {
        suspendCancellableCoroutine { continuation ->
            val handler = Handler(Looper.getMainLooper())
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val jpeg = ImageReader.newInstance(mode.jpeg.width, mode.jpeg.height, ImageFormat.JPEG, 2)
            val preview = try { ImageReader.newInstance(mode.preview.width,mode.preview.height,ImageFormat.YUV_420_888,2) }
                catch(t: Exception) { jpeg.close(); continuation.resumeWithException(t); return@suspendCancellableCoroutine }
            var device: CameraDevice? = null
            var session: CameraCaptureSession? = null
            var closed = false
            fun cleanup() {
                if (closed) return
                closed = true
                runCatching { session?.close() }
                runCatching { device?.close() }
                runCatching { preview.close() }
                runCatching { jpeg.close() }
            }
            fun fail(error: Throwable) {
                cleanup()
                if (continuation.isActive) continuation.resumeWithException(error)
            }
            continuation.invokeOnCancellation { handler.post { cleanup() } }
            jpeg.setOnImageAvailableListener({ reader ->
                if (!closed && continuation.isActive) {
                    try {
                        val data = reader.acquireNextImage()?.use { image ->
                            val buffer = image.planes[0].buffer
                            ByteArray(buffer.remaining()).also { buffer.get(it) }
                        }
                        if (data != null) {
                            cleanup()
                            if(continuation.isActive) continuation.resume(data)
                        }
                    } catch(t: Exception) { fail(t) }
                }
            },handler)
            preview.setOnImageAvailableListener({ reader -> if(!closed) runCatching { reader.acquireLatestImage()?.close() } },handler)
            try {
                manager.openCamera(mode.cameraId, object: CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if(closed || !continuation.isActive) { camera.close(); return }
                        device=camera
                        try {
                            val outputs = listOf(OutputConfiguration(preview.surface), OutputConfiguration(jpeg.surface))
                            if(mode.maximumSensor && Build.VERSION.SDK_INT>=31) {
                                outputs[1].addSensorPixelModeUsed(CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                            }
                            val config = SessionConfiguration(SessionConfiguration.SESSION_REGULAR,outputs,
                                ContextCompat.getMainExecutor(context),object: CameraCaptureSession.StateCallback() {
                                override fun onConfigured(active: CameraCaptureSession) {
                                    if(closed || !continuation.isActive) { active.close(); return }
                                    session=active
                                    try {
                                        fun CaptureRequest.Builder.configure(maximum: Boolean) {
                                            if(maximum && Build.VERSION.SDK_INT>=31)
                                                set(CaptureRequest.SENSOR_PIXEL_MODE,CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                                            set(CaptureRequest.CONTROL_MODE,CameraMetadata.CONTROL_MODE_AUTO)
                                            set(CaptureRequest.CONTROL_AE_MODE,CameraMetadata.CONTROL_AE_MODE_ON)
                                            if(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE in mode.afModes)
                                                set(CaptureRequest.CONTROL_AF_MODE,CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                        }
                                        val still = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                                            addTarget(jpeg.surface); configure(mode.maximumSensor)
                                            set(CaptureRequest.JPEG_QUALITY, 98.toByte())
                                            set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation(mode.sensorOrientation,mode.front,rotation))
                                        }.build()
                                        var taken=false
                                        fun shoot() {
                                            if(closed || taken || !continuation.isActive) return
                                            taken=true
                                            try {
                                                active.stopRepeating()
                                                active.capture(still,object: CameraCaptureSession.CaptureCallback() {
                                                    override fun onCaptureFailed(s: CameraCaptureSession,r: CaptureRequest,f: CaptureFailure) {
                                                        fail(IllegalStateException("Sensor capture rejected"))
                                                    }
                                                },handler)
                                            } catch(t: Exception) { fail(t) }
                                        }
                                        val metering = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                            addTarget(preview.surface); configure(false)
                                        }.build()
                                        var frames=0
                                        active.setRepeatingRequest(metering,object: CameraCaptureSession.CaptureCallback() {
                                            override fun onCaptureCompleted(s: CameraCaptureSession,r: CaptureRequest,result: TotalCaptureResult) {
                                                frames++
                                                val ae=result.get(CaptureResult.CONTROL_AE_STATE)
                                                val af=result.get(CaptureResult.CONTROL_AF_STATE)
                                                val focused=af==null || af==CameraMetadata.CONTROL_AF_STATE_PASSIVE_FOCUSED ||
                                                    af==CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                                                    CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE !in mode.afModes
                                                if(frames>=3 && focused && (ae==null || ae==CameraMetadata.CONTROL_AE_STATE_CONVERGED)) shoot()
                                            }
                                        },handler)
                                        handler.postDelayed({ shoot() },2200)
                                    } catch(t: Exception) { fail(t) }
                                }
                                override fun onConfigureFailed(active: CameraCaptureSession) { active.close(); fail(IllegalStateException("High-resolution session unavailable")) }
                            })
                            camera.createCaptureSession(config)
                        } catch(t: Exception) { fail(t) }
                    }
                    override fun onDisconnected(camera: CameraDevice) { camera.close(); fail(IllegalStateException("Camera disconnected")) }
                    override fun onError(camera: CameraDevice,error: Int) { camera.close(); fail(IllegalStateException("Camera error "+error)) }
                },handler)
            } catch(t: Exception) { fail(t) }
        }
    }
