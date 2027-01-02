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
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Green = Color(0xFFE4C28A)
private val Dark = Color(0xFF080808)
private val Panel = Color(0xFF181818)

private enum class CreativeMode(val label: String, val extension: Int?) {
    NIGHT_FAST("Night Fast", null),
    SUPER_RES("Super Res", null),
    FILTERS("Filters", null),
    PORTRAIT("Portrait", ExtensionMode.BOKEH),
    NIGHT("Night Auto", ExtensionMode.NIGHT),
    NIGHT_ASSIST("Night Stack", null),
    NIGHT_ULTRA("Night Ultra", null),
    NIGHT_TRIPOD("Tripod", null),
    BEAUTY("Beauty", ExtensionMode.FACE_RETOUCH),
    HDR("HDR", ExtensionMode.HDR);
    val stack: Boolean get() = this==NIGHT_ASSIST || this==NIGHT_ULTRA || this==NIGHT_TRIPOD
    val night: Boolean get() = stack || this==NIGHT || this==NIGHT_FAST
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
internal fun CreativeCameraScreen(activity: ComponentActivity, initialFront: Boolean, initialNight: Boolean = false, initialSuper: Boolean = false,
                                  onBack: () -> Unit, onSaved: (Uri) -> Unit, onNightPro: (Boolean) -> Unit) {
    val executor = remember { ContextCompat.getMainExecutor(activity) }
    val scope = rememberCoroutineScope()
    val view = remember { PreviewView(activity).apply {
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FILL_CENTER
    } }
    var front by remember { mutableStateOf(initialFront) }
    var mode by remember { mutableStateOf(if(initialSuper) CreativeMode.SUPER_RES else if (initialNight) CreativeMode.NIGHT_FAST else CreativeMode.FILTERS) }
    var supported by remember { mutableStateOf(setOf(CreativeMode.NIGHT_FAST,CreativeMode.SUPER_RES,CreativeMode.FILTERS,CreativeMode.NIGHT_ASSIST,CreativeMode.NIGHT_ULTRA,CreativeMode.NIGHT_TRIPOD)) }
    var srMp by remember { mutableIntStateOf(25) }
    var boost by remember { mutableStateOf(false) }
    var preferHighResolution by remember { mutableStateOf(true) }
    var filter by remember { mutableStateOf(PhotoFilter.ORIGINAL) }
    var intensity by remember { mutableFloatStateOf(1f) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var capture by remember { mutableStateOf<ImageCapture?>(null) }
    var busy by remember { mutableStateOf(false) }
    var nightSaving by remember { mutableIntStateOf(0) }
    val nightSaveMutex = remember { Mutex() }
    var binding by remember { mutableStateOf(true) }
    var grid by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var minZoom by remember { mutableFloatStateOf(1f) }
    var maxZoom by remember { mutableFloatStateOf(1f) }
    var retry by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("Checking camera modes…") }
    val controlsEnabled = !busy && !binding && camera != null && nightSaving<2
    val modeControlsEnabled = !busy && !binding && nightSaving==0
    val chosenFilter = if (mode == CreativeMode.FILTERS) filter else PhotoFilter.ORIGINAL

    BackHandler { if (!busy && nightSaving==0) onBack() }

    DisposableEffect(front, mode, retry, preferHighResolution) {
        var active = true
        var provider: ProcessCameraProvider? = null
        var ownPreview: Preview? = null
        var ownCapture: ImageCapture? = null
        binding = true
        boost = false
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
                            mode = if (mode == CreativeMode.NIGHT) CreativeMode.NIGHT_FAST else CreativeMode.FILTERS
                            status = "Native mode unavailable; using compatible camera."
                            return
                        }
                        val chosen = if (extension == null) selector else
                            requireNotNull(manager).getExtensionEnabledCameraSelector(selector, extension)
                        val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
                        val builder = ImageCapture.Builder().setCaptureMode(if(mode==CreativeMode.NIGHT_FAST) ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY else ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                            .setJpegQuality(100).setTargetRotation(view.display?.rotation ?: Surface.ROTATION_0)
                        if (extension == null && preferHighResolution) builder.setResolutionSelector(photoResolution(!mode.stack && mode!=CreativeMode.SUPER_RES && mode!=CreativeMode.NIGHT_FAST))
                        val image = builder.build()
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
                        if (mode.stack) {
                            val info = bound.cameraInfo
                            if (Build.VERSION.SDK_INT >= 35 && info.isLowLightBoostSupported()) {
                                val request = bound.cameraControl.enableLowLightBoostAsync(true)
                                request.addListener({
                                    if (active) {
                                        boost = runCatching { request.get() }.isSuccess
                                        if (boost) status = "Hardware low-light preview · stack capture ready"
                                    }
                                }, executor)
                            }
                            // Neutral AE for capture; low-light preview enhancement does not force positive EV.
                            status = mode.label + " ready · hold steady"
                        }
                    } catch (e: Exception) {
                        status = "Could not open mode: " + (e.localizedMessage ?: "unknown error")
                        if (mode == CreativeMode.NIGHT) mode = CreativeMode.NIGHT_FAST
                        else if (mode.extension == null && preferHighResolution) preferHighResolution = false
                        else if (mode != CreativeMode.FILTERS && !mode.stack && mode!=CreativeMode.SUPER_RES) mode = CreativeMode.FILTERS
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
        val selectedMode=mode
        status = if (selectedMode.night) "Hold still while Night captures…" else "Capturing…"
        val name = "AKA_" + selectedMode.name + "_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val selectedFilter = chosenFilter
        val selectedIntensity = intensity
        image.targetRotation = view.display?.rotation ?: Surface.ROTATION_0
        if(selectedMode==CreativeMode.SUPER_RES) {
            val bound=camera ?: run {busy=false;return}
            val mp=srMp
            scope.launch {
                var frames:List<NightFrame> = emptyList()
                try {
                    frames=shootNightBurst(activity,image,bound,4,false,{status=it},false,"Super Res")
                    status="Aligning burst · preparing $mp MP output…"
                    val result=try {
                        withContext(Dispatchers.IO){processSuperResolution(activity,frames,name,mp){ percent ->
                            activity.runOnUiThread {status="Computing $mp MP · $percent%"}
                        }}
                    } catch(e:CancellationException){throw e}
                    catch(_:OutOfMemoryError){null}
                    catch(_:Exception){null}
                    if(result!=null){
                        onSaved(result.uri)
                        status="Computed $mp MP · ${result.width} × ${result.height} · ${result.used}/${frames.size} frames"
                    }else{
                        val original=withContext(Dispatchers.IO){preserveNightOriginal(activity,frames.first().file,name)}
                        onSaved(original)
                        status="Original saved · Super Res unavailable (motion, memory or storage)"
                    }
                }catch(e:TimeoutCancellationException){status="Capture timed out · try again"}
                catch(e:CancellationException){throw e}
                catch(e:Exception){status="Super Res failed: "+(e.localizedMessage ?: "unknown error")}
                finally{frames.forEach{it.file.delete()};busy=false}
            }
            return
        }
        if(selectedMode==CreativeMode.NIGHT_FAST) {
            scope.launch {
                var frame:NightFrame?=null
                var queued=false
                try {
                    image.flashMode=ImageCapture.FLASH_MODE_OFF
                    status="Night Fast · capturing one photo…"
                    val captured=nightFrame(activity,image,false,8000L)
                    frame=captured
                    nightSaving++
                    queued=true
                    busy=false
                    status="Captured · saving in background"
                    val result=nightSaveMutex.withLock {
                        withContext(Dispatchers.IO) { processFastNight(activity,captured.file,name) }
                    }
                    onSaved(result.first)
                    if(!busy) status=if(result.second) "Night Fast saved" else "Original saved · processing limit"
                } catch(e:TimeoutCancellationException) {
                    status="Night capture timed out · reopening camera"
                    retry++
                } catch(e:CancellationException){throw e}
                catch(e:OutOfMemoryError) { if(!busy || !queued)status="Memory limit · try again" }
                catch(e:Exception) { if(!busy || !queued)status="Night Fast failed: "+(e.localizedMessage ?: "unknown error") }
                finally {
                    frame?.file?.delete()
                    if(queued) nightSaving-- else busy=false
                }
            }
            return
        }
        if(selectedMode.stack) {
            val bound=camera
            if(bound==null) {busy=false;return}
            scope.launch {
                var frames: List<NightFrame> = emptyList()
                try {
                    // Low-light boost is a preview aid; disable before bracketed/manual still capture.
                    if(boost && Build.VERSION.SDK_INT>=35) {
                        val future=bound.cameraControl.enableLowLightBoostAsync(false)
                        try { withContext(Dispatchers.IO){future.get(3,java.util.concurrent.TimeUnit.SECONDS)} }
                        catch(e:CancellationException){throw e}catch(_:Exception){}
                        boost=false
                    }
                    val count=when(selectedMode){CreativeMode.NIGHT_TRIPOD->6;CreativeMode.NIGHT_ULTRA->5;else->3}
                    frames=shootNightBurst(activity,image,bound,count,selectedMode==CreativeMode.NIGHT_TRIPOD,{status=it},adaptiveBracket=selectedMode==CreativeMode.NIGHT_ASSIST)
                    status="Aligning and reducing noise…"
                    // Publish only one JPEG. Keep the unprocessed frame in temporary
                    // storage until fusion succeeds; publish it only as a fallback.
                    val result=try {
                        withContext(Dispatchers.IO){processNightBurst(activity,frames,name)}
                    } catch(e:CancellationException){throw e}
                    catch(_:OutOfMemoryError){null}
                    catch(_:Exception){null}
                    if(result!=null) {
                        onSaved(result.uri)
                        status="Night saved · "+result.used+"/"+result.total+" frames · "+result.width+" × "+result.height
                    } else {
                        val fallback=withContext(Dispatchers.IO){preserveNightOriginal(activity,frames.first().file,name)}
                        onSaved(fallback)
                        status="Original saved · night processing unavailable"
                    }
                } catch(e:TimeoutCancellationException) { status="Night capture timed out · try again" }
                catch(e:CancellationException) {throw e}
                catch(e:OutOfMemoryError) {status="Memory limit reached · try Night Stack"}
                catch(e:Exception) {status="Night capture failed: "+(e.localizedMessage ?: "unknown error")}
                finally {frames.forEach {it.file.delete()};busy=false}
            }
            return
        }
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
                            catch (e: Exception) { status = "Enhancement failed: " + (e.localizedMessage ?: "unknown error") }
                            catch (e: OutOfMemoryError) { status = "Not enough memory for enhanced copy; original retained if saved." }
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
            TextButton(enabled = !busy && nightSaving==0, onClick = onBack) { Text("‹ Camera") }
            Text(if(mode==CreativeMode.SUPER_RES) "SUPER RES" else if(mode.night) "NIGHT" else "CREATIVE", color = Green, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
            TextButton(enabled = modeControlsEnabled, onClick = { retry++ }) { Text("Reopen") }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            (if(mode.night) CreativeMode.entries.sortedBy { if(it.night) 0 else 1 } else CreativeMode.entries).forEach { option ->
                val available = option in supported
                FilterChip(selected = mode == option, enabled = modeControlsEnabled && available,
                    onClick = { mode = option }, label = { Text(option.label + if (available) "" else " · N/A") })
            }
            FilterChip(selected=false,enabled=modeControlsEnabled,onClick={onNightPro(front)},label={Text("Night Pro")})
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(enabled = modeControlsEnabled, onClick = { if (!mode.night && mode!=CreativeMode.SUPER_RES) mode = CreativeMode.FILTERS
                preferHighResolution = true; front = !front }) {
                Text(if (front) "Front" else "Rear")
            }
            TextButton(onClick = { grid = !grid }) { Text(if (grid) "Grid on" else "Grid") }
            Text(if (mode.extension != null) "Device extension" else if (mode.stack || mode==CreativeMode.SUPER_RES) "Multi-frame" else if(mode==CreativeMode.NIGHT_FAST) "Fast capture" else "Color filters", color = Color.Gray,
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
                    val previewFilter = if ((mode.stack || mode==CreativeMode.NIGHT_FAST) && !boost) PhotoFilter.LIFT else chosenFilter
                    val previewIntensity = if (mode.stack || mode==CreativeMode.NIGHT_FAST) .25f else intensity
                    preview.setRenderEffect(if (previewFilter == PhotoFilter.ORIGINAL || previewIntensity == 0f) null else
                        RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(previewFilter.atIntensity(previewIntensity))))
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
            } else if(mode==CreativeMode.SUPER_RES) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    listOf(25,50,100).forEach { mp ->
                        FilterChip(selected=srMp==mp,enabled=!busy,onClick={srMp=mp},label={Text("$mp MP")})
                    }
                }
                Text("Computational resolution · 4-frame burst · 1× · hold steady. 100 MP takes longer; native detail is not guaranteed.",color=Color.LightGray,style=MaterialTheme.typography.bodySmall)
            } else Text(when(mode) {
                CreativeMode.PORTRAIT -> "Device-controlled background blur"
                CreativeMode.NIGHT_FAST -> "One photo · fast low-light enhancement · background saving"
                CreativeMode.NIGHT -> "Native Night processing · hold the phone steady"
                CreativeMode.NIGHT_ASSIST -> "3-frame handheld stack · one final photo"
                CreativeMode.NIGHT_ULTRA -> "5-frame low-light stack + highlight bracket · hold steady"
                CreativeMode.NIGHT_TRIPOD -> "6-frame stack · longer exposure if manual sensor is supported · use a tripod"
                CreativeMode.BEAUTY -> "Device-controlled face retouching"
                CreativeMode.HDR -> "Device-controlled high dynamic range"
                else -> ""
            }, color = Color.LightGray)
            if (mode!=CreativeMode.SUPER_RES && maxZoom > minZoom) Row(verticalAlignment = Alignment.CenterVertically) {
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
            TextButton(enabled = modeControlsEnabled, onClick = { mode=CreativeMode.FILTERS; filter=PhotoFilter.ORIGINAL; intensity=1f }) { Text("Reset") }
        }
        Text(if(!busy && nightSaving>0) "Saving $nightSaving photo(s) · "+(if(nightSaving<2) "camera ready" else "please wait") else status,color=Color.LightGray,style=MaterialTheme.typography.bodySmall)
    }
}

