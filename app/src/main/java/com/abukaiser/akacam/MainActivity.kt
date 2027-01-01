package com.abukaiser.akacam

import android.Manifest
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Range
import androidx.camera.core.DynamicRange
import androidx.camera.video.Quality
import androidx.camera.video.Recorder
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Lime = Color(0xFFB9F5D2)
private val Surface = Color(0xFF151C20)
private val Background = Color(0xFF080C0E)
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
    private var openNight by mutableStateOf(false)
    private var maximumPhoto by mutableStateOf(true)
    private var videoQuality by mutableStateOf(Quality.HIGHEST)
    private var availableVideoQualities by mutableStateOf(emptyList<Quality>())
    private var nightVideo by mutableStateOf(false)
    private var nativeLowLight by mutableStateOf(false)
    private var lowLightWorking by mutableStateOf(false)
    private var nightRequestPending by mutableStateOf(false)
    private var previousExposure = 0
    private var videoSeconds by mutableLongStateOf(0L)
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
                else if (creative) CreativeCameraScreen(this@MainActivity, front, initialNight = openNight, onBack = {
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
            controller.setImageCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            controller.setImageCaptureResolutionSelector(photoResolution(maximumPhoto))
            controller.setVideoCaptureQualitySelector(videoSelector(Quality.HIGHEST))
            videoQuality = Quality.HIGHEST
            nightVideo = false
            lowLightWorking = false
            nightRequestPending = false
            try {
                controller.bindToLifecycle(this)
            } catch (e: IllegalArgumentException) {
                // Some older devices reject high-resolution stream combinations.
                maximumPhoto = false
                controller.setImageCaptureResolutionSelector(null)
                controller.bindToLifecycle(this)
                message = "Using compatible photo resolution."
            }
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
        nativeLowLight = Build.VERSION.SDK_INT >= 35 && info.isLowLightBoostSupported()
        availableVideoQualities = runCatching {
            Recorder.getVideoCapabilities(info).getSupportedQualities(DynamicRange.SDR)
        }.getOrDefault(emptyList())
    }

    private fun changePhotoQuality(maximum: Boolean) {
        if (!ready || video || captureBusy || recordingActive || maximumPhoto == maximum) return
        runCatching {
            controller.setImageCaptureResolutionSelector(photoResolution(maximum))
            maximumPhoto = maximum
            message = if (maximum) "Highest compatible photo resolution requested" else "Compatible photo resolution"
        }.onFailure {
            runCatching { controller.setImageCaptureResolutionSelector(null) }
            maximumPhoto = false
            message = "Maximum resolution unavailable; using compatible photo size."
        }
    }

    private fun changeVideoQuality(quality: Quality) {
        if (!ready || !video || recordingActive || captureBusy || nightVideo || videoQuality == quality) return
        if (quality != Quality.HIGHEST && quality !in availableVideoQualities) return
        runCatching {
            controller.setVideoCaptureQualitySelector(videoSelector(quality))
            videoQuality = quality
            message = videoQualityLabel(quality) + " video requested"
        }.onFailure {
            runCatching { controller.setVideoCaptureQualitySelector(videoSelector(Quality.HIGHEST)) }
            videoQuality = Quality.HIGHEST
            message = "Selected quality unavailable; using automatic video resolution."
        }
    }

    private fun toggleNightVideoMode(enabled: Boolean) {
        if (enabled && (!video || !ready || recordingActive || nightVideo)) return
        val control = controller.cameraControl ?: return
        val info = controller.cameraInfo ?: return
        if (!enabled) {
            if (!nightVideo) return
            if (nativeLowLight) runCatching { control.enableLowLightBoostAsync(false) }
            runCatching { control.setExposureCompensationIndex(previousExposure) }
            nightVideo = false
            lowLightWorking = false
            nightRequestPending = false
            message = "Night video off"
            return
        }
        val state = info.exposureState
        previousExposure = state.exposureCompensationIndex
        nightVideo = true
        nightRequestPending = true
        fun exposureFallback() {
            if (!nightVideo || !video) return
            lowLightWorking = false
            if (state.isExposureCompensationSupported && state.exposureCompensationStep.toFloat() > 0f) {
                val step = state.exposureCompensationStep.toFloat()
                val target = (previousExposure + (0.7f / step).toInt().coerceAtLeast(1))
                    .coerceIn(state.exposureCompensationRange.lower, state.exposureCompensationRange.upper)
                val request = control.setExposureCompensationIndex(target)
                request.addListener({
                    if (nightVideo && video) {
                        val success = runCatching { request.get() }.isSuccess
                        nightRequestPending = false
                        message = if (success) "Night video: exposure assist (more noise possible)" else "Exposure assist unavailable"
                        if (!success) nightVideo = false
                    }
                }, ContextCompat.getMainExecutor(this))
            } else {
                nightVideo = false
                nightRequestPending = false
                message = "Night video boost unavailable on this lens"
            }
        }
        runCatching {
            if (nativeLowLight) {
                if (torch) controller.enableTorch(false)
                // Request a supported range at or below 30 fps when possible.
                val fps = info.supportedFrameRateRanges.filter { it.upper <= 30 }
                    .sortedWith(compareByDescending<Range<Int>> { it.upper }.thenBy { it.lower }).firstOrNull()
                if (fps != null) controller.setVideoCaptureTargetFrameRate(fps)
                val request = controller.cameraControl?.enableLowLightBoostAsync(true)
                if (request == null) exposureFallback()
                else request.addListener({
                    if (!nightVideo || !video) return@addListener
                    if (runCatching { request.get() }.isSuccess) {
                        lowLightWorking = true
                        nightRequestPending = false
                        message = "Hardware low-light boost enabled"
                    } else exposureFallback()
                }, ContextCompat.getMainExecutor(this))
            } else exposureFallback()
        }.onFailure { exposureFallback() }
    }

    private fun switchCamera() {
        if (!ready || captureBusy || recordingActive) return
        val next = if (front) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
        runCatching {
            if (!controller.hasCamera(next)) { message = "This camera is unavailable."; return }
            if (nightVideo) toggleNightVideoMode(false)
            if (torch) controller.enableTorch(false)
            if (video) {
                controller.setVideoCaptureQualitySelector(videoSelector(Quality.HIGHEST))
                videoQuality = Quality.HIGHEST
            }
            try {
                controller.cameraSelector = next
            } catch (e: IllegalArgumentException) {
                if (video) throw e
                maximumPhoto = false
                controller.setImageCaptureResolutionSelector(null)
                controller.cameraSelector = next
                message = "Selected lens uses compatible photo resolution"
            }
            front = !front
            flash = ImageCapture.FLASH_MODE_OFF
            controller.imageCaptureFlashMode = flash
            refreshCapabilities()
        }.onFailure { message = it.localizedMessage ?: "Could not switch camera." }
    }

    private fun setVideoMode(enabled: Boolean) {
        if (captureBusy || recordingActive || !ready || video == enabled) return
        runCatching {
            if (nightVideo) toggleNightVideoMode(false)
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
        val baseMessage = message
        if (!isRaw) lifecycleScope.launch {
            val dimensions = withContext(Dispatchers.IO) {
                runCatching {
                    if (isVideo) {
                        MediaMetadataRetriever().use { meta ->
                            meta.setDataSource(this@MainActivity,uri)
                            val w = meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                            val h = meta.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                            w to h
                        }
                    } else {
                        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,options) }
                        options.outWidth to options.outHeight
                    }
                }.getOrNull()
            }
            if (dimensions != null && dimensions.first > 0 && dimensions.second > 0 &&
                shots.firstOrNull()?.uri == uri && !recordingActive && message == baseMessage) {
                val (w,h) = dimensions
                message = if (isVideo) "Saved • ${w} × ${h}" else
                    String.format(Locale.US,"Saved • %d × %d • %.1f MP",w,h,w.toDouble()*h/1000000)
            }
        }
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
        if (!ready || !video || nightRequestPending) return
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName() + ".mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/AKAcam")
        }
        val output = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(values).build()
        runCatching {
            recordingActive = true
            videoSeconds = 0
            val audio = if (granted(Manifest.permission.RECORD_AUDIO)) AudioConfig.create(true) else AudioConfig.AUDIO_DISABLED
            recording = controller.startRecording(output, audio, ContextCompat.getMainExecutor(this)) {
                when (it) {
                    is VideoRecordEvent.Start -> message = "Recording"
                    is VideoRecordEvent.Status -> videoSeconds = it.recordingStats.recordedDurationNanos / 1_000_000_000L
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
        var controlsOpen by remember { mutableStateOf(false) }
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
                if (nightVideo) toggleNightVideoMode(false)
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
        Column(Modifier.fillMaxSize().background(Background).systemBarsPadding().padding(horizontal=10.dp,vertical=6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Image(painter = painterResource(R.mipmap.akacam_logo), contentDescription = "AKAcam logo",
                    modifier = Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)))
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
            val busy = captureBusy || recordingActive || count > 0 || nightRequestPending
            val canChange = ready && !busy
            fun openCreative(night: Boolean) {
                if (!canChange) return
                if (nightVideo) toggleNightVideoMode(false)
                if (torch) controller.enableTorch(false)
                controller.unbind()
                ready = false
                openNight = night
                creative = true
            }
            // Compact tool strip. The full set of controls lives in the adjustable panel below.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                ControlTile(if (video) videoQualityLabel(videoQuality) else if (maximumPhoto) "MAX PHOTO" else "PHOTO",
                    enabled = canChange, selected = true, modifier = Modifier.weight(1f)) { controlsOpen = !controlsOpen }
                ControlTile(if (torch) "LIGHT ON" else "LIGHT", selected = torch,
                    enabled = hasFlash && !captureBusy && !nightVideo, modifier = Modifier.weight(1f)) {
                    controller.enableTorch(!torch)
                }
                ControlTile(if (grid) "GRID ON" else "GRID", selected = grid,
                    modifier = Modifier.weight(1f)) { grid = !grid }
                ControlTile(if (controlsOpen) "CLOSE" else "TOOLS", selected = controlsOpen,
                    modifier = Modifier.weight(1f)) { controlsOpen = !controlsOpen }
            }
            Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Color.Black),
                contentAlignment = Alignment.Center) {
                if (cameraAllowed) {
                    Box(Modifier.aspectRatio(if (video) 9f/16f else 3f/4f, matchHeightConstraintsFirst = true)
                        .align(Alignment.Center)) {
                        AndroidView(factory = { context ->
                            PreviewView(context).apply {
                                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                scaleType = PreviewView.ScaleType.FIT_CENTER
                                try {
                                    controller = this@MainActivity.controller
                                } catch(e: IllegalArgumentException) {
                                    controller = null
                                    maximumPhoto = false
                                    this@MainActivity.controller.setImageCaptureResolutionSelector(null)
                                    controller = this@MainActivity.controller
                                }
                                previewStreamState.observe(this@MainActivity) { state ->
                                    if (state == PreviewView.StreamState.STREAMING) refreshCapabilities()
                                }
                            }
                        }, modifier = Modifier.fillMaxSize())
                        if (grid) Canvas(Modifier.fillMaxSize()) {
                            for (i in 1..2) {
                                val x = size.width * i / 3; val y = size.height * i / 3
                                drawLine(Color.White.copy(alpha = .42f), Offset(x,0f), Offset(x,size.height),1f)
                                drawLine(Color.White.copy(alpha = .42f), Offset(0f,y), Offset(size.width,y),1f)
                            }
                        }
                    }
                    Row(Modifier.align(Alignment.TopStart).padding(10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ControlTile(if (front) "FRONT" else "REAR", enabled = false) {}
                        if (nightVideo) ControlTile(if (lowLightWorking) "LOW LIGHT" else "EV ASSIST", selected = true, enabled = false) {}
                    }
                    if (count > 0) Text(count.toString(), style = MaterialTheme.typography.displayLarge, color = Lime)
                    if (recordingActive) Text(String.format(Locale.US,"● %02d:%02d",videoSeconds/60,videoSeconds%60),
                        color = Color.White, modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
                            .background(Color(0xFFC82C3E),RoundedCornerShape(10.dp)).padding(horizontal=11.dp,vertical=6.dp))
                    if (ready && maxZoom > minZoom) Row(
                        Modifier.align(Alignment.BottomCenter).padding(bottom=12.dp)
                            .clip(RoundedCornerShape(24.dp)).background(Color.Black.copy(alpha=.75f)).padding(5.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        listOf(0.5f,1f,2f,3f,5f).filter { it >= minZoom && it <= maxZoom }.forEach { factor ->
                            ControlTile(String.format(Locale.US,"%.1f×", factor), selected = kotlin.math.abs(zoom-factor)<.08f,
                                enabled = ready && !captureBusy) { controller.setZoomRatio(factor) }
                        }
                    }
                } else Button(onClick = { cameraPermission.launch(Manifest.permission.CAMERA) }) { Text("Enable camera") }
            }
            if (controlsOpen) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Surface).padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (video) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        (listOf(Quality.HIGHEST) + availableVideoQualities).distinct().forEach { quality ->
                            FilterChip(selected = videoQuality == quality, enabled = canChange && !nightVideo,
                                onClick = { changeVideoQuality(quality) }, label = { Text(videoQualityLabel(quality)) })
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (nightVideo) "Night video on" else "Night video", modifier = Modifier.weight(1f))
                        Switch(checked = nightVideo, onCheckedChange = { toggleNightVideoMode(it) },
                            enabled = canChange && (nativeLowLight || exposureMax > exposureMin))
                        TextButton(enabled = canChange, onClick = { audioPermission.launch(Manifest.permission.RECORD_AUDIO) }) {
                            Text(if (audioAllowed) "MIC ON" else "MIC OFF")
                        }
                    }
                } else {
                    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = maximumPhoto, enabled = canChange, onClick = { changePhotoQuality(true) }, label = { Text("MAX") })
                        FilterChip(selected = !maximumPhoto, enabled = canChange, onClick = { changePhotoQuality(false) }, label = { Text("STANDARD") })
                        TextButton(enabled = hasFlash && canChange, onClick = {
                            flash = when (flash) {
                                ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_ON
                                ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_AUTO
                                else -> ImageCapture.FLASH_MODE_OFF
                            }
                            controller.imageCaptureFlashMode = flash
                        }) { Text(when (flash) { ImageCapture.FLASH_MODE_ON -> "Flash on"; ImageCapture.FLASH_MODE_AUTO -> "Auto"; else -> "Flash off" }) }
                        TextButton(enabled = canChange, onClick = { timer = when (timer) { 0 -> 3; 3 -> 10; else -> 0 } }) {
                            Text(if (timer == 0) "Timer" else "${timer}s")
                        }
                    }
                }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(String.format(Locale.US,"%.1f×",zoom), modifier=Modifier.width(48.dp), color=Lime)
                    Slider(value=zoom.coerceIn(minZoom,maxZoom.coerceAtLeast(minZoom+.01f)), onValueChange={ if(ready) controller.setZoomRatio(it) },
                        valueRange=minZoom..maxZoom.coerceAtLeast(minZoom+.01f),enabled=ready && maxZoom>minZoom,modifier=Modifier.weight(1f))
                }
                if (exposureMax > exposureMin) Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("EV $exposure", modifier=Modifier.width(48.dp))
                    Slider(value=exposure.toFloat().coerceIn(exposureMin.toFloat(),exposureMax.toFloat()), onValueChange={
                        exposure=it.toInt(); controller.cameraControl?.setExposureCompensationIndex(exposure)
                    },valueRange=exposureMin.toFloat()..exposureMax.toFloat(),enabled=canChange && !nightVideo,modifier=Modifier.weight(1f))
                }
            }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Surface).padding(4.dp),
                horizontalArrangement=Arrangement.spacedBy(3.dp),verticalAlignment=Alignment.CenterVertically) {
                ControlTile("PHOTO",selected=!video,enabled=canChange,modifier=Modifier.weight(1f)) { setVideoMode(false) }
                ControlTile("VIDEO",selected=video,enabled=canChange,modifier=Modifier.weight(1f)) { setVideoMode(true) }
                ControlTile("NIGHT",enabled=canChange,modifier=Modifier.weight(1f)) { openCreative(true) }
                ControlTile("PRO",enabled=canChange,modifier=Modifier.weight(1f)) {
                    if (nightVideo) toggleNightVideoMode(false)
                    if(torch) controller.enableTorch(false)
                    controller.unbind(); ready=false; pro=true
                }
                ControlTile("MODES",enabled=canChange,modifier=Modifier.weight(1f)) { openCreative(false) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceEvenly, verticalAlignment=Alignment.CenterVertically) {
                val last = shots.firstOrNull()
                Box(Modifier.size(64.dp).clip(RoundedCornerShape(18.dp)).background(Surface).semantics { contentDescription = "Open gallery" }.clickable(enabled=!busy) { gallery=true },
                    contentAlignment=Alignment.Center) {
                    if (last != null && !last.isRaw) AndroidView(factory={ context ->
                        ImageView(context).apply { scaleType=ImageView.ScaleType.CENTER_CROP }
                    },update={ view -> runCatching { view.setImageBitmap(contentResolver.loadThumbnail(last.uri,android.util.Size(160,160),null)) }
                        .onFailure { view.setImageDrawable(null) } },modifier=Modifier.fillMaxSize())
                    else Text("Gallery",style=MaterialTheme.typography.labelSmall)
                }
                val shutterEnabled=ready && (recordingActive || (!captureBusy && count==0 && !nightRequestPending))
                Box(Modifier.size(82.dp).border(2.dp,if(shutterEnabled) Lime else Color.Gray,CircleShape).padding(7.dp)
                    .clip(CircleShape).background(if(video) Color(0xFFFF5364) else Color.White)
                    .semantics { contentDescription = if (recordingActive) "Stop recording" else if (video) "Record video" else "Take photo" }
                    .clickable(enabled=shutterEnabled) { if(video) toggleRecording() else if(timer>0) count=timer else takePhoto() },
                    contentAlignment=Alignment.Center) {
                    if(recordingActive) Box(Modifier.size(26.dp).background(Color.White,RoundedCornerShape(7.dp)))
                    else if(captureBusy) CircularProgressIndicator(modifier=Modifier.size(27.dp),color=Background)
                }
                Box(Modifier.size(64.dp).clip(RoundedCornerShape(18.dp)).background(Surface).semantics { contentDescription = "Switch camera" }.clickable(enabled=canChange) { switchCamera() },
                    contentAlignment=Alignment.Center) {
                    Column(horizontalAlignment=Alignment.CenterHorizontally) {
                        Text("↺",style=MaterialTheme.typography.headlineSmall,color=Lime)
                        Text("Flip",style=MaterialTheme.typography.labelSmall)
                    }
                }
            }
            Text(message,color=Color.LightGray,style=MaterialTheme.typography.labelSmall,maxLines=2)
        }
    }
}

@Composable
private fun ControlTile(label: String, selected: Boolean = false, enabled: Boolean = true,
                        modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.clip(RoundedCornerShape(12.dp))
        .background(if (selected) Lime else Surface)
        .clickable(enabled = enabled, onClick = onClick)
        .heightIn(min = 40.dp).padding(horizontal = 5.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center) {
        Text(label, style = MaterialTheme.typography.labelSmall,
            fontWeight = if(selected) FontWeight.Bold else FontWeight.Medium,
            color = if(selected) Background else if(enabled) Color.White else Color.LightGray,
            maxLines = 1)
    }
}
