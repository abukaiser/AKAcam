package com.abukaiser.akacam

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas as BitmapCanvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RenderEffect
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Green = Color(0xFFD8FF45)
private val Dark = Color(0xFF0C0F11)
private val Panel = Color(0xFF171B1D)

private enum class CreativeMode(val label: String, val extension: Int?) {
    FILTERS("Filters", null),
    PORTRAIT("Portrait", ExtensionMode.BOKEH),
    NIGHT("Night", ExtensionMode.NIGHT),
    BEAUTY("Beauty", ExtensionMode.FACE_RETOUCH),
    HDR("HDR", ExtensionMode.HDR)
}

private fun photoValues(name: String, pending: Boolean = false) = ContentValues().apply {
    put(MediaStore.Images.Media.DISPLAY_NAME, name + ".jpg")
    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AKAcam")
    if (pending) put(MediaStore.Images.Media.IS_PENDING, 1)
}

private fun saveFilteredPhoto(activity: ComponentActivity, file: File, name: String, filter: PhotoFilter, intensity: Float): Uri {
    val resolver = activity.contentResolver
    val original = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val (w,h) = boundedPhotoSize(info.size.width, info.size.height)
        decoder.setTargetSize(w,h)
    }
    var result: Bitmap? = null
    var uri: Uri? = null
    try {
        val output = Bitmap.createBitmap(original.width, original.height, Bitmap.Config.ARGB_8888)
        result = output
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(filter.atIntensity(intensity))
        }
        BitmapCanvas(output).drawBitmap(original, 0f, 0f, paint)
        val destination = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photoValues(name, true))
            ?: error("Could not create photo")
        uri = destination
        resolver.openOutputStream(destination)?.use {
            check(output.compress(Bitmap.CompressFormat.JPEG, 96, it)) { "JPEG encoding failed" }
        } ?: error("Could not open photo output")
        check(resolver.update(destination, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) == 1)
        return destination
    } catch (e: Exception) {
        uri?.let { runCatching { resolver.delete(it,null,null) } }
        throw e
    } finally {
        original.recycle()
        result?.recycle()
    }
}

@Composable
internal fun CreativeCameraScreen(activity: ComponentActivity, initialFront: Boolean, onBack: () -> Unit,
                                  onSaved: (Uri) -> Unit) {
    val executor = remember { ContextCompat.getMainExecutor(activity) }
    val scope = rememberCoroutineScope()
    val view = remember { PreviewView(activity).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
    } }
    var front by remember { mutableStateOf(initialFront) }
    var mode by remember { mutableStateOf(CreativeMode.FILTERS) }
    var supported by remember { mutableStateOf(setOf(CreativeMode.FILTERS)) }
    var filter by remember { mutableStateOf(PhotoFilter.ORIGINAL) }
    var intensity by remember { mutableFloatStateOf(1f) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var capture by remember { mutableStateOf<ImageCapture?>(null) }
    var busy by remember { mutableStateOf(false) }
    var binding by remember { mutableStateOf(true) }
    var grid by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var minZoom by remember { mutableFloatStateOf(1f) }
    var maxZoom by remember { mutableFloatStateOf(1f) }
    var retry by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("Checking camera modes…") }
    val controlsEnabled = !busy && !binding && camera != null
    val chosenFilter = if (mode == CreativeMode.FILTERS) filter else PhotoFilter.ORIGINAL

    BackHandler { if (!busy) onBack() }

    DisposableEffect(front, mode, retry) {
        var active = true
        var provider: ProcessCameraProvider? = null
        var ownPreview: Preview? = null
        var ownCapture: ImageCapture? = null
        binding = true
        camera = null
        capture = null
        status = "Opening " + mode.label + "…"
        val future = ProcessCameraProvider.getInstance(activity)
        future.addListener({
            if (!active) return@addListener
            try {
                val p = future.get()
                provider = p
                val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                check(p.hasCamera(selector)) { "Selected lens unavailable" }
                // Failure to initialize OEM extensions must not disable ordinary photo filters.
                val extFuture = runCatching { ExtensionsManager.getInstanceAsync(activity, p) }.getOrNull()
                fun bind(manager: ExtensionsManager?) {
                    if (!active) return
                    try {
                        supported = CreativeMode.entries.filter { option ->
                            val extension = option.extension
                            extension == null || runCatching {
                                manager?.isExtensionAvailable(selector, extension) == true
                            }.getOrDefault(false)
                        }.toSet()
                        val extension = mode.extension
                        if (mode !in supported) {
                            mode = CreativeMode.FILTERS
                            status = "Mode unavailable on this lens. Switching to Filters."
                            return
                        }
                        val chosen = if (extension == null) selector else
                            requireNotNull(manager).getExtensionEnabledCameraSelector(selector, extension)
                        val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
                        val image = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                            .setTargetRotation(view.display?.rotation ?: Surface.ROTATION_0).build()
                        ownPreview = preview
                        ownCapture = image
                        val bound = p.bindToLifecycle(activity, chosen, preview, image)
                        camera = bound
                        capture = image
                        val z = bound.cameraInfo.zoomState.value
                        minZoom = z?.minZoomRatio ?: 1f
                        maxZoom = z?.maxZoomRatio ?: 1f
                        zoom = z?.zoomRatio ?: 1f
                        status = if (mode == CreativeMode.FILTERS) "Select a filter or shoot original" else mode.label + " camera ready"
                    } catch (e: Exception) {
                        status = "Could not open mode: " + (e.localizedMessage ?: "unknown error")
                        if (mode != CreativeMode.FILTERS) mode = CreativeMode.FILTERS
                    } finally { if (active) binding = false }
                }
                if (extFuture == null) bind(null) else extFuture.addListener({
                    if (active) bind(runCatching { extFuture.get() }.getOrNull())
                }, executor)
            } catch (e: Exception) {
                status = e.localizedMessage ?: "Camera unavailable"
                binding = false
            }
        }, executor)
        onDispose {
            active = false
            ownPreview?.let { provider?.unbind(it) }
            ownCapture?.let { provider?.unbind(it) }
        }
    }

    fun shoot() {
        val image = capture ?: return
        if (!controlsEnabled) return
        busy = true
        status = if (mode == CreativeMode.NIGHT) "Hold still while Night captures…" else "Capturing…"
        val name = "AKA_" + mode.name + "_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val selectedFilter = chosenFilter
        val selectedIntensity = intensity
        image.targetRotation = view.display?.rotation ?: Surface.ROTATION_0
        val process = selectedFilter != PhotoFilter.ORIGINAL && selectedIntensity > 0f
        var temp: File? = null
        runCatching {
            val options = if (process) {
                val cached = File.createTempFile("aka_filter_", ".jpg", activity.cacheDir)
                temp = cached
                ImageCapture.OutputFileOptions.Builder(cached).build()
            } else ImageCapture.OutputFileOptions.Builder(activity.contentResolver,
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photoValues(name)).build()
            image.takePicture(options, executor, object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    val cached = temp
                    if (cached != null) {
                        scope.launch {
                            try {
                                val uri = withContext(Dispatchers.IO) { saveFilteredPhoto(activity,cached,name,selectedFilter,selectedIntensity) }
                                onSaved(uri)
                                status = selectedFilter.label + " photo saved"
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { status = "Filter export failed: " + (e.localizedMessage ?: "unknown error") }
                            finally { cached.delete(); busy = false }
                        }
                    } else {
                        busy = false
                        result.savedUri?.let(onSaved)
                        status = if (result.savedUri != null) "Photo saved" else "No saved photo returned"
                    }
                }
                override fun onError(exception: ImageCaptureException) {
                    temp?.delete()
                    busy = false
                    status = exception.localizedMessage ?: "Capture failed"
                }
            })
        }.onFailure { temp?.delete(); busy = false; status = it.localizedMessage ?: "Capture failed" }
    }

    Column(Modifier.fillMaxSize().background(Dark).systemBarsPadding().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(enabled = !busy, onClick = onBack) { Text("‹ Camera") }
            Text("CREATIVE", color = Green, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
            TextButton(enabled = !busy && !binding, onClick = { retry++ }) { Text("Reopen") }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            CreativeMode.entries.forEach { option ->
                val available = option in supported
                FilterChip(selected = mode == option, enabled = !busy && !binding && available,
                    onClick = { mode = option }, label = { Text(option.label + if (available) "" else " · N/A") })
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(enabled = !busy && !binding, onClick = { mode = CreativeMode.FILTERS; front = !front }) {
                Text(if (front) "Front" else "Rear")
            }
            TextButton(onClick = { grid = !grid }) { Text(if (grid) "Grid on" else "Grid") }
            Text(if (mode.extension != null) "Device extension" else "Color filters", color = Color.Gray,
                modifier = Modifier.align(Alignment.CenterVertically))
        }
        Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.Black)
            .pointerInput(camera,busy) {
                detectTapGestures { position ->
                    if (!busy) camera?.cameraControl?.startFocusAndMetering(
                        FocusMeteringAction.Builder(view.meteringPointFactory.createPoint(position.x,position.y)).build()
                    )
                }
            }) {
            AndroidView(factory = { view }, update = { preview ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    preview.setRenderEffect(if (chosenFilter == PhotoFilter.ORIGINAL || intensity == 0f) null else
                        RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(chosenFilter.atIntensity(intensity))))
                }
            }, modifier = Modifier.fillMaxSize())
            if (grid) Canvas(Modifier.fillMaxSize()) {
                for (i in 1..2) {
                    val x = size.width * i / 3; val y = size.height * i / 3
                    drawLine(Color.White.copy(alpha=.4f), Offset(x,0f), Offset(x,size.height), 1f)
                    drawLine(Color.White.copy(alpha=.4f), Offset(0f,y), Offset(size.width,y), 1f)
                }
            }
            if (binding) CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Panel).padding(10.dp)) {
            if (mode == CreativeMode.FILTERS) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    PhotoFilter.entries.forEach { item ->
                        FilterChip(selected = filter == item, enabled = !busy, onClick = { filter = item },
                            label = { Text(item.label) })
                    }
                }
                if (filter != PhotoFilter.ORIGINAL) {
                    Text("Intensity " + (intensity*100).toInt() + "%", color = Green)
                    Slider(value = intensity, onValueChange = { intensity = it }, enabled = !busy)
                    Text(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) "Preview and saved JPEG" else "Applied to saved JPEG",
                        style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                }
                if (CreativeMode.NIGHT !in supported || CreativeMode.BEAUTY !in supported)
                    Text("Low-light lift and Soft tone are color filters, not Night or Beauty processing.",
                        color = Color.Gray, style = MaterialTheme.typography.bodySmall)
            } else Text(when(mode) {
                CreativeMode.PORTRAIT -> "Device-controlled background blur"
                CreativeMode.NIGHT -> "Keep the phone steady for low-light capture"
                CreativeMode.BEAUTY -> "Device-controlled face retouching"
                CreativeMode.HDR -> "Device-controlled high dynamic range"
                else -> ""
            }, color = Color.LightGray)
            if (maxZoom > minZoom) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(String.format(Locale.US,"%.1fx",zoom), color = Green, modifier = Modifier.width(52.dp))
                Slider(value = zoom.coerceIn(minZoom,maxZoom), onValueChange = {
                    zoom = it; camera?.cameraControl?.setZoomRatio(it)
                }, valueRange = minZoom..maxZoom, enabled = controlsEnabled, modifier = Modifier.weight(1f))
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
            Text("JPEG",color=Green,modifier=Modifier.width(60.dp))
            Box(Modifier.size(76.dp).border(3.dp,if(controlsEnabled) Green else Color.Gray,CircleShape)
                .padding(7.dp).clip(CircleShape).background(if (controlsEnabled) Color.White else Color.DarkGray)
                .clickable(enabled=controlsEnabled,onClick={ shoot() }), contentAlignment = Alignment.Center) {
                if (busy) CircularProgressIndicator(modifier=Modifier.size(28.dp))
            }
            TextButton(enabled = !busy, onClick = { mode=CreativeMode.FILTERS; filter=PhotoFilter.ORIGINAL; intensity=1f }) { Text("Reset") }
        }
        Text(status,color=Color.LightGray,style=MaterialTheme.typography.bodySmall)
    }
}
