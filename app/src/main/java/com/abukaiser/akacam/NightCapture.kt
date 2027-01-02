package com.abukaiser.akacam

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.media.ExifInterface
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

internal suspend fun nightFrame(activity: ComponentActivity,image: ImageCapture, bracket: Boolean, timeoutMs:Long=9000L): NightFrame =
    withTimeout(timeoutMs) {
        suspendCancellableCoroutine { continuation ->
            val file=File.createTempFile("aka_night_",".jpg",activity.cacheDir)
            continuation.invokeOnCancellation { file.delete() }
            try {
                image.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(),
                    ContextCompat.getMainExecutor(activity),object: ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                            if(continuation.isActive) continuation.resume(NightFrame(file,bracket)) else file.delete()
                        }
                        override fun onError(exception: ImageCaptureException) {
                            file.delete()
                            if(continuation.isActive) continuation.resumeWithException(exception)
                        }
                    })
            } catch(e:Exception) { file.delete(); if(continuation.isActive) continuation.resumeWithException(e) }
        }
    }

@OptIn(ExperimentalCamera2Interop::class)
private suspend fun tripodExposure(camera: Camera, metered: File): Boolean {
    val info=Camera2CameraInfo.from(camera.cameraInfo)
    val available=info.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
    val ae=info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)
    if(available?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)!=true ||
        ae?.contains(CaptureRequest.CONTROL_AE_MODE_OFF)!=true) return false
    val range=info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: return false
    val times=info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: return false
    val (iso,seconds)=withContext(Dispatchers.IO) {
        val exif=ExifInterface(metered.absolutePath)
        exif.getAttributeInt(ExifInterface.TAG_ISO_SPEED_RATINGS,0) to exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME,0.0)
    }
    if(iso<=0 || seconds<=0.0 || !seconds.isFinite()) return false
    // Preserve approximately the metered exposure while lowering gain and extending shutter.
    val targetTime=(seconds*1e9*3).toLong().coerceIn(times.lower,minOf(times.upper,500_000_000L).coerceAtLeast(times.lower))
    val targetIso=(iso*seconds*1e9/targetTime).roundToInt().coerceIn(range.lower,range.upper)
    if(targetTime<seconds*1e9 || targetIso>=iso) return false
    val options=CaptureRequestOptions.Builder()
        .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE,CaptureRequest.CONTROL_AE_MODE_OFF)
        .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY,targetIso)
        .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME,targetTime)
        .setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION,maxOf(33_333_333L,targetTime))
        .build()
    val request=Camera2CameraControl.from(camera.cameraControl).setCaptureRequestOptions(options)
    withContext(Dispatchers.IO){request.get(4,TimeUnit.SECONDS)}
    return true
}

@OptIn(ExperimentalCamera2Interop::class)
internal suspend fun shootNightBurst(activity: ComponentActivity,image: ImageCapture,camera: Camera,
    count:Int,tripod:Boolean, status:(String)->Unit, bracketHighlights:Boolean=true, captureLabel:String="Night", adaptiveBracket:Boolean=false): List<NightFrame> {
    val frames=mutableListOf<NightFrame>()
    val exposure=camera.cameraInfo.exposureState
    val originalIndex=exposure.exposureCompensationIndex
    val step=exposure.exposureCompensationStep.toFloat()
    var manual=false
    var evRequested=false
    suspend fun ev(index:Int):Boolean {
        if(!exposure.isExposureCompensationSupported || step<=0f) return false
        return try {
            evRequested=true
            val f=camera.cameraControl.setExposureCompensationIndex(index.coerceIn(exposure.exposureCompensationRange.lower,exposure.exposureCompensationRange.upper))
            withContext(Dispatchers.IO){f.get(3,TimeUnit.SECONDS)};delay(150);true
        }
        catch(e:CancellationException){throw e}catch(_:Exception){false}
    }
    suspend fun clearManual() {
        try {
            val f=Camera2CameraControl.from(camera.cameraControl).clearCaptureRequestOptions()
            withContext(Dispatchers.IO){f.get(3,TimeUnit.SECONDS)}
        } catch(e:CancellationException){throw e}catch(_:Exception){}
    }
    image.flashMode=ImageCapture.FLASH_MODE_OFF
    try {
        if(exposure.isExposureCompensationSupported && originalIndex!=0) ev(0)
        status(captureLabel+" capture 1/"+count+" · hold steady")
        val first=nightFrame(activity,image,false);frames+=first
        val useBracket=bracketHighlights && (!adaptiveBracket || withContext(Dispatchers.IO){needsHighlightBracket(first.file)})
        if(tripod) {
            manual=try {tripodExposure(camera,first.file)}
                catch(e:CancellationException){throw e}catch(_:Exception){clearManual();false}
            if(manual) status("Tripod · lower gain, longer exposure")
        }
        for(i in 1 until count) {
            // The final shorter bracket protects lamps and foreground, where EV is supported.
            var bracket=false
            if(useBracket && i==count-1 && exposure.isExposureCompensationSupported && step>0f && exposure.exposureCompensationRange.lower<0) {
                if(manual) {clearManual();manual=false}
                bracket=ev((-0.8f/step).roundToInt().coerceAtMost(-1))
            }
            status(captureLabel+" capture "+(i+1)+"/"+count+(if(bracket) " · highlight exposure" else " · hold steady"))
            try { frames+=nightFrame(activity,image,bracket) }
            catch(e:TimeoutCancellationException){break}
            catch(e:CancellationException){throw e}
            catch(_:Exception){break}
        }
        return frames
    } catch(e:CancellationException) {
        frames.forEach { it.file.delete() }
        throw e
    } catch(e:Exception) {
        // A successfully captured first frame is still usable if later configuration fails.
        if(frames.isNotEmpty()) return frames
        throw e
    } catch(e:Throwable) {
        frames.forEach { it.file.delete() }
        throw e
    } finally {
        withContext(NonCancellable) {
            if(tripod) clearManual()
            if(evRequested) ev(originalIndex)
        }
    }
}

