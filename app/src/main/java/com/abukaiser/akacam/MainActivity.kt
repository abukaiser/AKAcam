package com.abukaiser.akacam

import android.Manifest
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.app.Activity
import android.app.RecoverableSecurityException
import androidx.activity.result.IntentSenderRequest
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.asExecutor
import android.media.MediaMetadataRetriever
import android.os.Build
import android.view.MotionEvent
import android.view.Surface as AndroidSurface
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.scale
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlin.math.roundToInt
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
import androidx.camera.core.ImageProxy
import java.io.File
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Recording
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.camera.view.video.AudioConfig
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.util.concurrent.TimeUnit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Lime = Color(0xFFE4C28A)
private val Surface = Color(0xFF181818)
private val Background = Color(0xFF080808)
private data class Shot(val uri: Uri, val isVideo: Boolean, val isRaw: Boolean = false)

class MainActivity : ComponentActivity() {
    private lateinit var controller: LifecycleCameraController
    private lateinit var updates: AppUpdates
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
    private var pendingPhotoSaves by mutableIntStateOf(0)
    private val photoSaveMutex = Mutex()
    private val captureExecutor = Dispatchers.IO.asExecutor()
    private var photoRequestsApplied = false
    private var deleteBusy by mutableStateOf(false)
    private var deleteNotice by mutableStateOf("")
    private var consentUris = emptyList<Uri>()
    private var consentRemaining = emptyList<Uri>()
    private val deleteConsent = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val approved=consentUris; val remaining=consentRemaining
        consentUris=emptyList();consentRemaining=emptyList()
        if(result.resultCode==Activity.RESULT_OK) {
            if(Build.VERSION.SDK_INT>=30) {
                lifecycleScope.launch {
                    val gone=withContext(Dispatchers.IO) { approved.filter { mediaExists(it)==false } }
                    removeGalleryItems(gone)
                    deleteBusy=false
                    deleteNotice=if(gone.size==approved.size) "Deleted ${gone.size} item(s)." else "Some items could not be verified as deleted."
                }
            } else deleteMedia(approved+remaining,approved.toSet())
        } else { deleteBusy=false;deleteNotice="Deletion cancelled." }
    }
    private var video by mutableStateOf(false)
    private var pro by mutableStateOf(false)
    private var nightPro by mutableStateOf(false)
    private var nightProFront by mutableStateOf(false)
    private var creative by mutableStateOf(false)
    private var openSuper by mutableStateOf(false)
    private var openNight by mutableStateOf(false)
    private var maximumPhoto by mutableStateOf(true)
    private var sensorPhoto by mutableStateOf(false)
    private var photoCapabilities by mutableStateOf(PhotoCapabilities(null,null,null))
    private var frame by mutableStateOf("Full")
    private var photoDetail by mutableStateOf("Smart")
    private var selfieAware by mutableStateOf(true)
    private var selfieMirror by mutableStateOf(false)
    private var selfieBeauty by mutableIntStateOf(0)
    private var selfiePreview: PreviewView? = null
    private var lastManualFocus = 0L
    private var lastAutoFaceMeter = 0L
    private var motionPhoto by mutableStateOf(false)
    private var fullVideoPreview by mutableStateOf(true)
    private var focusPoint by mutableStateOf<Offset?>(null)
    private var focusToken by mutableIntStateOf(0)
    private var exposureStep by mutableFloatStateOf(0f)
    private var nativeJob: Job? = null
    private var zoomJob: Job? = null
    private var shutterPulse by mutableIntStateOf(0)
    private var previewRotation = AndroidSurface.ROTATION_0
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
        updates = AppUpdates(this)
        photoDetail = getPreferences(MODE_PRIVATE).getString("photoDetailV10","Smart")?.takeIf { it in listOf("Natural","Enhanced","Smart","Quality") } ?: "Smart"
        selfieAware = getPreferences(MODE_PRIVATE).getBoolean("selfieAware",true)
        selfieMirror = getPreferences(MODE_PRIVATE).getBoolean("selfieMirror",false)
        selfieBeauty = getPreferences(MODE_PRIVATE).getInt("selfieBeauty",0).coerceIn(0,100)
        motionPhoto = getPreferences(MODE_PRIVATE).getBoolean("motionPriority", false)
        controller = LifecycleCameraController(this)
        // Front-only Android devices (including some tablets) must not bind a non-existent back lens.
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA) &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)) {
            front = true
            controller.cameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA
        }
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
            MaterialTheme(colorScheme = darkColorScheme(primary = Color.White, onPrimary = Color.Black, secondary = Lime, onSecondary = Color.Black,
                background = Background, onBackground = Color.White, surface = Surface, onSurface = Color.White,
                surfaceVariant = Color(0xFF282828), onSurfaceVariant = Color(0xFFBDBDBD),
                primaryContainer = Color(0xFF373737), onPrimaryContainer = Color.White,
                secondaryContainer = Color(0xFF373737), onSecondaryContainer = Color.White,
                outline = Color(0xFF666666), outlineVariant = Color(0xFF353535))) {
                LaunchedEffect(pro, creative) {
                    if (!pro && !creative && restoreCamera) {
                        restoreCamera = false
                        connectCamera()
                    }
                }
                if (pro) ProCameraScreen(this@MainActivity, if(nightPro) nightProFront else front, onBack = {
                    video = false
                    ready = false
                    restoreCamera = true
                    pro = false
                }, onSaved = { uri, raw -> saveShot(uri, false, raw) }, initialNight=nightPro)
                else if (creative) CreativeCameraScreen(this@MainActivity, front, initialNight = openNight, initialSuper = openSuper, onBack = {
                    video = false
                    ready = false
                    restoreCamera = true
                    creative = false
                }, onSaved = { uri -> saveShot(uri, false) }, onNightPro = { selectedFront ->
                    nightPro=true;nightProFront=selectedFront;creative=false;pro=true
                })
                else CameraScreen()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (::updates.isInitialized) updates.checkAutomatically()
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun connectCamera() {
        runCatching {
            controller.setEnabledUseCases(CameraController.IMAGE_CAPTURE)
            controller.setImageCaptureMode(if(photoDetail=="Quality") ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY else ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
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
        photoCapabilities = runCatching { inspectPhotoCapabilities(this,info) }.getOrDefault(PhotoCapabilities(null,null,null))
        if(photoCapabilities.native == null) sensorPhoto = false
        val state = info.exposureState
        exposureMin = if (state.isExposureCompensationSupported) state.exposureCompensationRange.lower else 0
        exposureMax = if (state.isExposureCompensationSupported) state.exposureCompensationRange.upper else 0
        exposure = state.exposureCompensationIndex
        exposureStep = state.exposureCompensationStep.toFloat()
        nativeLowLight = Build.VERSION.SDK_INT >= 35 && info.isLowLightBoostSupported()
        availableVideoQualities = runCatching {
            Recorder.getVideoCapabilities(info).getSupportedQualities(DynamicRange.SDR)
        }.getOrDefault(emptyList())
    }

    private fun changePhotoQuality(maximum: Boolean) {
        sensorPhoto = false
        if (!ready || video || captureBusy || recordingActive || maximumPhoto == maximum) return
        runCatching {
            controller.setImageCaptureResolutionSelector(photoResolution(maximum))
            maximumPhoto = maximum
            message = if (maximum) "Highest compatible photo resolution requested" else "Fast 12 MP target · standard JPEG stream"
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
            sensorPhoto = false
            focusPoint = null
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
            focusPoint = null
            refreshCapabilities()
        }.onFailure { message = it.localizedMessage ?: "Capture mode unavailable." }
    }

    private fun fileName() = "AKA_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
    private fun saveShot(uri: Uri, isVideo: Boolean, isRaw: Boolean = false) {
        shots.removeAll { it.uri==uri }
        shots.add(0, Shot(uri, isVideo, isRaw))
        persistGallery()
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

    private fun persistGallery() {
        getPreferences(MODE_PRIVATE).edit().putString("media",shots.joinToString("\n") {
            (if(it.isVideo) "V|" else if(it.isRaw) "R|" else "P|")+it.uri.toString()
        }).apply()
    }

    // null means permission/provider failure, not proof of deletion.
    private fun mediaExists(uri:Uri):Boolean? = try {
        contentResolver.query(uri,arrayOf(MediaStore.MediaColumns._ID),null,null,null)?.use { it.moveToFirst() }
    } catch(_:Exception) { null }

    private fun removeGalleryItems(uris:Collection<Uri>) {
        if(uris.isEmpty()) return
        shots.removeAll { it.uri in uris }
        persistGallery()
    }

    private suspend fun refreshGallery() {
        val list=shots.map { it.uri }
        val missing=withContext(Dispatchers.IO) { list.filter { mediaExists(it)==false } }
        removeGalleryItems(missing)
    }

    // No unconfirmed deletion. Direct deletion works for owned captures. Other MediaStore
    // items require the platform's consent (Android 10 single item; 11+ batch).
    private fun deleteMedia(requested:List<Uri>,retried:Set<Uri> = emptySet()) {
        val targets=requested.distinct().filter { uri -> shots.any { it.uri==uri } }
        if(targets.isEmpty()) { deleteBusy=false;return }
        deleteBusy=true
        deleteNotice="Deleting selected items…"
        lifecycleScope.launch {
            val removed=mutableListOf<Uri>()
            val protected=mutableListOf<Uri>()
            var consent:android.app.PendingIntent?=null
            var rest=emptyList<Uri>()
            var failures=0
            withContext(Dispatchers.IO) {
                for((index,uri) in targets.withIndex()) {
                    try {
                        val count=contentResolver.delete(uri,null,null)
                        if(count>0 || mediaExists(uri)==false) removed.add(uri) else failures++
                    } catch(e:SecurityException) {
                        if(uri in retried) { failures++;continue }
                        if(Build.VERSION.SDK_INT>=30) protected.add(uri)
                        else if(e is RecoverableSecurityException) {
                            consent=e.userAction.actionIntent
                            protected.add(uri)
                            rest=targets.drop(index+1)
                            break
                        } else failures++
                    } catch(_:Exception) { failures++ }
                }
            }
            removeGalleryItems(removed)
            if(protected.isNotEmpty()) {
                try {
                    val request=if(Build.VERSION.SDK_INT>=30) MediaStore.createDeleteRequest(contentResolver,protected) else consent
                    requireNotNull(request)
                    consentUris=protected.toList();consentRemaining=rest
                    deleteNotice="Confirm deletion in Android."
                    deleteConsent.launch(IntentSenderRequest.Builder(request.intentSender).build())
                    return@launch
                } catch(_:Exception) { failures+=protected.size;consentUris=emptyList();consentRemaining=emptyList() }
            }
            deleteBusy=false
            deleteNotice=if(failures==0) "Deleted ${removed.size} item(s)." else "Deleted ${removed.size}; $failures could not be deleted."
        }
    }

    private fun shareMedia(items:List<Shot>) {
        if(items.isEmpty())return
        runCatching {
            val mime=if(items.all{it.isVideo}) "video/*" else if(items.none{it.isVideo}) "image/*" else "*/*"
            val intent=if(items.size==1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM,items.first().uri)
                else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM,ArrayList(items.map{it.uri}))
            intent.type=mime
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(intent,"Share captures"))
        }.onFailure { deleteNotice="Could not share captures." }
    }

    private fun applyExposureIndex(value: Int) {
        if(!ready || captureBusy || nightVideo || exposureMax <= exposureMin) return
        val index=value.coerceIn(exposureMin,exposureMax)
        if(index==exposure) return
        exposure=index
        controller.cameraControl?.setExposureCompensationIndex(index)
    }

    private fun smoothZoom(factor: Float) {
        zoomJob?.cancel()
        val start=zoom
        val end=factor.coerceIn(minZoom,maxZoom)
        zoomJob=lifecycleScope.launch {
            for(i in 1..9) {
                if(!ready || captureBusy) break
                val t=i/9f
                val eased=t*t*(3f-2f*t)
                controller.setZoomRatio(start+(end-start)*eased)
                delay(22)
            }
        }
    }

    private fun selectSensorPhoto() {
        val mode=photoCapabilities.native ?: return
        if(!ready || video || captureBusy || recordingActive) return
        changePhotoQuality(true)
        sensorPhoto=true
        frame="4:3"
        zoomJob?.cancel()
        controller.setZoomRatio(1f.coerceIn(minZoom,maxZoom))
        applyExposureIndex(0)
        flash=ImageCapture.FLASH_MODE_OFF
        controller.imageCaptureFlashMode=flash
        if(torch) controller.enableTorch(false)
        message=megapixelLabel(mode.jpeg)+" sensor • 1×, auto exposure"+(if(mode.cameraId!=photoCapabilities.activeId) " · alternate lens; preview may differ" else "")
    }

    private fun takeSensorPhoto(mode: NativePhotoMode) {
        captureBusy=true
        shutterPulse++
        nativeJob=lifecycleScope.launch {
            try {
                message="Capturing full sensor photo… hold steady"
                ready=false
                controller.unbind()
                delay(450)
                val data=captureNativeJpeg(this@MainActivity,mode,previewRotation)
                val uri=withContext(Dispatchers.IO) {
                    val values=ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME,fileName()+".jpg")
                        put(MediaStore.Images.Media.MIME_TYPE,"image/jpeg")
                        put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/AKAcam")
                        put(MediaStore.Images.Media.IS_PENDING,1)
                    }
                    val created=contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values)
                        ?: error("Could not create JPEG")
                    try {
                        contentResolver.openOutputStream(created)?.use { it.write(data) } ?: error("Could not save JPEG")
                        contentResolver.update(created,ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING,0) },null,null)
                        created
                    } catch(e: Exception) { contentResolver.delete(created,null,null); throw e }
                }
                saveShot(uri,false)
            } catch(e: TimeoutCancellationException) {
                sensorPhoto=false
                message="Sensor capture timed out. Tap shutter to use standard camera."
            } catch(e: CancellationException) {
                throw e
            } catch(e: Exception) {
                sensorPhoto=false
                message="Sensor capture unavailable. Tap shutter to use standard camera."
            } finally {
                captureBusy=false
                if(!isDestroyed && !isFinishing) connectCamera()
            }
        }
    }

    private fun takePhoto() {
        if (!ready || captureBusy || video || pendingPhotoSaves >= 2) return
        if(sensorPhoto) {
            val mode=photoCapabilities.native
            if(mode != null && frame=="4:3" && kotlin.math.abs(zoom-1f)<.05f && flash==ImageCapture.FLASH_MODE_OFF && !torch && exposure==0) {
                takeSensorPhoto(mode); return
            }
            sensorPhoto=false
            message="Sensor mode requires 4:3, 1×, flash off and EV 0. Using CameraX."
        }
        shutterPulse++
        captureBusy = true
        val uncropped = frame == "Full" || frame == "4:3"
        val detail = photoDetail
        val enhance = detail != "Natural"
        val quality = detail == "Quality"
        val selfie = SelfieOptions(front && selfieAware && enhance,front && selfieMirror,selfieBeauty,front)
        val motion = motionPhoto
        val name = fileName() + ".jpg"
        message = "Capturing photo…"
        lifecycleScope.launch {
            try {
                // In fast modes let the OEM use its normal still-capture pipeline, without
                // per-shot session option churn or blocking PreviewView bitmap readback.
                photoRequestsApplied=quality || motion
                val processing=if(photoRequestsApplied) preparePhotoProcessing(controller.cameraInfo,controller.cameraControl,motion) else null
                if(processing!=null) repeat(if(quality) 10 else 3) { if(!processing.isDone) delay(40) }
                if(quality && selfie.enabled && exposure==0 && flash==ImageCapture.FLASH_MODE_OFF && !torch && !motion &&
                    android.os.SystemClock.elapsedRealtime()-lastManualFocus>5000) meterSelfieFace(240L)
                if(uncropped && quality && !motion && flash==ImageCapture.FLASH_MODE_OFF && !torch) {
                    takeComputationalPhoto(name,selfie,true)
                    return@launch
                }
                if(uncropped) {
                    val data=awaitFullJpeg()
                    enqueuePhotoSave {
                        var fallback=false
                        val uri=saveQualityPhoto(applicationContext,name,enhance,data.first,data.second,selfie=selfie,
                            fast=!quality,onFastFallback={fallback=true})
                        uri to if(fallback) "Saved original · processing limit" else null
                    }
                } else {
                    val file=awaitCroppedJpeg()
                    enqueuePhotoSave(cleanup={file.delete()}) {
                        var fallback=false
                        val uri=saveQualityPhoto(applicationContext,name,enhance,existing=file,selfie=selfie,
                            fast=!quality,onFastFallback={fallback=true})
                        uri to if(fallback) "Saved original · processing limit" else null
                    }
                }
            } catch(e:TimeoutCancellationException) { recoverPhotoCamera() }
            catch(e:CancellationException) { finishPhotoCapture();throw e }
            catch(e:Exception) { photoFailed(e.localizedMessage) }
        }
    }

    private suspend fun awaitCroppedJpeg():File {
        val file=File.createTempFile("aka-crop-", ".jpg",cacheDir)
        try {
            return withTimeout(8000) {
                suspendCancellableCoroutine { continuation ->
                    controller.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(),captureExecutor,
                        object:ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(result:ImageCapture.OutputFileResults) {
                                if(continuation.isActive) continuation.resume(file) else file.delete()
                            }
                            override fun onError(exception:ImageCaptureException) {
                                file.delete()
                                if(continuation.isActive) continuation.resumeWithException(exception)
                            }
                        })
                }
            }
        } catch(e:Throwable) { file.delete();throw e }
    }

    private suspend fun awaitFullJpeg(): Pair<ByteArray,Int> = withTimeout(8000) {
        suspendCancellableCoroutine { continuation ->
            try {
                controller.takePicture(captureExecutor,
                    object : ImageCapture.OnImageCapturedCallback() {
                        override fun onCaptureSuccess(image: ImageProxy) {
                            try {
                                if (!continuation.isActive) return
                                require(image.format == android.graphics.ImageFormat.JPEG) { "JPEG capture unavailable" }
                                val buffer=image.planes[0].buffer
                                buffer.rewind()
                                val data=ByteArray(buffer.remaining()).also { buffer.get(it) }
                                continuation.resume(data to image.imageInfo.rotationDegrees)
                            } catch(e: Exception) {
                                if(continuation.isActive) continuation.resumeWithException(e)
                            } catch(e:OutOfMemoryError) {
                                if(continuation.isActive) continuation.resumeWithException(IllegalStateException("Not enough memory for full photo"))
                            } finally { image.close() }
                        }
                        override fun onError(exception: ImageCaptureException) {
                            if(continuation.isActive) continuation.resumeWithException(exception)
                        }
                    })
            } catch(e: Exception) { if(continuation.isActive) continuation.resumeWithException(e) }
        }
    }

    private suspend fun meterSelfieFace(settleMs:Long) {
        val preview=selfiePreview ?: return
        if(!preview.isAttachedToWindow || preview.width<=0 || preview.height<=0)return
        try {
            val bitmap=preview.bitmap ?: return
            val face=withContext(Dispatchers.Default) {
                try { detectSelfieFaces(bitmap).maxByOrNull { it.rx*it.ry } } finally { bitmap.recycle() }
            } ?: return
            val control=controller.cameraControl ?: return
            val info=controller.cameraInfo ?: return
            val point=preview.meteringPointFactory.createPoint(face.x*preview.width,face.y*preview.height,.18f)
            val action=androidx.camera.core.FocusMeteringAction.Builder(point,androidx.camera.core.FocusMeteringAction.FLAG_AE)
                .setAutoCancelDuration(5,TimeUnit.SECONDS).build()
            if(info.isFocusMeteringSupported(action)) {
                control.startFocusAndMetering(action)
                lastAutoFaceMeter=android.os.SystemClock.elapsedRealtime()
                delay(settleMs)
            }
        } catch(e:CancellationException){throw e}
        catch(_:Exception){ /* standard AE remains available */ }
        catch(_:OutOfMemoryError){ /* optional preview analysis */ }
    }

    private suspend fun takeComputationalPhoto(name: String,selfie:SelfieOptions,quality:Boolean) {
        val frames=mutableListOf<NightFrame>()
        val originalEv=exposure
        var bracketRequested=false
        var handedOff=false
        suspend fun acquire(bracket: Boolean) {
            val (data,rotation)=awaitFullJpeg()
            val file=File.createTempFile("aka-smart-", ".jpg",cacheDir)
            try {
                withContext(Dispatchers.IO) { writeFullPhotoJpeg(file,data,rotation) }
                frames.add(NightFrame(file,bracket))
            } catch(e:Throwable) { file.delete(); throw e }
        }
        try {
            message="Smart photo · hold steady"
            acquire(false)
            val plan=withContext(Dispatchers.IO) { planFastCapture(frames.first().file,quality) }
            var moving=false
            // A failed extra shot must not discard the successfully captured reference.
            for (i in 2..plan.frames) {
                message="Smart capture · $i/${plan.frames}"
                try {
                    acquire(false)
                    if(!quality && i < plan.frames && withContext(Dispatchers.IO) {
                        fastCaptureMotion(frames.first().file,frames.last().file)
                    }) { moving=true; break }
                }
                catch(e: TimeoutCancellationException) { break }
                catch(e: CancellationException) { throw e }
                catch(_: Exception) { break }
            }
            val bracketIndex=if(exposureStep>0f) (originalEv-(1f/exposureStep).roundToInt().coerceAtLeast(1)).coerceAtLeast(exposureMin) else originalEv
            if(!moving && frames.size>=2 && bracketIndex<originalEv && (plan.bracket || (quality && selfie.enabled && withContext(Dispatchers.IO) { runCatching { selfieFaceNeedsBracket(frames.first().file) }.getOrDefault(false) }))) {
                val control=controller.cameraControl
                if(control!=null) {
                    bracketRequested=true
                    try {
                        val future=control.setExposureCompensationIndex(bracketIndex)
                        withContext(Dispatchers.IO) { future.get(2,TimeUnit.SECONDS) }
                        delay(250)
                        message="Smart HDR · highlight exposure"
                        acquire(true)
                    } catch(e: TimeoutCancellationException) { /* retain normal frames */ }
                    catch(e: CancellationException) { throw e }
                    catch(_: Exception) { /* retain normal frames */ }
                    finally {
                        runCatching { control.setExposureCompensationIndex(originalEv) }
                    }
                }
            }
            if(bracketRequested) {
                runCatching { controller.cameraControl?.setExposureCompensationIndex(originalEv) }
                bracketRequested=false
            }
            val captured=frames.toList()
            handedOff=true
            enqueuePhotoSave(cleanup={captured.forEach { it.file.delete() }}) {
                val result=saveComputationalPhoto(applicationContext,captured,name,false,selfie)
                result.uri to ("Saved · ${result.width} × ${result.height} · ${result.used}/${captured.size} frames" +
                    (if(result.hdr) " · HDR" else if(!result.processed) " · original" else ""))
            }
        } catch(e: TimeoutCancellationException) { recoverPhotoCamera() }
        catch(e: CancellationException) { throw e }
        catch(e: Exception) { message=e.localizedMessage ?: "Smart photo failed." }
        finally {
            if(bracketRequested) runCatching { controller.cameraControl?.setExposureCompensationIndex(originalEv) }
            if(!handedOff) {
                frames.forEach { it.file.delete() }
                finishPhotoCapture()
            }
        }
    }

    // Only one full-resolution renderer at a time; at most two accepted jobs.
    // Finish an accepted save even if the activity is recreated while the process lives.
    private fun enqueuePhotoSave(cleanup:()->Unit={}, save:()->Pair<Uri,String?>) {
        pendingPhotoSaves++
        finishPhotoCapture()
        message="Photo captured · processing"
        lifecycleScope.launch(start=CoroutineStart.UNDISPATCHED) {
            try {
                val result=withContext(NonCancellable) {
                    photoSaveMutex.withLock { withContext(Dispatchers.IO) { try { save() } finally { cleanup() } } }
                }
                if(!isDestroyed) {
                    val current=message
                    saveShot(result.first,false)
                    if(captureBusy || recordingActive) message=current
                    else result.second?.let { message=it }
                }
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { message=e.localizedMessage ?: "Photo save failed." }
            finally { pendingPhotoSaves-- }
        }
    }

    private fun finishPhotoCapture() {
        // Always release the shutter even if a vendor rejects resetting capture options.
        val reset=photoRequestsApplied
        photoRequestsApplied=false
        captureBusy = false
        if(reset) runCatching { resetPhotoProcessing(controller.cameraControl) }
    }

    private fun recoverPhotoCamera() {
        finishPhotoCapture()
        ready=false
        message="Capture timed out · restarting camera"
        runCatching { controller.unbind() }
        if(!isDestroyed && !isFinishing) connectCamera()
    }

    private fun photoFailed(reason: String?) {
        finishPhotoCapture()
        message = reason ?: "Photo failed."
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
        nativeJob?.cancel()
        zoomJob?.cancel()
        super.onStop()
    }

    @Composable
    private fun GalleryImage(uri:Uri,size:Int,modifier:Modifier,crop:Boolean) {
        var image by remember(uri,size) { mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(uri,size) {
            image=withContext(Dispatchers.IO) {
                try {
                    if(size<=320) contentResolver.loadThumbnail(uri,android.util.Size(size,size),null)
                    else ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver,uri)) { decoder,info,_ ->
                        decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                        val s=info.size
                        val scale=minOf(1f,size.toFloat()/maxOf(s.width,s.height))
                        decoder.setTargetSize((s.width*scale).toInt().coerceAtLeast(1),(s.height*scale).toInt().coerceAtLeast(1))
                    }
                } catch(_:Exception) { null } catch(_:OutOfMemoryError) { null }
            }
        }
        val bitmap=image
        if(bitmap!=null) Image(bitmap.asImageBitmap(),contentDescription=null,modifier=modifier,
            contentScale=if(crop) ContentScale.Crop else ContentScale.Fit)
        else Box(modifier.background(Surface),contentAlignment=Alignment.Center) { CameraGlyph("gallery",Color.Gray,Modifier.size(20.dp)) }
    }

    @Composable
    private fun ZoomableGalleryPhoto(uri:Uri,modifier:Modifier,onBrowse:(Int)->Unit,onToggleChrome:()->Unit) {
        var image by remember(uri) { mutableStateOf<Bitmap?>(null) }
        var loading by remember(uri) { mutableStateOf(true) }
        var limited by remember(uri) { mutableStateOf(false) }
        LaunchedEffect(uri) {
            val result=withContext(Dispatchers.IO) {
                fun decode(maxPixels:Long,hardware:Boolean):Pair<Bitmap,Boolean>? = try {
                    var scaled=false
                    val bitmap=ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver,uri)) { decoder,info,_ ->
                        decoder.allocator=if(hardware) ImageDecoder.ALLOCATOR_HARDWARE else ImageDecoder.ALLOCATOR_SOFTWARE
                        val w=info.size.width;val h=info.size.height
                        val scale=minOf(1.0,kotlin.math.sqrt(maxPixels.toDouble()/(w.toDouble()*h)),
                            8192.0/maxOf(w,h))
                        scaled=scale<.999
                        if(scaled)decoder.setTargetSize((w*scale).toInt().coerceAtLeast(1),(h*scale).toInt().coerceAtLeast(1))
                    }
                    bitmap to scaled
                } catch(_:Exception){null} catch(_:OutOfMemoryError){null}
                decode(24_000_000L,true) ?: decode(8_000_000L,false) ?: decode(4_000_000L,false)
            }
            image=result?.first;limited=result?.second==true;loading=false
        }
        Box(modifier.background(Color.Black),contentAlignment=Alignment.Center) {
            val bitmap=image
            if(bitmap!=null) {
                AndroidView(factory={GalleryZoomView(it)},update={
                    it.onBrowse=onBrowse;it.onToggleChrome=onToggleChrome;it.showPhoto(bitmap)
                },modifier=Modifier.fillMaxSize())
                if(limited)Text("Large image · memory-safe preview",color=Color.White,fontSize=10.sp,
                    modifier=Modifier.align(Alignment.BottomCenter).padding(6.dp).background(Color.Black.copy(alpha=.7f)).padding(4.dp))
            } else if(loading) CircularProgressIndicator(color=Lime)
            else Text("Photo unavailable",color=Color.White)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    @Composable
    @OptIn(ExperimentalFoundationApi::class)
    private fun CameraScreen() {
        var grid by remember { mutableStateOf(false) }
        var controlsOpen by remember { mutableStateOf(false) }
        var showDiagnostics by remember { mutableStateOf(false) }
        var overflow by remember { mutableStateOf(false) }
        var showUpdates by remember { mutableStateOf(false) }
        if (showUpdates) UpdateScreen(updates) { showUpdates = false }
        var visibleMessage by remember { mutableStateOf("") }
        var blink by remember { mutableStateOf(false) }
        val flashAlpha by animateFloatAsState(if(blink) .42f else 0f,tween(if(blink) 45 else 180),label="shutter flash")
        LaunchedEffect(shutterPulse) { if(shutterPulse>0) { blink=true; delay(65); blink=false } }
        LaunchedEffect(message) { visibleMessage=message.trim(); delay(if(message.startsWith("Saved") || message.contains("saved")) 2800L else 4200L); visibleMessage="" }
        LaunchedEffect(focusToken) { if(focusPoint!=null) { delay(5200); focusPoint=null } }
        var timer by remember { mutableIntStateOf(0) }
        var count by remember { mutableIntStateOf(0) }
        var gallery by remember { mutableStateOf(false) }
        var galleryPaused by remember { mutableStateOf(false) }
        var selected by remember { mutableStateOf<Shot?>(null) }
        var photoFullscreen by remember { mutableStateOf(false) }
        LaunchedEffect(selected?.uri) { if(selected==null || selected?.isVideo==true || selected?.isRaw==true) photoFullscreen=false }
        var editor by remember { mutableStateOf<Shot?>(null) }
        var selecting by remember { mutableStateOf(false) }
        var selectedUris by remember { mutableStateOf(setOf<Uri>()) }
        var confirmDelete by remember { mutableStateOf(emptyList<Uri>()) }
        var infoItem by remember { mutableStateOf<Shot?>(null) }
        LaunchedEffect(shots.size) {
            val current=shots.map{it.uri}.toSet()
            selectedUris=selectedUris.intersect(current)
            if(selected?.uri?.let{it !in current}==true) selected=null
        }
        fun toggleSelection(uri:Uri) { selectedUris=if(uri in selectedUris) selectedUris-uri else selectedUris+uri }
        fun exitSelection() { selecting=false;selectedUris=emptySet() }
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
                refreshGallery()
            } else if (galleryPaused) {
                galleryPaused = false
                video = false
                connectCamera()
            }
        }
        BackHandler(gallery || selected != null) {
            if(deleteBusy) return@BackHandler
            if(photoFullscreen) photoFullscreen=false else if(selected!=null) selected=null else if(selecting) exitSelection() else gallery=false
        }
        LaunchedEffect(count) {
            if (count > 0) {
                delay(1000)
                if (count == 1) takePhoto()
                count--
            }
        }
        DisposableEffect(gallery, editor, showUpdates, photoFullscreen) {
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            if ((!gallery || photoFullscreen) && editor == null && !showUpdates) {
                bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                bars.hide(WindowInsetsCompat.Type.statusBars())
            } else bars.show(WindowInsetsCompat.Type.statusBars())
            onDispose { bars.show(WindowInsetsCompat.Type.statusBars()) }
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
        Column(Modifier.fillMaxSize().background(Background).then(if(gallery && !photoFullscreen) Modifier.systemBarsPadding() else Modifier),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (gallery) {
                val item=selected
                if(confirmDelete.isNotEmpty()) AlertDialog(
                    onDismissRequest={confirmDelete=emptyList()},
                    title={Text("Delete ${confirmDelete.size} item(s)?")},
                    text={Text("This permanently deletes the selected photos or videos from device storage, not just this list.")},
                    confirmButton={TextButton(onClick={
                        val targets=confirmDelete;confirmDelete=emptyList()
                        deleteMedia(targets);exitSelection()
                    }){Text("Delete",color=Color(0xFFFF7777))}},
                    dismissButton={TextButton(onClick={confirmDelete=emptyList()}){Text("Cancel")}})
                infoItem?.let { shot ->
                    var details by remember(shot.uri) { mutableStateOf("Loading…") }
                    LaunchedEffect(shot.uri) {
                        details=withContext(Dispatchers.IO) {
                            runCatching {
                                contentResolver.query(shot.uri,arrayOf(MediaStore.MediaColumns.DISPLAY_NAME,MediaStore.MediaColumns.SIZE,MediaStore.MediaColumns.WIDTH,MediaStore.MediaColumns.HEIGHT,MediaStore.MediaColumns.RELATIVE_PATH),null,null,null)?.use { c ->
                                    if(c.moveToFirst()) "${c.getString(0)}\n${c.getInt(2)} × ${c.getInt(3)}\n${String.format(Locale.US,"%.2f MB",c.getLong(1)/1000000.0)}\n${c.getString(4)}" else "File unavailable"
                                } ?: "File unavailable"
                            }.getOrDefault("File information unavailable")
                        }
                    }
                    AlertDialog(onDismissRequest={infoItem=null},title={Text("File information")},text={Text(details)},confirmButton={TextButton(onClick={infoItem=null}){Text("Close")}})
                }
                if(!photoFullscreen) Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
                    TextButton(enabled=!deleteBusy,onClick={if(item!=null) selected=null else if(selecting) exitSelection() else gallery=false}){Text("Back")}
                    Text(if(item!=null) "${(shots.indexOfFirst{it.uri==item.uri}+1).coerceAtLeast(1)} / ${shots.size}" else if(selecting) "${selectedUris.size} selected" else "${shots.size} captures",modifier=Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
                    if(item==null && selecting) TextButton(enabled=!deleteBusy,onClick={
                        selectedUris=if(selectedUris.size==shots.size) emptySet() else shots.map{it.uri}.toSet()
                    }){Text(if(selectedUris.size==shots.size) "Clear all" else "Select all")}
                    else if(item==null) {
                        TextButton(enabled=shots.isNotEmpty() && !deleteBusy,onClick={selecting=true}){Text("Select")}
                        TextButton(enabled=!deleteBusy,onClick={importPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))}){Text("Import")}
                    }
                }
                if(deleteBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if(deleteNotice.isNotBlank()) Text(deleteNotice,color=Color.LightGray,fontSize=12.sp,modifier=Modifier.padding(horizontal=16.dp,vertical=4.dp))
                if(selecting && item==null) Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),horizontalArrangement=Arrangement.SpaceEvenly) {
                    TextButton(enabled=selectedUris.isNotEmpty() && !deleteBusy,onClick={shareMedia(shots.filter{it.uri in selectedUris})}){Text("Share")}
                    TextButton(enabled=selectedUris.isNotEmpty() && !deleteBusy,onClick={confirmDelete=selectedUris.toList()}){Text("Delete",color=if(selectedUris.isNotEmpty()) Color(0xFFFF7777) else Color.Gray)}
                }
                if(item!=null) {
                    if(!photoFullscreen) Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),horizontalArrangement=Arrangement.SpaceEvenly) {
                        TextButton(enabled=!deleteBusy,onClick={shareMedia(listOf(item))}){Text("Share")}
                        TextButton(enabled=!deleteBusy && !item.isRaw,onClick={editor=item}){Text("Edit")}
                        TextButton(enabled=!deleteBusy,onClick={infoItem=item}){Text("Info")}
                        TextButton(enabled=!deleteBusy,onClick={confirmDelete=listOf(item.uri)}){Text("Delete",color=Color(0xFFFF7777))}
                    }
                    if(item.isVideo) key(item.uri) { AndroidView(factory={context ->
                        VideoView(context).apply{setVideoURI(item.uri);setOnPreparedListener{start()}}
                    },modifier=Modifier.weight(1f).fillMaxWidth()) }
                    else if(item.isRaw) Column(Modifier.fillMaxWidth().padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                        Text("RAW / DNG")
                        Text("Open this unprocessed photo in a RAW-compatible editor.")
                        Button(onClick={runCatching {
                            val intent=Intent(Intent.ACTION_VIEW).setDataAndType(item.uri,"image/x-adobe-dng").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            startActivity(Intent.createChooser(intent,"Open RAW photo"))
                        }.onFailure{deleteNotice="No RAW viewer available."}}){Text("Open DNG")}
                    } else key(item.uri) {
                        ZoomableGalleryPhoto(item.uri,Modifier.weight(1f).fillMaxWidth(),onBrowse={step ->
                            val index=shots.indexOfFirst{it.uri==item.uri}
                            if(index>=0)shots.getOrNull(index+step)?.let{selected=it}
                        },onToggleChrome={photoFullscreen=!photoFullscreen})
                    }
                    if(!photoFullscreen) Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically) {
                        val index=shots.indexOfFirst{it.uri==item.uri}
                        TextButton(enabled=index>0,onClick={selected=shots.getOrNull(index-1)}){Text("Previous")}
                        if(!item.isRaw && !item.isVideo)TextButton(onClick={photoFullscreen=true}){Text("Full screen")}
                        TextButton(enabled=index>=0 && index<shots.lastIndex,onClick={selected=shots.getOrNull(index+1)}){Text("Next")}
                    }
                } else if(shots.isEmpty()) Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
                    Text("Your captures will appear here.")
                } else LazyVerticalGrid(columns=GridCells.Fixed(3),contentPadding=PaddingValues(4.dp),
                    verticalArrangement=Arrangement.spacedBy(4.dp),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    items(shots,key={it.uri.toString()}) { shot ->
                        val checked=shot.uri in selectedUris
                        Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(Surface)
                            .border(if(checked) 3.dp else 0.dp,if(checked) Lime else Color.Transparent,RoundedCornerShape(8.dp))
                            .combinedClickable(enabled=!deleteBusy,onClick={if(selecting) toggleSelection(shot.uri) else selected=shot},
                                onLongClick={selecting=true;selectedUris=selectedUris+shot.uri}),contentAlignment=Alignment.Center) {
                            if(shot.isRaw) Text("RAW / DNG",color=Lime) else GalleryImage(shot.uri,320,Modifier.fillMaxSize(),true)
                            if(shot.isVideo) Text("▶",color=Color.White,modifier=Modifier.align(Alignment.BottomStart).padding(8.dp).background(Color.Black.copy(alpha=.7f),RoundedCornerShape(4.dp)).padding(4.dp))
                            if(selecting) Box(Modifier.align(Alignment.TopEnd).padding(7.dp).size(25.dp)
                                .background(if(checked) Lime else Color.Black.copy(alpha=.6f),CircleShape).border(1.dp,Color.White,CircleShape),contentAlignment=Alignment.Center) {
                                if(checked) Text("✓",color=Color.Black,fontWeight=FontWeight.Bold)
                            }
                        }
                    }
                }
                return@Column
            }
            val busy = captureBusy || recordingActive || count > 0 || nightRequestPending
            val canChange = ready && !busy
            fun openCreative(night: Boolean, superRes: Boolean = false) {
                if (!canChange || pendingPhotoSaves>0) { if(pendingPhotoSaves>0) message="Wait for pending photos before opening advanced modes.";return }
                if (nightVideo) toggleNightVideoMode(false)
                if (torch) controller.enableTorch(false)
                controller.unbind()
                ready = false
                openNight = night
                openSuper = superRes
                creative = true
            }
            BackHandler(controlsOpen) { controlsOpen = false }
            if(showDiagnostics) {
                AlertDialog(onDismissRequest={showDiagnostics=false},title={Text("Camera diagnostics")},
                    text={Column(Modifier.heightIn(max=390.dp).verticalScroll(rememberScrollState())) {
                        Text(photoCapabilities.diagnostic,fontSize=12.sp,color=Color.White)
                    }},confirmButton={
                        TextButton(onClick={
                            val clipboard=getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("AKAcam camera report",photoCapabilities.diagnostic))
                            message="Camera report copied";showDiagnostics=false
                        }){Text("Copy report")}
                    },dismissButton={TextButton(onClick={showDiagnostics=false}){Text("Close")}})
            }
            Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                if (cameraAllowed) {
                    BoxWithConstraints(Modifier.align(Alignment.Center).then(
                        if(if(video) fullVideoPreview else frame=="Full") Modifier.fillMaxSize()
                        else Modifier.aspectRatio(if(video) 9f/16f else when(frame) { "16:9"->9f/16f; "1:1"->1f; else->3f/4f })
                    )) {
                        AndroidView(factory = { context ->
                            PreviewView(context).apply {
                                selfiePreview=this
                                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                scaleType = PreviewView.ScaleType.FILL_CENTER
                                // PreviewView still receives native tap focus and pinch zoom.
                                var start=Offset.Zero
                                var multi=false
                                setOnTouchListener { view,event ->
                                    if(captureBusy) return@setOnTouchListener true
                                    if(event.actionMasked==MotionEvent.ACTION_DOWN) { start=Offset(event.x,event.y); multi=false; zoomJob?.cancel() }
                                    if(event.pointerCount>1) { multi=true; sensorPhoto=false }
                                    if(event.actionMasked==MotionEvent.ACTION_UP && !multi && ready && !captureBusy &&
                                        (Offset(event.x,event.y)-start).getDistance()<24f) {
                                        focusPoint=Offset((event.x/view.width.coerceAtLeast(1)).coerceIn(0f,1f), (event.y/view.height.coerceAtLeast(1)).coerceIn(0f,1f))
                                        focusToken++
                                        lastManualFocus=android.os.SystemClock.elapsedRealtime()
                                    }
                                    false
                                }
                                previewRotation=display?.rotation ?: AndroidSurface.ROTATION_0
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
                        }, update={ view -> previewRotation=view.display?.rotation ?: AndroidSurface.ROTATION_0 }, modifier = Modifier.fillMaxSize())
                        if(grid) Canvas(Modifier.fillMaxSize()) {
                            for(i in 1..2) {
                                val x=size.width*i/3; val y=size.height*i/3
                                drawLine(Color.White.copy(alpha=.45f),Offset(x,0f),Offset(x,size.height),1f)
                                drawLine(Color.White.copy(alpha=.45f),Offset(0f,y),Offset(size.width,y),1f)
                            }
                        }
                        val focus=focusPoint
                        if(focus!=null && !controlsOpen && !captureBusy) {
                            val left=(maxWidth*focus.x-26.dp).coerceIn(0.dp,(maxWidth-52.dp).coerceAtLeast(0.dp))
                            val top=(maxHeight*focus.y-26.dp).coerceIn(0.dp,(maxHeight-52.dp).coerceAtLeast(0.dp))
                            Box(Modifier.offset(x=left,y=top).size(52.dp).border(1.dp,Lime,RoundedCornerShape(5.dp)))
                            if(exposureMax>exposureMin && !nightVideo && !recordingActive) {
                                val side=if(focus.x>.64f) (left-46.dp).coerceAtLeast(0.dp) else (left+56.dp).coerceAtMost((maxWidth-42.dp).coerceAtLeast(0.dp))
                                Column(Modifier.offset(x=side,y=(top-26.dp).coerceIn(0.dp,(maxHeight-104.dp).coerceAtLeast(0.dp)))
                                    .width(42.dp).background(Color.Black.copy(alpha=.65f),RoundedCornerShape(9.dp)).padding(vertical=2.dp),
                                    horizontalAlignment=Alignment.CenterHorizontally) {
                                    Text("+",color=Lime,fontSize=20.sp,modifier=Modifier.clickable { sensorPhoto=false; applyExposureIndex(exposure+1); focusToken++ }.padding(7.dp))
                                    Text(String.format(Locale.US,"%+.1f", exposure*exposureStep),color=Color.White,fontSize=10.sp,maxLines=1)
                                    Text("−",color=Lime,fontSize=20.sp,modifier=Modifier.clickable { sensorPhoto=false; applyExposureIndex(exposure-1); focusToken++ }.padding(7.dp))
                                }
                            }
                        }
                        if(flashAlpha>.001f) Box(Modifier.fillMaxSize().background(Color.White.copy(alpha=flashAlpha)))
                        if(nightVideo) Text(if(lowLightWorking) "LOW LIGHT" else "EV ASSIST",
                            color=Lime, fontSize=11.sp, modifier=Modifier.align(Alignment.TopStart).statusBarsPadding().padding(top=64.dp,start=12.dp)
                                .background(Color.Black.copy(alpha=.65f), RoundedCornerShape(4.dp)).padding(6.dp))
                        if(count > 0) Text(count.toString(), style=MaterialTheme.typography.displayLarge, color=Color.White,
                            modifier=Modifier.align(Alignment.Center))
                        if(recordingActive) Row(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top=64.dp)
                            .background(Color(0xFFB91C30),RoundedCornerShape(5.dp)).padding(horizontal=10.dp,vertical=5.dp),
                            verticalAlignment=Alignment.CenterVertically) {
                            Box(Modifier.size(7.dp).background(Color.White,CircleShape))
                            Spacer(Modifier.width(6.dp))
                            Text(String.format(Locale.US,"%02d:%02d",videoSeconds/60,videoSeconds%60),color=Color.White,fontSize=12.sp)
                        }

                    }
                } else Button(onClick = { cameraPermission.launch(Manifest.permission.CAMERA) }) { Text("Enable camera") }
                if((visibleMessage.isNotBlank() || pendingPhotoSaves>0) && !controlsOpen && !recordingActive) {
                    Text(if(!captureBusy && pendingPhotoSaves>0) if(pendingPhotoSaves>=2) "Saving 2 photos · please wait" else "Saving photo · camera ready" else visibleMessage,color=Color.White,fontSize=11.sp,maxLines=3,modifier=Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top=64.dp,start=12.dp,end=12.dp).background(Color.Black.copy(alpha=.78f),RoundedCornerShape(8.dp)).padding(horizontal=12.dp,vertical=7.dp))
                }

            }

            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha=.62f), Color.Transparent))).statusBarsPadding().displayCutoutPadding().height(56.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.clip(RoundedCornerShape(6.dp)).clickable(enabled=canChange) { controlsOpen = !controlsOpen }
                    .padding(horizontal=8.dp, vertical=10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (video) videoQualityLabel(videoQuality) else if(sensorPhoto) megapixelLabel(photoCapabilities.native?.jpeg) else if(maximumPhoto) "Auto max" else "Fast 12 MP",
                        fontSize=13.sp, fontWeight=FontWeight.SemiBold, color=Color.White)
                    Spacer(Modifier.width(5.dp))
                    CameraGlyph("chevron", Color.LightGray, Modifier.size(14.dp))
                }
                Spacer(Modifier.weight(1f))
                if (!video) CameraAction(when(flash){ImageCapture.FLASH_MODE_OFF->"flashoff";ImageCapture.FLASH_MODE_AUTO->"flashauto";else->"flash"}, "Flash: " + when(flash) {
                    ImageCapture.FLASH_MODE_ON -> "on"; ImageCapture.FLASH_MODE_AUTO -> "auto"; else -> "off"
                }, selected=flash != ImageCapture.FLASH_MODE_OFF, enabled=hasFlash && canChange) {
                    flash = when(flash) {
                        ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_ON
                        ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_AUTO
                        else -> ImageCapture.FLASH_MODE_OFF
                    }
                    controller.imageCaptureFlashMode = flash
                    if(flash != ImageCapture.FLASH_MODE_OFF) sensorPhoto=false
                }
                CameraAction("torch", "Torch", selected=torch, enabled=hasFlash && !captureBusy && !nightVideo) { if(!torch) sensorPhoto=false; controller.enableTorch(!torch) }
                CameraAction("grid", "Grid lines", selected=grid) { grid = !grid }
                Box {
                    CameraAction("more", if (updates.available != null) "More options · update available" else "More options", selected=updates.available!=null, enabled=!busy) { overflow = true }
                    DropdownMenu(expanded=overflow,onDismissRequest={overflow=false}) {
                        DropdownMenuItem(text={Text("Camera settings")},onClick={overflow=false;controlsOpen=true},enabled=canChange)
                        DropdownMenuItem(text={Text(if(updates.available!=null) "Updates · new version" else "Updates")},onClick={overflow=false;controlsOpen=false;showUpdates=true})
                    }
                }
            }

                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(alpha=.70f))))
                    .navigationBarsPadding().displayCutoutPadding(), horizontalAlignment=Alignment.CenterHorizontally) {
                if(controlsOpen) Column(Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(topStart=14.dp,topEnd=14.dp)).background(Color(0xF2161616))
                    .heightIn(max=280.dp).verticalScroll(rememberScrollState()).padding(horizontal=16.dp,vertical=8.dp),
                    verticalArrangement=Arrangement.spacedBy(2.dp)) {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Text("Camera settings",color=Color.White,fontSize=15.sp,fontWeight=FontWeight.Medium,modifier=Modifier.weight(1f))
                        CameraAction("close","Close settings") { controlsOpen=false }
                    }
                    HorizontalDivider(color=Color(0xFF373737))
                    if(video) {
                        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                            (listOf(Quality.HIGHEST)+availableVideoQualities).distinct().forEach { quality ->
                                CameraChoice(videoQualityLabel(quality), videoQuality==quality,canChange && !nightVideo) { changeVideoQuality(quality) }
                            }
                        }
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text("Full-screen viewfinder",color=Color.White,fontSize=13.sp,modifier=Modifier.weight(1f))
                            Switch(checked=fullVideoPreview,onCheckedChange={fullVideoPreview=it;focusPoint=null},enabled=canChange)
                        }
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text("Low-light video",color=Color.White,fontSize=13.sp,modifier=Modifier.weight(1f))
                            Switch(checked=nightVideo,onCheckedChange={toggleNightVideoMode(it)},enabled=canChange && (nativeLowLight || exposureMax>exposureMin))
                            TextButton(enabled=canChange,onClick={audioPermission.launch(Manifest.permission.RECORD_AUDIO)}) { Text(if(audioAllowed) "Mic on" else "Mic off",fontSize=12.sp) }
                        }
                    } else {
                        Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            CameraChoice("Auto max",maximumPhoto && !sensorPhoto,canChange) { changePhotoQuality(true) }
                            CameraChoice("Fast 12 MP",!maximumPhoto && !sensorPhoto,canChange) { changePhotoQuality(false) }
                            photoCapabilities.native?.let { mode ->
                                CameraChoice(megapixelLabel(mode.jpeg)+(if(mode.cameraId!=photoCapabilities.activeId) " alternate" else " sensor"),sensorPhoto,canChange) { selectSensorPhoto() }
                            }
                        }
                        Text("Active lens JPEG max: "+megapixelLabel(photoCapabilities.largest)+". "+(if(photoCapabilities.native!=null) "Sensor capture: 1×, flash off, auto exposure; preview may differ." else "No eligible native high-res JPEG found."),color=Color(0xFFB0B0B0),fontSize=10.sp,maxLines=2)
                        TextButton(onClick={controlsOpen=false;openCreative(false,true)},enabled=canChange) {Text("Super Resolution · 25 / 50 / 100 MP",fontSize=12.sp)}
                        TextButton(onClick={showDiagnostics=true},enabled=canChange) {Text("Camera diagnostics · copy report",fontSize=12.sp)}
                        TextButton(onClick={controlsOpen=false;showUpdates=true},enabled=!busy) {Text("App updates",fontSize=12.sp)}
                        Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            listOf("Full","4:3","16:9","1:1").forEach { ratio ->
                                CameraChoice(ratio,frame==ratio,canChange) { if(ratio!="4:3") sensorPhoto=false;frame=ratio;focusPoint=null }
                            }
                            CameraChoice(if(timer==0) "Timer off" else "Timer "+timer+"s",timer>0,canChange) { timer=when(timer){0->3;3->10;else->0} }
                        }
                        if(frame=="Full") Text("Full-screen preview; saved photo uses the full available 4:3 JPEG.",color=Color.LightGray,fontSize=11.sp)
                        Text("Photo detail",color=Color.White,fontSize=12.sp)
                        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            listOf("Smart","Enhanced","Quality","Natural").forEach { detail ->
                                CameraChoice(detail,photoDetail==detail,canChange && !sensorPhoto) {
                                    runCatching { controller.setImageCaptureMode(if(detail=="Quality") ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY else ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY) }
                                        .onFailure { message="Camera mode unavailable";return@CameraChoice }
                                    photoDetail=detail
                                    getPreferences(MODE_PRIVATE).edit().putString("photoDetailV10",detail).apply()
                                }
                            }
                        }
                        Text(when(photoDetail) {
                            "Smart" -> "Fast single-frame adaptive capture. Use Quality for multi-frame HDR or Night for very dark scenes."
                            "Quality" -> "Three-frame noise reduction and highlight recovery. Hold steady; flash, crop or motion priority use single-frame enhancement."
                            "Enhanced" -> "Fast full-resolution enhancement. If processing exceeds its budget, keep the original instead."
                            else -> "Preserve original camera JPEG and fine texture."
                        },color=Color.LightGray,fontSize=11.sp)
                        if(front) {
                            Text("Intelligent selfie",color=Lime,fontSize=12.sp,fontWeight=FontWeight.SemiBold)
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text("Face-aware tone (Quality: exposure too)",color=Color.White,fontSize=12.sp,modifier=Modifier.weight(1f))
                                Switch(checked=selfieAware,onCheckedChange={selfieAware=it;getPreferences(MODE_PRIVATE).edit().putBoolean("selfieAware",it).apply()},enabled=canChange && !sensorPhoto && photoDetail!="Natural")
                            }
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text("Mirror saved selfies",color=Color.White,fontSize=12.sp,modifier=Modifier.weight(1f))
                                Switch(checked=selfieMirror,onCheckedChange={selfieMirror=it;getPreferences(MODE_PRIVATE).edit().putBoolean("selfieMirror",it).apply()},enabled=canChange && !sensorPhoto)
                            }
                            Text("Beauty · $selfieBeauty% (texture-preserving)",color=Color.LightGray,fontSize=11.sp)
                            Slider(value=selfieBeauty.toFloat(),onValueChange={selfieBeauty=it.roundToInt()},
                                onValueChangeFinished={getPreferences(MODE_PRIVATE).edit().putInt("selfieBeauty",selfieBeauty).apply()},
                                valueRange=0f..100f,enabled=canChange && selfieAware && photoDetail!="Natural" && !sensorPhoto)
                            Text("Smart or Enhanced: local shadow correction on detected faces. Natural preserves the camera JPEG.",color=Color.LightGray,fontSize=11.sp)
                        }
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text("Motion priority (more light recommended)",color=Color.White,fontSize=12.sp,modifier=Modifier.weight(1f))
                            Switch(checked=motionPhoto,onCheckedChange={motionPhoto=it;getPreferences(MODE_PRIVATE).edit().putBoolean("motionPriority",it).apply()},enabled=canChange && !sensorPhoto)
                        }
                    }
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(String.format(Locale.US,"%.1f×",zoom),modifier=Modifier.width(59.dp),color=Color.White,fontSize=13.sp)
                        Slider(value=zoom.coerceIn(minZoom,maxZoom.coerceAtLeast(minZoom+.01f)),onValueChange={if(canChange){ zoomJob?.cancel(); sensorPhoto=false;controller.setZoomRatio(it) }},
                            valueRange=minZoom..maxZoom.coerceAtLeast(minZoom+.01f),enabled=canChange && maxZoom>minZoom,modifier=Modifier.weight(1f).height(40.dp))
                    }
                    if(exposureMax>exposureMin) Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(String.format(Locale.US,"EV %+.1f",exposure*exposureStep),modifier=Modifier.width(59.dp),color=Color.White,fontSize=13.sp)
                        Slider(value=exposure.toFloat().coerceIn(exposureMin.toFloat(),exposureMax.toFloat()),onValueChange={
                            sensorPhoto=false;applyExposureIndex(it.roundToInt())
                        },valueRange=exposureMin.toFloat()..exposureMax.toFloat(),enabled=canChange && !nightVideo,modifier=Modifier.weight(1f).height(40.dp))
                    }
                }
                        if(ready && maxZoom > minZoom && !controlsOpen) Row(
                            Modifier.padding(bottom=4.dp)
                                .background(Color.Black.copy(alpha=.68f),RoundedCornerShape(28.dp)).padding(horizontal=4.dp,vertical=2.dp),
                            verticalAlignment=Alignment.CenterVertically) {
                            listOf(.5f,1f,2f,3f,5f).filter { it>=minZoom && it<=maxZoom }.forEach { factor ->
                                val active=kotlin.math.abs(zoom-factor)<.08f
                                val selection by animateColorAsState(if(active) Color.White.copy(alpha=.17f) else Color.Transparent,label="zoom selection")
                                Box(Modifier.size(40.dp).clip(CircleShape)
                                    .background(selection)
                                    .clickable(enabled=ready && !captureBusy) { if(kotlin.math.abs(factor-1f)>.05f) sensorPhoto=false; smoothZoom(factor) },
                                    contentAlignment=Alignment.Center) {
                                    Text(String.format(Locale.US,if(factor%1f==0f) "%.0f×" else "%.1f×",factor),
                                        color=if(active) Lime else Color.White, fontSize=12.sp, fontWeight=if(active) FontWeight.SemiBold else FontWeight.Normal)
                                }
                            }
                        }
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
                CameraMode("Photo",!video,canChange,Modifier.weight(1f)) { controlsOpen=false; setVideoMode(false) }
                CameraMode("Video",video,canChange,Modifier.weight(1f)) { controlsOpen=false; setVideoMode(true) }
                CameraMode("Night",false,canChange && pendingPhotoSaves==0,Modifier.weight(1f)) { controlsOpen=false; openCreative(true) }
                CameraMode("Pro",false,canChange && pendingPhotoSaves==0,Modifier.weight(1f)) {
                    controlsOpen=false
                    if(nightVideo) toggleNightVideoMode(false)
                    if(torch) controller.enableTorch(false)
                    controller.unbind();ready=false;nightPro=false;pro=true
                }
                CameraMode("Modes",false,canChange && pendingPhotoSaves==0,Modifier.weight(1f)) { controlsOpen=false; openCreative(false) }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal=24.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically) {
                val last=shots.firstOrNull()
                Box(Modifier.weight(1f),contentAlignment=Alignment.Center) {
                    Box(Modifier.size(49.dp).clip(RoundedCornerShape(9.dp)).background(Surface)
                        .border(1.dp,Color(0xFF555555),RoundedCornerShape(9.dp)).semantics { contentDescription="Open gallery" }
                        .clickable(enabled=!busy) { controlsOpen=false;gallery=true }, contentAlignment=Alignment.Center) {
                        if(last != null && !last.isRaw) GalleryImage(last.uri,160,Modifier.fillMaxSize(),true)
                        else CameraGlyph("gallery",Color.White,Modifier.size(22.dp))
                    }
                }
                val shutterEnabled=ready && (recordingActive || (!captureBusy && count==0 && !nightRequestPending && (video || pendingPhotoSaves<2)))
                val shutterScale by animateFloatAsState(if(blink) .86f else 1f,tween(150),label="shutter press")
                Box(Modifier.size(76.dp).border(2.dp,if(shutterEnabled) Color.White else Color.Gray,CircleShape)
                    .clip(CircleShape).semantics { contentDescription=if(recordingActive) "Stop recording" else if(video) "Record video" else "Take photo" }
                    .clickable(enabled=shutterEnabled){ controlsOpen=false; if(video) toggleRecording() else if(timer>0)count=timer else takePhoto() },
                    contentAlignment=Alignment.Center) {
                    Box(Modifier.scale(shutterScale).size(if(recordingActive) 30.dp else if(video) 58.dp else 64.dp)
                        .background(if(video) Color(0xFFE73E43) else Color.White,if(recordingActive) RoundedCornerShape(6.dp) else CircleShape))
                    if(captureBusy) CircularProgressIndicator(modifier=Modifier.size(26.dp),color=Color.Black)
                }
                Box(Modifier.weight(1f),contentAlignment=Alignment.Center) {
                    CameraAction("flip","Switch camera",enabled=canChange) { switchCamera() }
                }
            }
            Spacer(Modifier.height(12.dp))

                }
            }

        }
    }
}

@Composable
private fun CameraAction(kind: String, description: String, selected: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.size(44.dp).clip(CircleShape).semantics { contentDescription=description }
        .clickable(enabled=enabled,onClick=onClick),contentAlignment=Alignment.Center) {
        CameraGlyph(kind, if(!enabled) Color(0xFF686868) else if(selected) Lime else Color.White)
    }
}

@Composable
private fun CameraMode(label: String, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.height(43.dp).clickable(enabled=enabled,onClick=onClick),horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.Center) {
        val modeColor by animateColorAsState(if(selected) Lime else if(enabled) Color(0xFFCCCCCC) else Color(0xFF777777),label="mode color")
        Text(label.uppercase(Locale.US),color=modeColor,
            fontSize=11.sp,fontWeight=if(selected) FontWeight.SemiBold else FontWeight.Normal,maxLines=1)
        Spacer(Modifier.height(5.dp))
        Box(Modifier.width(15.dp).height(2.dp).background(if(selected) Lime else Color.Transparent,RoundedCornerShape(1.dp)))
    }
}

@Composable
private fun CameraChoice(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.heightIn(min=44.dp).clip(RoundedCornerShape(5.dp)).clickable(enabled=enabled,onClick=onClick)
        .padding(horizontal=8.dp),contentAlignment=Alignment.Center) {
        Text(label, fontSize=12.sp, color=if(!enabled) Color.Gray else if(selected) Lime else Color.White,
            fontWeight=if(selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
private fun CameraGlyph(kind: String, color: Color, modifier: Modifier = Modifier.size(23.dp)) {
    Canvas(modifier) {
        val w=size.width/24f
        fun p(x:Float,y:Float)=Offset(x*w,y*w)
        fun line(x:Float,y:Float,a:Float,b:Float)=drawLine(color,p(x,y),p(a,b),1.65f*w,StrokeCap.Round)
        fun shape(vararg points: Pair<Float,Float>, closed:Boolean=false) {
            val path=Path()
            points.forEachIndexed{i,point->if(i==0) path.moveTo(point.first*w,point.second*w) else path.lineTo(point.first*w,point.second*w)}
            if(closed) path.close()
            drawPath(path,color,style=Stroke(1.65f*w,cap=StrokeCap.Round,join=StrokeJoin.Round))
        }
        when(kind) {
            "more" -> listOf(5f,12f,19f).forEach { drawCircle(color,1.8f*w,p(12f,it)) }
            "chevron" -> shape(7f to 10f,12f to 15f,17f to 10f)
            "close" -> {line(6f,6f,18f,18f);line(6f,18f,18f,6f)}
            "flash","flashoff","flashauto" -> {
                shape(13f to 2f,5f to 13f,11f to 13f,10f to 22f,19f to 10f,13f to 10f,closed=true)
                if(kind=="flashoff") line(3f,3f,21f,21f)
                if(kind=="flashauto") { shape(18f to 7f,20f to 2f,22f to 7f);line(18.8f,5f,21.2f,5f) }
            }
            "torch" -> {shape(7f to 5f,17f to 5f,17f to 9f,14f to 13f,14f to 21f,10f to 21f,10f to 13f,7f to 9f,closed=true);line(7f,9f,17f,9f)}
            "grid" -> {shape(3f to 3f,21f to 3f,21f to 21f,3f to 21f,closed=true);line(9f,3f,9f,21f);line(15f,3f,15f,21f);line(3f,9f,21f,9f);line(3f,15f,21f,15f)}
            "tools" -> {line(3f,6f,21f,6f);line(3f,12f,21f,12f);line(3f,18f,21f,18f);listOf(8f to 6f,16f to 12f,10f to 18f).forEach { drawCircle(Color(0xFF080808),2.5f*w,p(it.first,it.second));drawCircle(color,2.5f*w,p(it.first,it.second),style=Stroke(1.5f*w)) }}
            "gallery" -> {shape(3f to 4f,21f to 4f,21f to 20f,3f to 20f,closed=true);drawCircle(color,1.7f*w,p(8f,9f));shape(3f to 17f,9f to 12f,13f to 16f,17f to 11f,21f to 15f)}
            "flip" -> {
                drawArc(color,205f,155f,false,topLeft=p(3f,3f),size=Size(18f*w,18f*w),style=Stroke(1.7f*w,cap=StrokeCap.Round))
                drawArc(color,25f,155f,false,topLeft=p(3f,3f),size=Size(18f*w,18f*w),style=Stroke(1.7f*w,cap=StrokeCap.Round))
                shape(17f to 8f,21f to 12f,22f to 6f)
                shape(7f to 16f,3f to 12f,2f to 18f)
            }
        }
    }
}


