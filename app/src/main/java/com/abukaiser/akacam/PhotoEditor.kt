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
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.pow
import kotlin.math.roundToInt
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

private val Accent = Color(0xFFE4C28A)
private val Dark = Color(0xFF080808)
private val Underlay = Color(0xFF181818)

private data class PhotoEdits(
    val rotation:Int=0, val mirror:Boolean=false, val crop:CropRatio=CropRatio.ORIGINAL,
    val filter:PhotoFilter=PhotoFilter.ORIGINAL, val intensity:Float=1f,
    val brightness:Float=0f, val contrast:Float=1f, val saturation:Float=1f,
    val exposure:Float=0f, val warmth:Float=0f, val tint:Float=0f,
    val highlights:Float=0f, val shadows:Float=0f, val vignette:Float=0f,
    val sharpness:Float=0f, val cropX:Float=0f, val cropY:Float=0f,
    val watermark:Boolean=false, val mark:String="AKAcam", val markOpacity:Float=1f,
    val markPosition:Int=3, val markSize:Float=.045f,
    val exportLimit:Int=3072, val jpegQuality:Int=98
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
    val crop=positionedCrop(oriented.width,oriented.height,edits.crop.ratio,edits.cropX,edits.cropY)
    val out=Bitmap.createBitmap(crop.width,crop.height,Bitmap.Config.ARGB_8888)
    try {
        val c=edits.contrast
        val offset=(1f-c)*127.5f+edits.brightness*100f
        val exp=2f.pow(edits.exposure)
        val colors=ColorMatrix(edits.filter.atIntensity(edits.intensity)).apply {
            postConcat(ColorMatrix().apply { setSaturation(edits.saturation) })
            postConcat(ColorMatrix(floatArrayOf(exp,0f,0f,0f,edits.warmth*20f,
                0f,exp,0f,0f,edits.tint*20f,0f,0f,exp,0f,-edits.warmth*20f,0f,0f,0f,1f,0f)))
            postConcat(ColorMatrix(floatArrayOf(c,0f,0f,0f,offset,0f,c,0f,0f,offset,0f,0f,c,0f,offset,0f,0f,0f,1f,0f)))
        }
        val canvas=Canvas(out)
        canvas.drawBitmap(oriented,Rect(crop.x,crop.y,crop.x+crop.width,crop.y+crop.height),
            Rect(0,0,crop.width,crop.height),Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter=ColorMatrixColorFilter(colors)
            })
        if(edits.highlights!=0f || edits.shadows!=0f || edits.sharpness>0f) applyDetail(out,edits)
        if(edits.vignette>0f) {
            val radius=kotlin.math.hypot(out.width/2f,out.height/2f)
            val vignette=Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader=RadialGradient(out.width/2f,out.height/2f,radius,
                    intArrayOf(0,0,((edits.vignette*200).toInt() shl 24)),floatArrayOf(0f,.45f,1f),Shader.TileMode.CLAMP)
            }
            canvas.drawRect(0f,0f,out.width.toFloat(),out.height.toFloat(),vignette)
        }
        if(edits.watermark && edits.mark.isNotBlank()) {
            val text=edits.mark.trim().take(60)
            val margin=minOf(out.width,out.height)*.04f
            val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color=android.graphics.Color.WHITE
                typeface=Typeface.create(Typeface.SANS_SERIF,Typeface.BOLD)
                textSize=minOf(out.width,out.height)*edits.markSize
                alpha=(255*edits.markOpacity).toInt().coerceIn(0,255)
                textAlign=if(edits.markPosition%2==0) Paint.Align.LEFT else Paint.Align.RIGHT
                setShadowLayer(textSize*.1f,0f,textSize*.05f,android.graphics.Color.BLACK)
            }
            val available=out.width-2*margin
            val measured=paint.measureText(text)
            if(measured>available && measured>0) paint.textSize*=available/measured
            val x=if(edits.markPosition%2==0) margin else out.width-margin
            val y=if(edits.markPosition<2) margin-paint.ascent() else out.height-margin
            canvas.drawText(text,x,y,paint)
        }
        return out
    } catch(e:Exception) {
        out.recycle()
        throw e
    } finally {
        if(oriented!==source) oriented.recycle()
    }
}

private fun applyDetail(bitmap:Bitmap, edits:PhotoEdits) {
    val w=bitmap.width; val h=bitmap.height
    var current=IntArray(w); var previous=IntArray(w); var next=IntArray(w)
    val result=IntArray(w)
    val tone=FloatArray(256) { i ->
        val lum=i/255f
        edits.shadows*55f*(1f-lum).pow(2f)+edits.highlights*55f*lum.pow(2f)
    }
    bitmap.getPixels(current,0,w,0,0,w,1); current.copyInto(previous)
    for(y in 0 until h) {
        if(y+1<h) bitmap.getPixels(next,0,w,0,y+1,w,1) else current.copyInto(next)
        for(x in 0 until w) {
            val p=current[x]; val lum=luma(p).toFloat()
            val detail=if(edits.sharpness>0f) (lum-(luma(current[(x-1).coerceAtLeast(0)])+luma(current[(x+1).coerceAtMost(w-1)])+
                luma(previous[x])+luma(next[x]))/4f)*edits.sharpness*.7f else 0f
            val delta=(tone[lum.toInt()]+detail).roundToInt()
            val r=(((p shr 16) and 255)+delta).coerceIn(0,255)
            val g=(((p shr 8) and 255)+delta).coerceIn(0,255)
            val b=((p and 255)+delta).coerceIn(0,255)
            result[x]=0xff000000.toInt() or (r shl 16) or (g shl 8) or b
        }
        bitmap.setPixels(result,0,w,0,y,w,1)
        val old=previous; previous=current; current=next; next=old
    }
}

private fun exportPhoto(activity:ComponentActivity,uri:Uri,edits:PhotoEdits):Uri {
    val source=decodePhoto(activity,uri,edits.exportLimit)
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
        resolver.openOutputStream(target)?.use { check(result.compress(Bitmap.CompressFormat.JPEG,edits.jpegQuality,it)) }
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
    var adjustment by remember { mutableStateOf("Exposure") }
    var compare by remember { mutableStateOf(false) }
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
        catch(e:OutOfMemoryError) { status="Not enough memory for preview." }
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
                    catch(e:OutOfMemoryError) { status="Not enough memory. Choose a smaller export size." }
                    finally { busy=false }
                }
            }) { Text("Save copy") }
        }
        Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.Black),
            contentAlignment=Alignment.Center) {
            val bitmap=if(compare) source else preview
            if(bitmap!=null) Image(bitmap=bitmap.asImageBitmap(),contentDescription="Edited photo preview",
                modifier=Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
            else if(source==null) Text(status,color=Color.Gray)
            if(busy) CircularProgressIndicator(color=Accent)
            TextButton(onClick={ compare=!compare },enabled=!busy, modifier=Modifier.align(Alignment.BottomEnd)
                .padding(6.dp).background(Color.Black.copy(alpha=.65f),RoundedCornerShape(10.dp))) {
                Text(if(compare) "Original" else "Compare",color=Accent)
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(2.dp)) {
            listOf("FILTER","TUNE","CROP","MARK","EXPORT").forEach { value ->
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
                    val labels=listOf("Exposure","Brightness","Contrast","Saturation","Warmth","Tint","Highlights","Shadows","Sharpness","Vignette")
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        labels.forEach { item -> FilterChip(selected=adjustment==item,enabled=!busy,onClick={adjustment=item},label={Text(item)}) }
                    }
                    val value=when(adjustment) {
                        "Exposure"->settings.exposure; "Brightness"->settings.brightness; "Contrast"->settings.contrast-1f
                        "Saturation"->settings.saturation-1f; "Warmth"->settings.warmth; "Tint"->settings.tint
                        "Highlights"->settings.highlights; "Shadows"->settings.shadows
                        "Sharpness"->settings.sharpness; else->settings.vignette
                    }
                    Text(adjustment+"  "+String.format(Locale.US,"%.2f",value))
                    Slider(value=value,onValueChange={ v ->
                        settings=when(adjustment){
                            "Exposure"->settings.copy(exposure=v); "Brightness"->settings.copy(brightness=v)
                            "Contrast"->settings.copy(contrast=1f+v); "Saturation"->settings.copy(saturation=1f+v)
                            "Warmth"->settings.copy(warmth=v); "Tint"->settings.copy(tint=v)
                            "Highlights"->settings.copy(highlights=v); "Shadows"->settings.copy(shadows=v)
                            "Sharpness"->settings.copy(sharpness=v); else->settings.copy(vignette=v)
                        }
                    },valueRange=if(adjustment=="Sharpness"||adjustment=="Vignette") 0f..1f else if(adjustment=="Contrast") -.5f..0.5f else -1f..1f,enabled=!busy)
                }
                "CROP" -> {
                    Text("Crop position")
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        CropRatio.entries.forEach { ratio ->
                            FilterChip(selected=settings.crop==ratio,enabled=!busy,onClick={settings=settings.copy(crop=ratio)},label={Text(ratio.label)})
                        }
                    }
                    if(settings.crop!=CropRatio.ORIGINAL) {
                        Text("Horizontal"); Slider(value=settings.cropX,onValueChange={settings=settings.copy(cropX=it)},valueRange=-1f..1f,enabled=!busy)
                        Text("Vertical"); Slider(value=settings.cropY,onValueChange={settings=settings.copy(cropY=it)},valueRange=-1f..1f,enabled=!busy)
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
                        label={Text("Watermark text")},enabled=!busy && settings.watermark,singleLine=true,modifier=Modifier.fillMaxWidth())
                    if(settings.watermark) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(3.dp)) {
                            listOf("Top left","Top right","Bottom left","Bottom right").forEachIndexed { i,label ->
                                FilterChip(selected=settings.markPosition==i,enabled=!busy,onClick={settings=settings.copy(markPosition=i)},label={Text(label)})
                            }
                        }
                        Text("Opacity"); Slider(value=settings.markOpacity,onValueChange={settings=settings.copy(markOpacity=it)},valueRange=.2f..1f,enabled=!busy)
                        Text("Size"); Slider(value=settings.markSize,onValueChange={settings=settings.copy(markSize=it)},valueRange=.025f..0.10f,enabled=!busy)
                    }
                }
                "EXPORT" -> {
                    Text("Maximum long edge (never upscales)")
                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        listOf(2048,3072,4096).forEach { size ->
                            FilterChip(selected=settings.exportLimit==size,onClick={settings=settings.copy(exportLimit=size)},enabled=!busy,label={Text("${size}px")})
                        }
                    }
                    Text("JPEG quality")
                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        listOf(85,95,98,100).forEach { quality ->
                            FilterChip(selected=settings.jpegQuality==quality,onClick={settings=settings.copy(jpegQuality=quality)},enabled=!busy,label={Text("$quality")})
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text(status,color=Color.LightGray,style=MaterialTheme.typography.bodySmall,modifier=Modifier.weight(1f))
            TextButton(enabled=!busy,onClick={settings=PhotoEdits()}) { Text("Reset") }
        }
    }
}
