package com.abukaiser.akacam

import android.content.ContentValues
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.AbsoluteSizeSpan
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.MediaItem
import androidx.media3.common.Effect
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.TextOverlay
import androidx.media3.effect.Presentation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

private val Accent=Color(0xFFE4C28A)
private val Dark=Color(0xFF080808)
private val Underlay=Color(0xFF181818)

private fun seconds(ms:Long):String=String.format(Locale.US,"%.2f s",ms/1000.0)

private data class VideoInfo(val duration:Long,val width:Int,val height:Int)
private fun videoInfo(activity:ComponentActivity,uri:Uri):VideoInfo {
    val retriever=MediaMetadataRetriever()
    return try {
        retriever.setDataSource(activity,uri)
        val duration=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf{it>0}
            ?: error("Video duration not available")
        val w=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        val h=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val rotation=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        if(rotation%180==0) VideoInfo(duration,w,h) else VideoInfo(duration,h,w)
    } finally { retriever.release() }
}

private fun publishVideo(activity:ComponentActivity,file:File):Uri {
    check(file.length()>0) { "Video export is empty" }
    val resolver=activity.contentResolver
    val target=resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME,"AKA_EDIT_"+SimpleDateFormat("yyyyMMdd_HHmmss_SSS",Locale.US).format(Date())+".mp4")
        put(MediaStore.Video.Media.MIME_TYPE,"video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH,"Movies/AKAcam")
        put(MediaStore.Video.Media.IS_PENDING,1)
    }) ?: error("Could not create video")
    try {
        resolver.openOutputStream(target)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            ?: error("Could not open video output")
        check(resolver.update(target,ContentValues().apply{put(MediaStore.Video.Media.IS_PENDING,0)},null,null)==1)
        return target
    } catch(e:Exception) {
        runCatching{resolver.delete(target,null,null)}
        throw e
    }
}

private fun clipItem(uri:Uri,window:TrimWindow)=MediaItem.Builder().setUri(uri)
    .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(window.startMs)
        .setEndPositionMs(window.endMs).build()).build()

@OptIn(UnstableApi::class)
@Composable
internal fun VideoEditorScreen(activity:ComponentActivity,uri:Uri,onBack:()->Unit,onSaved:(Uri)->Unit) {
    val scope=rememberCoroutineScope()
    val player=remember{ExoPlayer.Builder(activity).build()}
    var duration by remember { mutableLongStateOf(0L) }
    var start by remember { mutableLongStateOf(0L) }
    var end by remember { mutableLongStateOf(0L) }
    var mute by remember { mutableStateOf(false) }
    var sourceWidth by remember { mutableIntStateOf(0) }
    var sourceHeight by remember { mutableIntStateOf(0) }
    var speed by remember { mutableFloatStateOf(1f) }
    var brightness by remember { mutableFloatStateOf(0f) }
    var contrast by remember { mutableFloatStateOf(0f) }
    var saturation by remember { mutableFloatStateOf(0f) }
    var mirror by remember { mutableStateOf(false) }
    var maxEdge by remember { mutableIntStateOf(0) }
    var title by remember { mutableStateOf("") }
    var titleSize by remember { mutableIntStateOf(70) }
    var tab by remember { mutableStateOf("TRIM") }
    var adjust by remember { mutableStateOf("Brightness") }
    var rotation by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("Loading video…") }
    var transformer by remember { mutableStateOf<Transformer?>(null) }
    var output by remember { mutableStateOf<File?>(null) }
    var busy by remember { mutableStateOf(false) }
    var copying by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }

    BackHandler { if(!busy) onBack() }
    val activeWindow=if(duration>0)validTrim(duration,start,end) else null
    DisposableEffect(player) {
        val observer = LifecycleEventObserver { _, event ->
            if(event == Lifecycle.Event.ON_STOP) player.pause()
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer); player.release() }
    }
    // Cancel pending work on exit; never modify the source URI.
    val currentTransformer by rememberUpdatedState(transformer)
    val currentOutput by rememberUpdatedState(output)
    DisposableEffect(Unit) {
        onDispose { currentTransformer?.cancel(); currentOutput?.delete() }
    }
    LaunchedEffect(uri) {
        try {
            val info=withContext(Dispatchers.IO){videoInfo(activity,uri)}
            duration=info.duration; sourceWidth=info.width; sourceHeight=info.height
            end=duration
            player.setMediaItem(clipItem(uri,TrimWindow(0,duration))); player.prepare()
            status="Set the trim range and preview"
        } catch(e:CancellationException) {throw e}
        catch(e:Exception){status=e.localizedMessage ?: "Unable to read video"}
    }
    LaunchedEffect(mute) { player.volume=if(mute)0f else 1f }
    LaunchedEffect(speed) { player.setPlaybackSpeed(speed) }
    LaunchedEffect(transformer) {
        val t=transformer ?: return@LaunchedEffect
        val holder=ProgressHolder()
        while(true) {
            if(t.getProgress(holder)==Transformer.PROGRESS_STATE_AVAILABLE) progress=holder.progress
            delay(250)
        }
    }

    fun export() {
        val window=activeWindow ?: return
        if(busy) return
        player.pause()
        busy=true; progress=0; status="Exporting MP4…"
        val file=runCatching{File.createTempFile("aka_video_",".mp4",activity.cacheDir)}.getOrElse{
            status=it.localizedMessage ?: "Unable to create export file"; busy=false; return
        }
        file.delete() // Transformer creates its own output file.
        output=file
        try {
            val edited=EditedMediaItem.Builder(clipItem(uri,window)).setRemoveAudio(mute)
            val effects=mutableListOf<Effect>()
            val audioEffects=mutableListOf<AudioProcessor>()
            if(rotation!=0 || mirror) effects.add(ScaleAndRotateTransformation.Builder()
                .setRotationDegrees(-rotation.toFloat()).setScale(if(mirror)-1f else 1f,1f).build())
            if(brightness!=0f) effects.add(Brightness(brightness))
            if(contrast!=0f) effects.add(Contrast(contrast))
            if(saturation!=0f) effects.add(HslAdjustment.Builder().adjustSaturation(saturation).build())
            if(speed!=1f) {
                effects.add(SpeedChangeEffect(speed))
                if(!mute) audioEffects.add(SonicAudioProcessor().apply { setSpeed(speed); setPitch(1f) })
            }
            if(maxEdge>0 && sourceWidth>0 && sourceHeight>0) {
                val w=if(rotation%180==0) sourceWidth else sourceHeight
                val h=if(rotation%180==0) sourceHeight else sourceWidth
                limitedVideoHeight(w,h,maxEdge)?.let { effects.add(Presentation.createForHeight(it)) }
            }
            if(title.isNotBlank()) {
                val text=SpannableString(title.trim().take(80))
                text.setSpan(ForegroundColorSpan(android.graphics.Color.WHITE),0,text.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                text.setSpan(AbsoluteSizeSpan(titleSize),0,text.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                effects.add(OverlayEffect(listOf(TextOverlay.createStaticTextOverlay(text))))
            }
            edited.setEffects(Effects(audioEffects,effects))
            val t=Transformer.Builder(activity).setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object:Transformer.Listener {
                    override fun onCompleted(composition:Composition,result:ExportResult) {
                        transformer=null; copying=true; status="Saving exported clip…"
                        scope.launch {
                            try {
                                val saved=withContext(Dispatchers.IO){publishVideo(activity,file)}
                                onSaved(saved)
                            } catch(e:CancellationException){throw e}
                            catch(e:Exception){status="Save failed: "+(e.localizedMessage ?: "unknown error")}
                            finally{file.delete();output=null;copying=false;busy=false}
                        }
                    }
                    override fun onError(composition:Composition,result:ExportResult,exception:ExportException) {
                        transformer=null; file.delete(); output=null; busy=false
                        status="Export failed: "+(exception.localizedMessage ?: "codec unsupported")
                    }
                }).build()
            transformer=t
            t.start(edited.build(),file.absolutePath)
        } catch(e:Exception) {
            transformer?.cancel(); transformer=null; file.delete(); output=null; busy=false
            status=e.localizedMessage ?: "Cannot export video"
        }
    }

    Column(Modifier.fillMaxSize().background(Dark).systemBarsPadding().padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton(enabled=!busy,onClick=onBack){Text("‹ Gallery")}
            Text("VIDEO EDIT",color=Accent,fontWeight=FontWeight.Bold)
            Button(enabled=!busy && activeWindow!=null,onClick={export()}){Text("Export")}
        }
        Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.Black),contentAlignment=Alignment.Center){
            AndroidView(factory={context->PlayerView(context).apply{this.player=player;useController=true}},modifier=Modifier.fillMaxSize())
            if(busy) CircularProgressIndicator(color=Accent)
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            listOf("TRIM","COLOR","MOTION","TEXT","EXPORT").forEach { item ->
                FilterChip(selected=tab==item,enabled=!busy,onClick={tab=item},label={Text(item)})
            }
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Underlay).padding(10.dp),
            verticalArrangement=Arrangement.spacedBy(3.dp)) {
            when(tab) {
                "TRIM" -> if(activeWindow!=null) {
                    Text(seconds(activeWindow.startMs)+" — "+seconds(activeWindow.endMs)+"  |  "+seconds(activeWindow.lengthMs),color=Accent)
                    Text("Start "+seconds(start))
                    Slider(value=start.toFloat(),onValueChange={ value ->
                        val w=validTrim(duration,value.roundToLong(),end); start=w.startMs;end=w.endMs;player.pause()
                    },valueRange=0f..maxOf(1f,duration.toFloat()),enabled=!busy)
                    Text("End "+seconds(end))
                    Slider(value=end.toFloat(),onValueChange={ value ->
                        val w=validTrim(duration,start,value.roundToLong());end=w.endMs;player.pause()
                    },valueRange=0f..maxOf(1f,duration.toFloat()),enabled=!busy)
                }
                "COLOR" -> {
                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        listOf("Brightness","Contrast","Saturation").forEach { label ->
                            FilterChip(selected=adjust==label,enabled=!busy,onClick={adjust=label},label={Text(label)})
                        }
                    }
                    val value=when(adjust){"Contrast"->contrast;"Saturation"->saturation/100f;else->brightness}
                    Text(adjust+" "+String.format(Locale.US,"%.2f",value))
                    Slider(value=value,onValueChange={ v -> when(adjust) {
                        "Contrast"->contrast=v; "Saturation"->saturation=v*100f;else->brightness=v
                    }},valueRange=-1f..1f,enabled=!busy)
                    Text("Color adjustments apply to the exported video.",color=Color.Gray,style=MaterialTheme.typography.labelSmall)
                }
                "MOTION" -> {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        listOf(.5f,.75f,1f,1.25f,1.5f,2f).forEach { value ->
                            FilterChip(selected=speed==value,enabled=!busy,onClick={speed=value},label={Text("${value}×")})
                        }
                    }
                    if(activeWindow!=null) Text("Estimated output: "+seconds((activeWindow.lengthMs/speed).toLong()))
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                        Text("Mute"); Switch(checked=mute,onCheckedChange={mute=it},enabled=!busy)
                        TextButton(enabled=!busy,onClick={rotation=(rotation+90)%360}){Text("Rotate $rotation°")}
                        TextButton(enabled=!busy,onClick={mirror=!mirror}){Text(if(mirror)"Flip on" else "Flip")}
                    }
                    Text("Rotation and mirror apply on export.",color=Color.Gray,style=MaterialTheme.typography.labelSmall)
                }
                "TEXT" -> {
                    OutlinedTextField(value=title,onValueChange={title=it.take(80)},singleLine=true,
                        label={Text("Centered title / watermark")},enabled=!busy,modifier=Modifier.fillMaxWidth())
                    Text("Text size"); Slider(value=titleSize.toFloat(),onValueChange={titleSize=it.toInt()},valueRange=30f..100f,enabled=!busy)
                    Text("Text is rendered into the exported video.",style=MaterialTheme.typography.labelSmall,color=Color.Gray)
                }
                "EXPORT" -> {
                    Text(if(sourceWidth>0 && sourceHeight>0) "Source: ${sourceWidth} × ${sourceHeight}" else "Source size unknown")
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        listOf(0 to "Source",1280 to "HD max",1920 to "FHD max",3840 to "4K max").forEach{(size,label)->
                            FilterChip(selected=maxEdge==size,enabled=!busy,onClick={maxEdge=size},label={Text(label)})
                        }
                    }
                    Text("MP4 • H.264 / AAC • never upscale",style=MaterialTheme.typography.labelSmall,color=Color.Gray)
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton(enabled=!busy && activeWindow!=null,onClick={
                    activeWindow?.let{player.setMediaItem(clipItem(uri,it));player.prepare();player.play()}
                }){Text("Play selected")}
                TextButton(enabled=!busy && duration>0,onClick={
                    start=0;end=duration;mute=false;rotation=0;mirror=false;speed=1f
                    brightness=0f;contrast=0f;saturation=0f;maxEdge=0;title="";titleSize=70;player.pause()
                    player.setMediaItem(clipItem(uri,TrimWindow(0,duration)));player.prepare()
                }){Text("Reset")}
            }
        }
        if(busy){
            LinearProgressIndicator(progress={progress/100f},modifier=Modifier.fillMaxWidth())
            if(!copying) TextButton(onClick={
                transformer?.cancel();transformer=null;output?.delete();output=null;busy=false;status="Export cancelled"
            }){Text("Cancel export")}
        }
        Text(status,color=Color.LightGray,style=MaterialTheme.typography.bodySmall)
    }
}
