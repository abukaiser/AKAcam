package com.abukaiser.akacam

import android.content.ContentValues
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.provider.MediaStore
import android.util.Range
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

private val Accent = Color(0xFFE4C28A)
private val Dark = Color(0xFF080808)
private val Panel = Color(0xFF181818)

internal data class ProCapabilities(
    val iso: Range<Int>? = null,
    val exposureNs: Range<Long>? = null,
    val focusMax: Float = 0f,
    val raw: Boolean = false
) {
    val manualExposure: Boolean get() = iso != null && exposureNs != null
}

@OptIn(ExperimentalCamera2Interop::class)
private fun capabilities(info: CameraInfo): ProCapabilities {
    val camera2 = Camera2CameraInfo.from(info)
    val available = camera2.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
    val aeModes = camera2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)
    val afModes = camera2.getCameraCharacteristic(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
    val manualSensor = available?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true &&
        aeModes?.contains(CaptureRequest.CONTROL_AE_MODE_OFF) == true
    val iso = if (manualSensor) camera2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) else null
    val shutter = if (manualSensor) camera2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) else null
    val focus = if (afModes?.contains(CaptureRequest.CONTROL_AF_MODE_OFF) == true)
        camera2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f else 0f
    val raw = ImageCapture.getImageCaptureCapabilities(info).supportedOutputFormats.contains(ImageCapture.OUTPUT_FORMAT_RAW)
    return ProCapabilities(iso, shutter, focus, raw)
}

@OptIn(ExperimentalCamera2Interop::class)
private suspend fun applyManual(camera: Camera, manualExposure: Boolean, iso: Int, exposureNs: Long,
                                manualFocus: Boolean, focusDistance: Float) {
    val control = Camera2CameraControl.from(camera.cameraControl)
    val options = CaptureRequestOptions.Builder()
    if (manualExposure) {
        options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
        options.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, iso)
        options.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, exposureNs)
        // Give long exposures sufficient frame time; the device may further adjust to its limits.
        options.setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(exposureNs, 33_333_333L))
    }
    if (manualFocus) {
        options.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
        options.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, focusDistance)
    }
    val future = if (manualExposure || manualFocus) control.setCaptureRequestOptions(options.build())
        else control.clearCaptureRequestOptions()
    withContext(Dispatchers.IO) { future.get(8, TimeUnit.SECONDS) }
}

private fun shutterLabel(ns: Long): String = if (ns >= 250_000_000L)
    String.format(Locale.US, "%.2f s", ns / 1_000_000_000.0)
else "1/" + (1_000_000_000.0 / ns).roundToInt() + " s"

@Composable
internal fun ProCameraScreen(activity: ComponentActivity, initialFront: Boolean,
                             onBack: () -> Unit, onSaved: (Uri, Boolean) -> Unit, initialNight: Boolean = false) {
    val executor = remember { ContextCompat.getMainExecutor(activity) }
    val view = remember { PreviewView(activity).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
    } }
    var front by remember { mutableStateOf(initialFront) }
    var raw by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var capture by remember { mutableStateOf<ImageCapture?>(null) }
    var caps by remember { mutableStateOf(ProCapabilities()) }
    var manualExposure by remember { mutableStateOf(false) }
    var manualFocus by remember { mutableStateOf(false) }
    var iso by remember { mutableIntStateOf(if(initialNight) 800 else 100) }
    var shutter by remember { mutableLongStateOf(if(initialNight) 125_000_000L else 16_666_666L) }
    var focus by remember { mutableFloatStateOf(0f) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var zoomMin by remember { mutableFloatStateOf(1f) }
    var zoomMax by remember { mutableFloatStateOf(1f) }
    var parameter by remember { mutableStateOf("ISO") }
    var busy by remember { mutableStateOf(false) }
    var binding by remember { mutableStateOf(true) }
    var settingsApplied by remember { mutableStateOf(false) }
    var grid by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Opening camera…") }
    var retry by remember { mutableIntStateOf(0) }

    BackHandler { if (!busy) onBack() }

    DisposableEffect(front, raw, retry) {
        var active = true
        var provider: ProcessCameraProvider? = null
        var ownPreview: Preview? = null
        var ownCapture: ImageCapture? = null
        binding = true
        settingsApplied = false
        camera = null
        capture = null
        val future = ProcessCameraProvider.getInstance(activity)
        future.addListener({
            if (!active) return@addListener
            try {
                val p = future.get()
                provider = p
                val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                val info = selector.filter(p.availableCameraInfos).firstOrNull() ?: error("Selected camera unavailable")
                val current = capabilities(info)
                caps = current
                if (raw && !current.raw) {
                    raw = false
                    status = "RAW not supported by this lens. Switching to JPEG."
                    return@addListener
                }
                if (!current.manualExposure) manualExposure = false
                if (current.focusMax <= 0f) manualFocus = false
                iso = current.iso?.clamp(iso) ?: 100
                shutter = current.exposureNs?.clamp(shutter) ?: 16_666_666L
                focus = focus.coerceIn(0f, current.focusMax.coerceAtLeast(0f))
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
                val image = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setTargetRotation(view.display?.rotation ?: Surface.ROTATION_0)
                    .setOutputFormat(if (raw) ImageCapture.OUTPUT_FORMAT_RAW else ImageCapture.OUTPUT_FORMAT_JPEG)
                    .build()
                ownPreview = preview
                ownCapture = image
                val bound = p.bindToLifecycle(activity, selector, preview, image)
                camera = bound
                capture = image
                val z = bound.cameraInfo.zoomState.value
                zoomMin = z?.minZoomRatio ?: 1f
                zoomMax = z?.maxZoomRatio ?: 1f
                zoom = z?.zoomRatio ?: 1f
                status = if (raw) "DNG capture ready" else "JPEG capture ready"
            } catch (e: Exception) {
                status = "Could not open Pro camera: " + (e.localizedMessage ?: "unknown error")
                camera = null
                capture = null
                if (raw) raw = false
            } finally { if (active) binding = false }
        }, executor)
        onDispose {
            active = false
            ownPreview?.let { provider?.unbind(it) }
            ownCapture?.let { provider?.unbind(it) }
        }
    }

    LaunchedEffect(camera, manualExposure, iso, shutter, manualFocus, focus, retry) {
        settingsApplied = false
        val bound = camera ?: return@LaunchedEffect
        delay(180)
        try {
            applyManual(bound, manualExposure, iso, shutter, manualFocus, focus)
            settingsApplied = true
            status = if (raw) "DNG capture ready" else "JPEG capture ready"
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            status = "Camera rejected settings. Try Auto or reopen."
        }
    }

    fun takePhoto() {
        val image = capture ?: return
        if (busy || binding || !settingsApplied) return
        busy = true
        val isRaw = raw
        val extension = if (isRaw) ".dng" else ".jpg"
        val name = "AKA_PRO_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name + extension)
            put(MediaStore.Images.Media.MIME_TYPE, if (isRaw) "image/x-adobe-dng" else "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AKAcam")
        }
        val output = ImageCapture.OutputFileOptions.Builder(activity.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values).build()
        image.targetRotation = view.display?.rotation ?: Surface.ROTATION_0
        runCatching {
            image.takePicture(output, executor, object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    busy = false
                    result.savedUri?.let { onSaved(it, isRaw) }
                    status = if (isRaw) "RAW file saved" else "Photo saved"
                }
                override fun onError(exception: ImageCaptureException) {
                    busy = false
                    status = exception.localizedMessage ?: "Capture failed."
                }
            })
        }.onFailure { busy = false; status = it.localizedMessage ?: "Capture failed." }
    }

    val adjustable = !binding && camera != null && !busy
    Column(Modifier.fillMaxSize().background(Dark).systemBarsPadding().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(enabled = !busy, onClick = onBack) { Text("‹ Camera") }
            Text(if(initialNight) "NIGHT PRO" else "PRO", color = Accent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
            TextButton(enabled = adjustable && (caps.raw || raw), onClick = {
                settingsApplied = false
                raw = !raw
            }) { Text(if (raw) "RAW" else "JPEG", color = Accent) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(enabled = adjustable, onClick = {
                settingsApplied = false; raw = false; front = !front; manualExposure = false; manualFocus = false
            }) { Text(if (front) "Front" else "Rear") }
            TextButton(onClick = { grid = !grid }) { Text(if (grid) "Grid on" else "Grid") }
            TextButton(enabled = !busy, onClick = { settingsApplied = false; retry++ }) { Text("Reopen") }
        }
        Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.Black)
            .pointerInput(camera, manualFocus, manualExposure, busy) {
                detectTapGestures { position ->
                    if (!manualFocus && !manualExposure && !busy) {
                        camera?.cameraControl?.startFocusAndMetering(
                            FocusMeteringAction.Builder(view.meteringPointFactory.createPoint(position.x, position.y)).build()
                        )
                    }
                }
            }, contentAlignment = Alignment.Center) {
            AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
            if (grid) Canvas(Modifier.fillMaxSize()) {
                for (i in 1..2) {
                    val x = size.width * i / 3; val y = size.height * i / 3
                    drawLine(Color.White.copy(alpha = .4f), Offset(x,0f), Offset(x,size.height), 1f)
                    drawLine(Color.White.copy(alpha = .4f), Offset(0f,y), Offset(size.width,y), 1f)
                }
            }
            if (binding) CircularProgressIndicator(color = Accent)
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Panel).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text("Exposure", color = Color.LightGray)
                TextButton(enabled = adjustable && caps.manualExposure, onClick = {
                    settingsApplied = false; manualExposure = !manualExposure
                }) { Text(if (!caps.manualExposure) "Unsupported" else if (manualExposure) "Manual" else "Auto") }
                Text("Focus", color = Color.LightGray)
                TextButton(enabled = adjustable && caps.focusMax > 0, onClick = {
                    settingsApplied = false; manualFocus = !manualFocus
                }) { Text(if (caps.focusMax <= 0) "Fixed" else if (manualFocus) "Manual" else "Auto") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf("ISO", "SPEED", "FOCUS", "ZOOM").forEach { tab ->
                    TextButton(onClick = { parameter = tab }) { Text(tab, color = if (parameter == tab) Accent else Color.Gray) }
                }
            }
            when (parameter) {
                "ISO" -> {
                    val choices = caps.iso?.let { isoOptions(it.lower,it.upper) }.orEmpty()
                    Text(if (manualExposure) "ISO $iso" else "ISO AUTO", fontWeight = FontWeight.Bold)
                    if (choices.size > 1) Slider(
                        value = choices.indices.minByOrNull { kotlin.math.abs(choices[it].toLong() - iso) }!!.toFloat(),
                        onValueChange = { val next = choices[it.roundToInt().coerceIn(0,choices.lastIndex)]; if (next != iso) { settingsApplied = false; iso = next } },
                        valueRange = 0f..choices.lastIndex.toFloat(), steps = (choices.size-2).coerceAtLeast(0),
                        enabled = adjustable && manualExposure
                    )
                }
                "SPEED" -> {
                    val choices = caps.exposureNs?.let { shutterOptions(it.lower,it.upper) }.orEmpty()
                    Text(if (manualExposure) shutterLabel(shutter) else "SHUTTER AUTO", fontWeight = FontWeight.Bold)
                    if (choices.size > 1) Slider(
                        value = choices.indices.minByOrNull { kotlin.math.abs(choices[it] - shutter) }!!.toFloat(),
                        onValueChange = { val next = choices[it.roundToInt().coerceIn(0,choices.lastIndex)]; if (next != shutter) { settingsApplied = false; shutter = next } },
                        valueRange = 0f..choices.lastIndex.toFloat(), steps = (choices.size-2).coerceAtLeast(0),
                        enabled = adjustable && manualExposure
                    )
                }
                "FOCUS" -> {
                    Text(if (!manualFocus) "AF" else if (focus < .001f) "Infinity" else String.format(Locale.US, "%.2f m", 1f/focus),
                        fontWeight = FontWeight.Bold)
                    if (caps.focusMax > 0f) Slider(value = focus.coerceIn(0f,caps.focusMax), onValueChange = {
                        if (focus != it) { settingsApplied = false; focus = it }
                    }, valueRange = 0f..caps.focusMax, enabled = adjustable && manualFocus)
                }
                else -> {
                    Text(String.format(Locale.US,"%.1fx",zoom), fontWeight = FontWeight.Bold)
                    if (zoomMax > zoomMin) Slider(value = zoom.coerceIn(zoomMin,zoomMax), onValueChange = {
                        zoom = it; camera?.cameraControl?.setZoomRatio(it)
                    }, valueRange = zoomMin..zoomMax, enabled = adjustable)
                }
            }
            if (!caps.raw) Text("RAW unavailable on this lens", color = Color.Gray, style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly) {
            Text(if (raw) "DNG" else "JPEG", color = Accent, modifier = Modifier.width(64.dp))
            val canShoot = adjustable && settingsApplied
            Box(Modifier.size(76.dp).border(3.dp, if (canShoot) Accent else Color.Gray, CircleShape)
                .padding(7.dp).clip(CircleShape).background(if (canShoot) Color.White else Color.DarkGray)
                .clickable(enabled = canShoot, onClick = { takePhoto() }), contentAlignment = Alignment.Center) {
                if (busy) CircularProgressIndicator(modifier = Modifier.size(30.dp))
            }
            TextButton(enabled = adjustable, onClick = {
                settingsApplied = false; manualExposure = false; manualFocus = false; retry++
            }) { Text("Reset") }
        }
        Text(status, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
    }
}
