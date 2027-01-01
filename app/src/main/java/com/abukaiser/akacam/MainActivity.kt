package com.abukaiser.akacam

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.ImageView
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Recording
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.camera.view.video.AudioConfig
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Lime = Color(0xFFD8FF45)
private val Surface = Color(0xFF171B1D)
private val Background = Color(0xFF0C0F11)
private data class Shot(val uri: Uri, val isVideo: Boolean, val isRaw: Boolean = false)

class MainActivity : ComponentActivity() {
    private lateinit var controller: LifecycleCameraController
    private var cameraAllowed by mutableStateOf(false)
    private var audioAllowed by mutableStateOf(false)
    private var message by mutableStateOf(" ")
    private var front by mutableStateOf(false)
    private var flash by mutableIntStateOf(ImageCapture.FLASH_MODE_OFF)
    private var torch by mutableStateOf(false)
    private var zoom by mutableFloatStateOf(1f)
    private var exposure by mutableIntStateOf(0)
    private var exposureMin by mutableIntStateOf(0)
    private var exposureMax by mutableIntStateOf(0)
    private var maxZoom by mutableFloatStateOf(1f)
    private var minZoom by mutableFloatStateOf(1f)
    private var hasFlash by mutableStateOf(false)
    private var ready by mutableStateOf(false)
    private var captureBusy by mutableStateOf(false)
    private var video by mutableStateOf(false)
    private var pro by mutableStateOf(false)
    private var creative by mutableStateOf(false)
    private var restoreCamera by mutableStateOf(false)
    private var recordingActive by mutableStateOf(false)
    private var recording: Recording? = null
    private val shots = mutableStateListOf<Shot>()
    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        cameraAllowed = it
        if (it) connectCamera() else message = "Camera permission is required."
    }
    private val audioPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        audioAllowed = it
        message = if (it) "Microphone enabled. Tap record." else "Microphone off. Silent recording available."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = LifecycleCameraController(this)
        controller.zoomState.observe(this) { state ->
            if (state != null) { zoom = state.zoomRatio; maxZoom = state.maxZoomRatio; minZoom = state.minZoomRatio }
        }
        controller.torchState.observe(this) { torch = it == androidx.camera.core.TorchState.ON }
        val saved = getPreferences(MODE_PRIVATE).getString("media", "").orEmpty()
        saved.lineSequence().filter { it.startsWith("P|") || it.startsWith("V|") || it.startsWith("R|") }
            .forEach { shots.add(Shot(Uri.parse(it.substring(2)), it.startsWith("V|"), it.startsWith("R|"))) }
        cameraAllowed = granted(Manifest.permission.CAMERA)
        audioAllowed = granted(Manifest.permission.RECORD_AUDIO)
        if (cameraAllowed) connectCamera()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Lime, onPrimary = Background,
                background = Background, surface = Surface, onSurface = Color.White)) {
                LaunchedEffect(pro, creative) {
                    if (!pro && !creative && restoreCamera) {
                        restoreCamera = false
                        connectCamera()
                    }
                }
                if (pro) ProCameraScreen(this@MainActivity, front, onBack = {
                    video = false
                    ready = false
                    restoreCamera = true
                    pro = false
                }, onSaved = { uri, raw -> saveShot(uri, false, raw) })
                else if (creative) CreativeCameraScreen(this@MainActivity, front, onBack = {
                    video = false
                    ready = false
                    restoreCamera = true
                    creative = false
                }, onSaved = { uri -> saveShot(uri, false) })
                else CameraScreen()
            }
        }
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun connectCamera() {
        runCatching {
            controller.setEnabledUseCases(CameraController.IMAGE_CAPTURE)
            controller.bindToLifecycle(this)
            controller.initializationFuture.addListener({
                runCatching {
                    controller.initializationFuture.get()
                    ready = true
                    refreshCapabilities()
                }.onFailure { message = "Camera unavailable: " + it.localizedMessage }
            }, ContextCompat.getMainExecutor(this))
        }.onFailure { message = it.localizedMessage ?: "Camera unavailable" }
    }

    private fun refreshCapabilities() {
        val info = controller.cameraInfo ?: return
        hasFlash = info.hasFlashUnit()
        val state = info.exposureState
        exposureMin = if (state.isExposureCompensationSupported) state.exposureCompensationRange.lower else 0
        exposureMax = if (state.isExposureCompensationSupported) state.exposureCompensationRange.upper else 0
        exposure = state.exposureCompensationIndex
    }

    private fun switchCamera() {
        if (!ready || captureBusy || recordingActive) return
        val next = if (front) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
        runCatching {
            if (!controller.hasCamera(next)) { message = "This camera is unavailable."; return }
            if (torch) controller.enableTorch(false)
            controller.cameraSelector = next
            front = !front
            flash = ImageCapture.FLASH_MODE_OFF
            controller.imageCaptureFlashMode = flash
            refreshCapabilities()
        }.onFailure { message = it.localizedMessage ?: "Could not switch camera." }
    }

    private fun setVideoMode(enabled: Boolean) {
        if (captureBusy || recordingActive || !ready || video == enabled) return
        runCatching {
            controller.setEnabledUseCases(if (enabled) CameraController.VIDEO_CAPTURE else CameraController.IMAGE_CAPTURE)
            video = enabled
            refreshCapabilities()
        }.onFailure { message = it.localizedMessage ?: "Capture mode unavailable." }
    }

    private fun fileName() = "AKA_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
    private fun saveShot(uri: Uri, isVideo: Boolean, isRaw: Boolean = false) {
        shots.add(0, Shot(uri, isVideo, isRaw))
        getPreferences(MODE_PRIVATE).edit().putString("media", shots.joinToString("\n") {
            (if (it.isVideo) "V|" else if (it.isRaw) "R|" else "P|") + it.uri.toString()
        }).apply()
        message = if (isVideo) "Video saved" else if (isRaw) "RAW file saved" else "Photo saved"
    }

    private fun takePhoto() {
        if (!ready || captureBusy || video) return
        captureBusy = true
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName() + ".jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AKAcam")
        }
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).build()
        runCatching {
            controller.takePicture(options, ContextCompat.getMainExecutor(this),
                object : ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                        captureBusy = false
                        result.savedUri?.let { saveShot(it, false) }
                    }
                    override fun onError(exception: ImageCaptureException) {
                        captureBusy = false
                        message = exception.localizedMessage ?: "Photo failed."
                    }
                })
        }.onFailure { captureBusy = false; message = it.localizedMessage ?: "Photo failed." }
    }

    @SuppressLint("MissingPermission") // Audio permission is checked immediately before enabling audio.
    private fun toggleRecording() {
        if (recordingActive) {
            recording?.stop()
            return
        }
        if (!ready || !video) return
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName() + ".mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/AKAcam")
        }
        val output = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(values).build()
        runCatching {
            recordingActive = true
            val audio = if (granted(Manifest.permission.RECORD_AUDIO)) AudioConfig.create(true) else AudioConfig.AUDIO_DISABLED
            recording = controller.startRecording(output, audio, ContextCompat.getMainExecutor(this)) {
                when (it) {
                    is VideoRecordEvent.Start -> message = "Recording"
                    is VideoRecordEvent.Finalize -> {
                        recordingActive = false
                        recording = null
                        if (!it.hasError()) saveShot(it.outputResults.outputUri, true)
                        else message = "Recording failed (error ${it.error})."
                    }
                    else -> Unit
                }
            }
        }.onFailure { recordingActive = false; message = it.localizedMessage ?: "Video failed." }
    }

    override fun onStop() {
        recording?.stop()
        super.onStop()
    }

    @Composable
    private fun CameraScreen() {
        var grid by remember { mutableStateOf(false) }
        var timer by remember { mutableIntStateOf(0) }
        var count by remember { mutableIntStateOf(0) }
        var gallery by remember { mutableStateOf(false) }
        var galleryPaused by remember { mutableStateOf(false) }
        var selected by remember { mutableStateOf<Shot?>(null) }
        var editor by remember { mutableStateOf<Shot?>(null) }
        val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) {
                val type = contentResolver.getType(uri).orEmpty()
                if (type.startsWith("video/") || type.startsWith("image/")) {
                    if (type.contains("dng", ignoreCase = true)) message = "RAW development is not supported in the editor."
                    else editor = Shot(uri, type.startsWith("video/"))
                } else message = "Unsupported media type."
            }
        }
        LaunchedEffect(gallery) {
            if (gallery) {
                if (torch) controller.enableTorch(false)
                controller.unbind()
                ready = false
                galleryPaused = true
            } else if (galleryPaused) {
                galleryPaused = false
                video = false
                connectCamera()
            }
        }
        BackHandler(gallery || selected != null) {
            if (selected != null) selected = null else gallery = false
        }
        LaunchedEffect(count) {
            if (count > 0) {
                delay(1000)
                if (count == 1) takePhoto()
                count--
            }
        }
        val editing = editor
        if (editing != null) {
            val onSaved: (Uri) -> Unit = { uri ->
                saveShot(uri, editing.isVideo)
                selected = Shot(uri, editing.isVideo)
                editor = null
            }
            if (editing.isVideo) VideoEditorScreen(this@MainActivity, editing.uri, onBack = { editor = null }, onSaved = onSaved)
            else PhotoEditorScreen(this@MainActivity, editing.uri, onBack = { editor = null }, onSaved = onSaved)
            return
        }
        Column(Modifier.fillMaxSize().background(Background).systemBarsPadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Image(painter = painterResource(R.mipmap.akacam_logo), contentDescription = "AKAcam logo",
                    modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)))
                Spacer(Modifier.width(8.dp))
                Text("AKA", color = Lime, fontWeight = FontWeight.Black, style = MaterialTheme.typography.headlineSmall)
                Text("cam", color = Color.White, fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                Text(if (gallery) "GALLERY" else if (recordingActive) "● REC" else "CAMERA",
                    color = if (recordingActive) Color.Red else Color.LightGray)
            }
            if (gallery) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { if (selected != null) selected = null else gallery = false }) { Text("Back") }
                    Text(if (selected == null) "${shots.size} captures" else "Preview",modifier=Modifier.weight(1f))
                    if (selected == null) TextButton(onClick = { importPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }) { Text("Import") }
                    else if (selected?.isRaw == false) Button(onClick = { editor = selected }) { Text("Edit") }
                }
                val item = selected
                if (item != null) {
                    if (item.isVideo) AndroidView(factory = { context ->
                        VideoView(context).apply { setVideoURI(item.uri); setOnPreparedListener { start() } }
                    }, modifier = Modifier.fillMaxSize())
                    else if (item.isRaw) Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("RAW / DNG")
                        Text("Open this unprocessed photo in a RAW-compatible editor.")
                        Button(onClick = {
                            runCatching {
                                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(item.uri, "image/x-adobe-dng")
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                startActivity(Intent.createChooser(intent, "Open RAW photo"))
                            }.onFailure { message = "No RAW viewer available." }
                        }) { Text("Open DNG") }
                    }
                    else AndroidView(factory = { context ->
                        ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setImageURI(item.uri) }
                    }, modifier = Modifier.fillMaxSize())
                } else if (shots.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(if (message.isBlank()) "Your captures will appear here." else message)
                } else LazyVerticalGrid(columns = GridCells.Fixed(3), contentPadding = PaddingValues(3.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(shots) { shot ->
                        Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(Surface)
                            .clickable { selected = shot }, contentAlignment = Alignment.Center) {
                            if (shot.isVideo) Text("▶ VIDEO", color = Lime)
                            else if (shot.isRaw) Text("RAW / DNG", color = Lime)
                            else AndroidView(factory = { context ->
                                ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                            }, update = { view ->
                                runCatching { view.setImageBitmap(contentResolver.loadThumbnail(shot.uri, android.util.Size(320, 320), null)) }
                                    .onFailure { view.setImageDrawable(null) }
                            }, modifier = Modifier.fillMaxSize())
                        }
                    }
                }
                return@Column
            }
            val busy = captureBusy || recordingActive || count > 0
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton(enabled = hasFlash && !busy && !video, onClick = {
                    flash = when (flash) {
                        ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_ON
                        ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_AUTO
                        else -> ImageCapture.FLASH_MODE_OFF
                    }
                    controller.imageCaptureFlashMode = flash
                }) { Text("Flash " + when (flash) { ImageCapture.FLASH_MODE_ON -> "On"; ImageCapture.FLASH_MODE_AUTO -> "Auto"; else -> "Off" }) }
                TextButton(enabled = hasFlash && !captureBusy, onClick = {
                    controller.enableTorch(!torch)
                }) { Text(if (torch) "Torch on" else "Torch") }
                TextButton(onClick = { grid = !grid }) { Text(if (grid) "Grid on" else "Grid") }
                TextButton(enabled = !busy && !video, onClick = { timer = when (timer) { 0 -> 3; 3 -> 10; else -> 0 } }) {
                    Text(if (timer == 0) "Timer" else "${timer}s")
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.Black),
                contentAlignment = Alignment.Center) {
                if (cameraAllowed) {
                    AndroidView(factory = { context ->
                        PreviewView(context).apply {
                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                            scaleType = PreviewView.ScaleType.FILL_CENTER
                            controller = this@MainActivity.controller
                            previewStreamState.observe(this@MainActivity) { state ->
                                if (state == PreviewView.StreamState.STREAMING) refreshCapabilities()
                            }
                        }
                    }, modifier = Modifier.fillMaxSize())
                    if (grid) Canvas(Modifier.fillMaxSize()) {
                        for (i in 1..2) {
                            val x = size.width * i / 3
                            val y = size.height * i / 3
                            drawLine(Color.White.copy(alpha = .42f), Offset(x, 0f), Offset(x, size.height), 1f)
                            drawLine(Color.White.copy(alpha = .42f), Offset(0f, y), Offset(size.width, y), 1f)
                        }
                    }
                    if (count > 0) Text(count.toString(), style = MaterialTheme.typography.displayLarge, color = Lime)
                    if (recordingActive) Text("● REC", color = Color.Red, modifier = Modifier.align(Alignment.TopEnd).padding(12.dp))
                } else Button(onClick = { cameraPermission.launch(Manifest.permission.CAMERA) }) { Text("Enable camera") }
            }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Surface).padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(String.format(Locale.US, "%.1fx", zoom), modifier = Modifier.width(54.dp), color = Lime)
                    Slider(value = zoom.coerceIn(minZoom, maxZoom.coerceAtLeast(minZoom + 0.01f)), onValueChange = {
                        if (ready) controller.setZoomRatio(it)
                    }, valueRange = minZoom..maxZoom.coerceAtLeast(minZoom + 0.01f), enabled = ready && maxZoom > minZoom, modifier = Modifier.weight(1f))
                }
                if (exposureMax > exposureMin) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("EV $exposure", modifier = Modifier.width(54.dp))
                    Slider(value = exposure.toFloat(), onValueChange = {
                        exposure = it.toInt()
                        controller.cameraControl?.setExposureCompensationIndex(exposure)
                    }, valueRange = exposureMin.toFloat()..exposureMax.toFloat(),
                        steps = (exposureMax - exposureMin - 1).coerceAtLeast(0), modifier = Modifier.weight(1f))
                }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.Center) {
                TextButton(enabled = !busy && ready, onClick = { setVideoMode(false) }) { Text("PHOTO", color = if (!video) Lime else Color.Gray) }
                TextButton(enabled = !busy && ready, onClick = { setVideoMode(true) }) { Text("VIDEO", color = if (video) Lime else Color.Gray) }
                TextButton(enabled = !busy && ready, onClick = {
                    if (torch) controller.enableTorch(false)
                    controller.unbind()
                    ready = false
                    pro = true
                }) { Text("PRO") }
                TextButton(enabled = !busy && ready, onClick = {
                    if (torch) controller.enableTorch(false)
                    controller.unbind()
                    ready = false
                    creative = true
                }) { Text("MODES") }
                if (video) TextButton(enabled = !busy, onClick = { audioPermission.launch(Manifest.permission.RECORD_AUDIO) }) {
                    Text(if (audioAllowed) "MIC ON" else "MIC OFF")
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(enabled = !busy, onClick = { gallery = true }) { Text("Gallery") }
                val shutterEnabled = ready && (recordingActive || (!captureBusy && count == 0))
                Box(Modifier.size(76.dp).border(3.dp, if (shutterEnabled) Lime else Color.Gray, CircleShape)
                    .padding(7.dp).clip(CircleShape).background(if (video) Color(0xFFE94444) else Color.White)
                    .clickable(enabled = shutterEnabled) {
                        if (video) toggleRecording() else if (timer > 0) count = timer else takePhoto()
                    }, contentAlignment = Alignment.Center) {
                    if (recordingActive) Box(Modifier.size(22.dp).background(Color.White, RoundedCornerShape(4.dp)))
                }
                OutlinedButton(enabled = !busy && ready, onClick = { switchCamera() }) { Text("Flip") }
            }
            Text(message, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
        }
    }
}
