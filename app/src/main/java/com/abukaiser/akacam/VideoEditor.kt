package com.abukaiser.akacam

import android.content.ContentValues
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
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

private val Accent=Color(0xFFD8FF45)
private val Dark=Color(0xFF0C0F11)
private val Underlay=Color(0xFF171B1D)

private fun seconds(ms:Long):String=String.format(Locale.US,"%.2f s",ms/1000.0)

private fun videoDuration(activity:ComponentActivity,uri:Uri):Long {
    val retriever=MediaMetadataRetriever()
    return try {
        retriever.setDataSource(activity,uri)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf{it>0}
            ?: error("Video duration not available")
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
            duration=withContext(Dispatchers.IO){videoDuration(activity,uri)}
            end=duration
            player.setMediaItem(clipItem(uri,TrimWindow(0,duration))); player.prepare()
            status="Set the trim range and preview"
        } catch(e:CancellationException) {throw e}
        catch(e:Exception){status=e.localizedMessage ?: "Unable to read video"}
    }
    LaunchedEffect(mute) { player.volume=if(mute)0f else 1f }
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
            if(rotation!=0) edited.setEffects(Effects(emptyList(),listOf(
                ScaleAndRotateTransformation.Builder().setRotationDegrees(-rotation.toFloat()).build()
            )))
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
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Underlay).padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Text("TRIM",color=Accent,fontWeight=FontWeight.Bold)
            if(activeWindow!=null){
                Text(seconds(activeWindow.startMs)+"  —  "+seconds(activeWindow.endMs)+"   |   "+seconds(activeWindow.lengthMs))
                Text("Start "+seconds(start))
                Slider(value=start.toFloat(),onValueChange={ value ->
                    val w=validTrim(duration,value.roundToLong(),end);start=w.startMs;end=w.endMs;player.pause()
                },valueRange=0f..maxOf(1f,duration.toFloat()),enabled=!busy)
                Text("End "+seconds(end))
                Slider(value=end.toFloat(),onValueChange={ value ->
                    val w=validTrim(duration,start,value.roundToLong());end=w.endMs;player.pause()
                },valueRange=0f..maxOf(1f,duration.toFloat()),enabled=!busy)
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                Text("Mute audio");Switch(checked=mute,onCheckedChange={mute=it},enabled=!busy)
                TextButton(enabled=!busy,onClick={rotation=(rotation+90)%360}){Text("Rotate $rotation°")}
            }
            if(rotation!=0) Text("Rotation is applied to the exported video.",style=MaterialTheme.typography.bodySmall,color=Color.Gray)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                TextButton(enabled=!busy && activeWindow!=null,onClick={
                    activeWindow?.let{player.setMediaItem(clipItem(uri,it));player.prepare();player.play()}
                }){Text("Play selected clip")}
                TextButton(enabled=!busy && duration>0,onClick={
                    start=0;end=duration;mute=false;rotation=0;player.pause()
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
