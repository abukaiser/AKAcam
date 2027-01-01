package com.abukaiser.akacam

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Accent = Color(0xFFD8FF45)
private val Dark = Color(0xFF0C0F11)
private val Underlay = Color(0xFF171B1D)

private data class PhotoEdits(
    val rotation:Int=0, val mirror:Boolean=false, val crop:CropRatio=CropRatio.ORIGINAL,
    val filter:PhotoFilter=PhotoFilter.ORIGINAL, val intensity:Float=1f,
    val brightness:Float=0f, val contrast:Float=1f, val saturation:Float=1f,
    val watermark:Boolean=false, val mark:String="AKAcam"
)

private fun decodePhoto(activity:ComponentActivity, uri:Uri, limit:Int):Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(activity.contentResolver,uri)) { decoder,info,_ ->
        decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
        val (w,h)=boundedPhotoSize(info.size.width,info.size.height,limit)
        decoder.setTargetSize(w,h)
    }

private fun renderPhoto(source:Bitmap, edits:PhotoEdits):Bitmap {
    val transform=Matrix().apply {
        postRotate(edits.rotation.toFloat())
        if(edits.mirror) postScale(-1f,1f)
    }
    val oriented=Bitmap.createBitmap(source,0,0,source.width,source.height,transform,true)
    val crop=centerCrop(oriented.width,oriented.height,edits.crop.ratio)
    val out=Bitmap.createBitmap(crop.width,crop.height,Bitmap.Config.ARGB_8888)
    try {
        val c=edits.contrast
        val offset=(1f-c)*127.5f+edits.brightness*100f
        val colors=ColorMatrix(edits.filter.atIntensity(edits.intensity)).apply {
            postConcat(ColorMatrix().apply { setSaturation(edits.saturation) })
            postConcat(ColorMatrix(floatArrayOf(c,0f,0f,0f,offset,0f,c,0f,0f,offset,0f,0f,c,0f,offset,0f,0f,0f,1f,0f)))
        }
        val canvas=Canvas(out)
        canvas.drawBitmap(oriented,Rect(crop.x,crop.y,crop.x+crop.width,crop.y+crop.height),
            Rect(0,0,crop.width,crop.height),Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter=ColorMatrixColorFilter(colors)
            })
        if(edits.watermark && edits.mark.isNotBlank()) {
            val text=edits.mark.trim().take(60)
            val margin=minOf(out.width,out.height)*.04f
            val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color=android.graphics.Color.WHITE
                typeface=Typeface.create(Typeface.SANS_SERIF,Typeface.BOLD)
                textSize=minOf(out.width,out.height)*.045f
                textAlign=Paint.Align.RIGHT
                setShadowLayer(textSize*.1f,0f,textSize*.05f,android.graphics.Color.BLACK)
            }
            val available=out.width-2*margin
            val measured=paint.measureText(text)
            if(measured>available && measured>0) paint.textSize*=available/measured
            canvas.drawText(text,out.width-margin,out.height-margin,paint)
        }
        return out
    } catch(e:Exception) {
        out.recycle()
        throw e
    } finally {
        if(oriented!==source) oriented.recycle()
    }
}

private fun exportPhoto(activity:ComponentActivity,uri:Uri,edits:PhotoEdits):Uri {
    val source=decodePhoto(activity,uri,3072)
    var output:Bitmap?=null
    var destination:Uri?=null
    val resolver=activity.contentResolver
    try {
        val result=renderPhoto(source,edits)
        output=result
        val name="AKA_EDIT_"+SimpleDateFormat("yyyyMMdd_HHmmss_SSS",Locale.US).format(Date())+".jpg"
        val target=resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME,name)
            put(MediaStore.Images.Media.MIME_TYPE,"image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/AKAcam")
            put(MediaStore.Images.Media.IS_PENDING,1)
        }) ?: error("Could not create image file")
        destination=target
        resolver.openOutputStream(target)?.use { check(result.compress(Bitmap.CompressFormat.JPEG,96,it)) }
            ?: error("Could not open image file")
        check(resolver.update(target,ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING,0) },null,null)==1)
        return target
    } catch(e:Exception) {
        destination?.let { runCatching { resolver.delete(it,null,null) } }
        throw e
    } finally {
        source.recycle()
        output?.recycle()
    }
}

@Composable
internal fun PhotoEditorScreen(activity:ComponentActivity,uri:Uri,onBack:()->Unit,onSaved:(Uri)->Unit) {
    val scope=rememberCoroutineScope()
    var settings by remember { mutableStateOf(PhotoEdits()) }
    var tab by remember { mutableStateOf("FILTER") }
    var source by remember { mutableStateOf<Bitmap?>(null) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Loading photo…") }
    BackHandler { if(!busy) onBack() }
    LaunchedEffect(uri) {
        try {
            source=withContext(Dispatchers.IO) { decodePhoto(activity,uri,1024) }
            status="Edits are saved as a copy"
        } catch(e:CancellationException) { throw e }
        catch(e:Exception) { status=e.localizedMessage ?: "Unable to decode photo" }
    }
    LaunchedEffect(source,settings) {
        val original=source ?: return@LaunchedEffect
        delay(80)
        try { preview=withContext(Dispatchers.Default) { renderPhoto(original,settings) } }
        catch(e:CancellationException) { throw e }
        catch(e:Exception) { status=e.localizedMessage ?: "Preview failed" }
    }
    Column(Modifier.fillMaxSize().background(Dark).systemBarsPadding().padding(12.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton(enabled=!busy,onClick=onBack) { Text("‹ Gallery") }
            Text("PHOTO EDIT",fontWeight=FontWeight.Bold,color=Accent)
            Button(enabled=!busy && preview!=null,onClick={
                val chosen=settings
                busy=true; status="Exporting JPEG…"
                scope.launch {
                    try {
                        val result=withContext(Dispatchers.IO) { exportPhoto(activity,uri,chosen) }
                        onSaved(result)
                    } catch(e:CancellationException) { throw e }
                    catch(e:Exception) { status="Export failed: "+(e.localizedMessage ?: "unknown error") }
                    finally { busy=false }
                }
            }) { Text("Save copy") }
        }
        Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.Black),
            contentAlignment=Alignment.Center) {
            val bitmap=preview
            if(bitmap!=null) Image(bitmap=bitmap.asImageBitmap(),contentDescription="Edited photo preview",
                modifier=Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
            else if(source==null) Text(status,color=Color.Gray)
            if(busy) CircularProgressIndicator(color=Accent)
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
            listOf("FILTER","TUNE","CROP","MARK").forEach { value ->
                TextButton(enabled=!busy,onClick={tab=value}) { Text(value,color=if(tab==value) Accent else Color.Gray) }
            }
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Underlay).padding(10.dp),
            verticalArrangement=Arrangement.spacedBy(4.dp)) {
            when(tab) {
                "FILTER" -> {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        PhotoFilter.entries.forEach { item ->
                            FilterChip(selected=settings.filter==item,enabled=!busy,onClick={ settings=settings.copy(filter=item) },
                                label={Text(item.label)})
                        }
                    }
                    Text("Intensity "+(settings.intensity*100).toInt()+"%")
                    Slider(value=settings.intensity,onValueChange={settings=settings.copy(intensity=it)},enabled=!busy)
                }
                "TUNE" -> {
                    Text("Brightness "+(settings.brightness*100).toInt())
                    Slider(value=settings.brightness,onValueChange={settings=settings.copy(brightness=it)},valueRange=-1f..1f,enabled=!busy)
                    Text("Contrast "+(settings.contrast*100).toInt()+"%")
                    Slider(value=settings.contrast,onValueChange={settings=settings.copy(contrast=it)},valueRange=.5f..1.5f,enabled=!busy)
                    Text("Saturation "+(settings.saturation*100).toInt()+"%")
                    Slider(value=settings.saturation,onValueChange={settings=settings.copy(saturation=it)},valueRange=0f..2f,enabled=!busy)
                }
                "CROP" -> {
                    Text("Center crop")
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        CropRatio.entries.forEach { ratio ->
                            FilterChip(selected=settings.crop==ratio,enabled=!busy,onClick={settings=settings.copy(crop=ratio)},label={Text(ratio.label)})
                        }
                    }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                        TextButton(enabled=!busy,onClick={settings=settings.copy(rotation=(settings.rotation+270)%360)}) { Text("↶ 90°") }
                        TextButton(enabled=!busy,onClick={settings=settings.copy(rotation=(settings.rotation+90)%360)}) { Text("↷ 90°") }
                        TextButton(enabled=!busy,onClick={settings=settings.copy(mirror=!settings.mirror)}) { Text(if(settings.mirror) "Flip on" else "Flip") }
                    }
                }
                "MARK" -> {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                        Text("Text watermark")
                        Switch(checked=settings.watermark,onCheckedChange={settings=settings.copy(watermark=it)},enabled=!busy)
                    }
                    OutlinedTextField(value=settings.mark,onValueChange={settings=settings.copy(mark=it.take(60))},
                        label={Text("Bottom-right watermark")},enabled=!busy && settings.watermark,singleLine=true,modifier=Modifier.fillMaxWidth())
                }
            }
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text(status,color=Color.LightGray,style=MaterialTheme.typography.bodySmall,modifier=Modifier.weight(1f))
            TextButton(enabled=!busy,onClick={settings=PhotoEdits()}) { Text("Reset") }
        }
    }
}
