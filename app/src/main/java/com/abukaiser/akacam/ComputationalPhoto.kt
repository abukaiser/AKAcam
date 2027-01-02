package com.abukaiser.akacam

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class ComputedPhoto(val file: File, val width: Int, val height: Int, val used: Int, val hdr: Boolean)
internal data class ComputedSave(val uri: Uri, val width: Int, val height: Int, val used: Int, val hdr: Boolean, val processed: Boolean)
internal data class SmartShift(val dx: Int, val dy: Int, val error: Float)
private data class Sample(val w:Int,val h:Int,val luma:IntArray,val profile:SceneProfile?)
private data class Candidate(val decoder: BitmapRegionDecoder,val dx:Int,val dy:Int,val gain:Float,val bracket:Boolean)
private data class Stripe(val candidate:Candidate,val top:Int,val pixels:IntArray,val rows:Int,val stable:BooleanArray)

internal fun smartLuma(p:Int):Int = (77*((p ushr 16) and 255)+150*((p ushr 8) and 255)+29*(p and 255)) ushr 8
private fun red(p:Int)=(p ushr 16) and 255
private fun green(p:Int)=(p ushr 8) and 255
private fun blue(p:Int)=p and 255
private fun rgb(r:Int,g:Int,b:Int)=(0xff shl 24) or (r.coerceIn(0,255) shl 16) or (g.coerceIn(0,255) shl 8) or b.coerceIn(0,255)

private fun sample(file:File,sceneIso:Int?=null,night:Boolean=false):Sample? {
    val b=BitmapFactory.decodeFile(file.absolutePath,BitmapFactory.Options().apply {
        inSampleSize=8;inPreferredConfig=Bitmap.Config.ARGB_8888
    }) ?: return null
    try {
        val p=IntArray(b.width*b.height)
        b.getPixels(p,0,b.width,0,0,b.width,b.height)
        val profile=sceneIso?.let{analyzeScene(p,b.width,b.height,it,night)}
        for(i in p.indices) p[i]=smartLuma(p[i])
        return Sample(b.width,b.height,p,profile)
    } finally { b.recycle() }
}

internal fun needsHighlightBracket(file:File):Boolean = runCatching {
    val p=sample(file)?.luma ?: return@runCatching false
    val highlights=p.count { it>=243 }
    val shadows=p.count { it<75 }
    highlights>p.size/150 && shadows>p.size/10
}.getOrDefault(false)


// Use measured capture ISO and downsampled luminance, never the preview dimensions.
// A low-risk scene needs only one reference; dark/noisy scenes keep temporal fusion.
internal data class FastCapturePlan(val frames:Int,val bracket:Boolean)
internal fun chooseFastCapture(iso:Int,median:Int,shadows:Float,highlights:Float,quality:Boolean):FastCapturePlan {
    val hdr=highlights>1f/150f && shadows>.10f
    val frames=when {
        quality -> 3
        median<65 || (iso>=2400 && median<105) || shadows>.60f -> 3
        hdr || iso>=1600 || median<100 || shadows>.35f -> 2
        else -> 1
    }
    return FastCapturePlan(frames,hdr)
}
internal fun planFastCapture(file:File,quality:Boolean):FastCapturePlan = runCatching {
    val p=sample(file)?.luma ?: return@runCatching FastCapturePlan(if(quality) 3 else 2,false)
    chooseFastCapture(iso(file),median(p),p.count{it<75}.toFloat()/p.size,
        p.count{it>=243}.toFloat()/p.size,quality)
}.getOrDefault(FastCapturePlan(if(quality) 3 else 2,false))

// Stop extending the burst if sparse, exposure-normalized frames disagree.
internal fun fastCaptureMotion(first:File,second:File):Boolean = runCatching {
    val a=sample(first) ?: return@runCatching false
    val b=sample(second) ?: return@runCatching false
    if(a.w!=b.w || a.h!=b.h) return@runCatching true
    val shift=smartAlign(a.luma,b.luma,a.w,a.h,gain(a,b),radius=4)
    shift.error>14f
}.getOrDefault(false)

// Search sparse image samples, minimizing robust exposure-normalized luma error.
internal fun smartAlign(ref:IntArray, other:IntArray, w:Int,h:Int, gain:Float, radius:Int=10):SmartShift {
    if(w<2*radius+8 || h<2*radius+8 || ref.size!=w*h || other.size!=ref.size)
        return SmartShift(0,0,999f)
    var best=SmartShift(0,0,999f)
    for(dy in -radius..radius) for(dx in -radius..radius) {
        var sum=0L;var n=0
        for(y in radius until h-radius step 4) for(x in radius until w-radius step 4) {
            val a=ref[y*w+x]
            val b=(other[(y+dy)*w+x+dx]*gain).roundToInt().coerceIn(0,255)
            sum+=abs(a-b).coerceAtMost(60);n++
        }
        val score=sum.toFloat()/n + (abs(dx)+abs(dy))*.015f
        if(score<best.error) best=SmartShift(dx,dy,score)
    }
    return best
}

private fun median(p:IntArray):Int {
    val h=IntArray(256)
    for(v in p) h[v.coerceIn(0,255)]++
    var sum=0
    for(i in h.indices){sum+=h[i];if(sum>=p.size/2)return i}
    return 0
}
private fun gain(a:Sample,b:Sample):Float = ((median(a.luma)+8f)/(median(b.luma)+8f)).coerceIn(.65f,3.2f)

private fun decode(decoder:BitmapRegionDecoder,rect:Rect):IntArray {
    val b=decoder.decodeRegion(rect,BitmapFactory.Options().apply { inPreferredConfig=Bitmap.Config.ARGB_8888 })
        ?: error("Cannot decode photo stripe")
    try {
        require(b.width==rect.width() && b.height==rect.height())
        return IntArray(b.width*b.height).also { b.getPixels(it,0,b.width,0,0,b.width,b.height) }
    } finally { b.recycle() }
}

// Refine 1/8-resolution alignment on the strongest textured central patch.
private fun refine(ref:BitmapRegionDecoder,candidate:BitmapRegionDecoder,s:Sample,shift:SmartShift,gain:Float):SmartShift {
    val w=ref.width;val h=ref.height
    val mx=(shift.dx*w.toFloat()/s.w).roundToInt()
    val my=(shift.dy*h.toFloat()/s.h).roundToInt()
    val radius=5
    val edge=minOf(224,w/4,h/4)
    if(edge<32)return SmartShift(mx,my,shift.error)
    var cx=w/2;var cy=h/2;var texture=-1L
    for(gy in 1..3) for(gx in 1..3) {
        val sx=s.w*gx/4;val sy=s.h*gy/4
        var t=0L
        for(y in maxOf(1,sy-8) until minOf(s.h-1,sy+8)) for(x in maxOf(1,sx-8) until minOf(s.w-1,sx+8)) {
            val i=y*s.w+x;t+=abs(s.luma[i]-s.luma[i+1])+abs(s.luma[i]-s.luma[i+s.w])
        }
        if(t>texture){texture=t;cx=sx*w/s.w;cy=sy*h/s.h}
    }
    val x=cx-edge/2;val y=cy-edge/2
    val left=x+mx-radius;val top=y+my-radius;val extent=edge+2*radius
    if(x<0||y<0||x+edge>w||y+edge>h||left<0||top<0||left+extent>w||top+extent>h)
        return SmartShift(mx,my,shift.error)
    val a=decode(ref,Rect(x,y,x+edge,y+edge))
    val b=decode(candidate,Rect(left,top,left+extent,top+extent))
    var best=SmartShift(mx,my,999f)
    for(dy in -radius..radius) for(dx in -radius..radius) {
        var total=0L;var n=0
        for(yy in 2 until edge-2 step 4)for(xx in 2 until edge-2 step 4){
            val aa=smartLuma(a[yy*edge+xx])
            val bb=(smartLuma(b[(yy+dy+radius)*extent+xx+dx+radius])*gain).roundToInt().coerceIn(0,255)
            total+=abs(aa-bb).coerceAtMost(60);n++
        }
        val score=total.toFloat()/n+(abs(dx)+abs(dy))*.012f
        if(score<best.error)best=SmartShift(mx+dx,my+dy,score)
    }
    return best
}

// Local motion rejection includes chroma so similarly bright colored moving objects do not smear.
internal fun smartAccept(ref:Int, other:Int, threshold:Int):Boolean {
    return abs(smartLuma(ref)-smartLuma(other))<=threshold &&
        maxOf(abs(red(ref)-red(other)),abs(green(ref)-green(other)),abs(blue(ref)-blue(other)))<=threshold+20
}
private fun normalize(p:Int,gain:Float)=rgb((red(p)*gain).roundToInt(),(green(p)*gain).roundToInt(),(blue(p)*gain).roundToInt())
internal fun smartHdrPixel(base:Int, bracket:Int, gain:Float):Int {
    val y=smartLuma(base)
    val by=smartLuma(bracket)
    if(y<215 || by>245 || gain<1.08f || by*gain<y-24 || by*gain>y+145) return base
    // Roll off the bracket's recovered highlights instead of clipping the normalized values.
    val v=by*gain
    val d=(v-210f).coerceAtLeast(0f)
    val mapped=210f+45f*d/(d+32f)
    val strength=((y-215)/35f).coerceIn(0f,.9f)
    val factor=mapped/by.coerceAtLeast(1)
    return rgb((red(base)*(1-strength)+red(bracket)*factor*strength).roundToInt(),
        (green(base)*(1-strength)+green(bracket)*factor*strength).roundToInt(),
        (blue(base)*(1-strength)+blue(bracket)*factor*strength).roundToInt())
}

// Edge-aware luma/chroma denoising. Higher ISO and dark flat regions get more smoothing.
internal fun smartCleanPixel(center:Int,neighbors:IntArray,iso:Int,lift:Float,beauty:Float=0f,faceDetail:Float=0f,scene:SceneLight=SceneLight.LOW_LIGHT):Int {
    val y=smartLuma(center);val r=red(center);val g=green(center);val b=blue(center)
    val noise=(if(iso>=2000) 15 else if(iso>=1000) 12 else if(iso>=400) 8 else 5)+(if(y<80) 4 else 0)
    var sy=y*3;var sr=r*3;var sg=g*3;var sb=b*3;var weight=3
    var edges=0
    var minY=y;var maxY=y
    for(p in neighbors){
        val py=smartLuma(p);val d=abs(py-y)
        minY=minOf(minY,py);maxY=maxOf(maxY,py)
        if(d>noise*2){edges++;continue}
        if(maxOf(abs(red(p)-r),abs(green(p)-g),abs(blue(p)-b))>noise*3+8) continue
        val w=if(d<=noise) 2 else 1
        sy+=py*w;sr+=red(p)*w;sg+=green(p)*w;sb+=blue(p)*w;weight+=w
    }
    val ay=sy/weight
    // Opposing neighbors distinguish real directional texture from isolated grain.
    val gradient=if(neighbors.size>=8) maxOf(abs(smartLuma(neighbors[3])-smartLuma(neighbors[4])),
        abs(smartLuma(neighbors[1])-smartLuma(neighbors[6])),
        abs(smartLuma(neighbors[0])-smartLuma(neighbors[7])),
        abs(smartLuma(neighbors[2])-smartLuma(neighbors[5]))) else 0
    val structured=gradient>noise*2 || edges>=3
    val detail=faceDetail.coerceIn(0f,1f)
    val sceneDenoise=when(scene){SceneLight.DAYLIGHT->.78f;SceneLight.INDOOR->.92f;SceneLight.LOW_LIGHT->1f}
    val base=if(iso>=1000) .67f else .37f
    val strength=if(structured) .16f*(1f-.35f*detail) else
        (base*sceneDenoise+(if(edges==0) beauty.coerceIn(0f,1f)*.22f else 0f)).coerceAtMost(.85f)
    val chroma=if(structured) .22f else if(iso>=1000) .72f else .43f
    val cleanY=y+(ay-y)*strength
    // Contrast-limited microdetail, never sharpen isolated grain or clipped highlights.
    val amount=when(scene){SceneLight.DAYLIGHT->.24f;SceneLight.INDOOR->.17f;SceneLight.LOW_LIGHT->.07f}
    val sharpen=if(structured && gradient>noise*2 && iso<2000 && y in 25..230 && edges<7)
        ((y-ay)*amount*(1f+.2f*detail)).coerceIn(-3f,3f) else 0f
    val shadow=lift*(1f-y/255f)*(1f-y/255f)*y
    val outY=(cleanY+sharpen).coerceIn(minY.toFloat(),maxY.toFloat())+shadow
    fun channel(v:Int,mean:Int):Int = (outY+(v-y)*(1-chroma)+(mean-ay)*chroma).roundToInt()
    return rgb(channel(r,sr/weight),channel(g,sg/weight),channel(b,sb/weight))
}

private fun exifOrientation(file:File)=runCatching {
    ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION,1)
}.getOrDefault(1)
private fun iso(file:File)=runCatching {
    val exif=ExifInterface(file.absolutePath)
    exif.getAttributeInt("PhotographicSensitivity",exif.getAttributeInt("ISOSpeedRatings",800)).coerceIn(50,12800)
}.getOrDefault(800)

private fun copyExif(original:File, output:File) {
    val input=ExifInterface(original.absolutePath);val out=ExifInterface(output.absolutePath)
    for (tag in listOf("Orientation","Make","Model","DateTime","DateTimeOriginal","DateTimeDigitized",
        "SubSecTime","SubSecTimeOriginal","SubSecTimeDigitized","ExposureTime","FNumber","PhotographicSensitivity",
        "ISOSpeedRatings","FocalLength","FocalLengthIn35mmFilm","WhiteBalance","Flash","ExposureBiasValue",
        "MeteringMode","GPSLatitude","GPSLatitudeRef","GPSLongitude","GPSLongitudeRef","GPSAltitude",
        "GPSAltitudeRef","GPSDateStamp","GPSTimeStamp","GPSProcessingMethod"))
        input.getAttribute(tag)?.let { out.setAttribute(tag,it) }
    out.saveAttributes()
}

@Suppress("DEPRECATION")
internal fun renderComputationalPhoto(context:Context,frames:List<NightFrame>,night:Boolean,selfie:SelfieOptions=SelfieOptions()):ComputedPhoto? {
    if(frames.isEmpty())return null
    val original=frames.first().file
    var output:Bitmap?=null
    var reference:BitmapRegionDecoder?=null
    var temp:File?=null
    val candidates=mutableListOf<Candidate>()
    try {
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(original.absolutePath,bounds)
        val w=bounds.outWidth;val h=bounds.outHeight
        val count=w.toLong()*h
        val memory=context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val rt=Runtime.getRuntime()
        val available=rt.maxMemory()-(rt.totalMemory()-rt.freeMemory())
        // Decode only one full bitmap. Other frames are decoded as small JPEG stripes.
        if(w<3||h<3||count*4+20L*1024*1024>minOf(available*2/3,memory.memoryClass.toLong()*1024*1024*2/3))return null
        val image=BitmapFactory.decodeFile(original.absolutePath,BitmapFactory.Options().apply{
            inMutable=true;inPreferredConfig=Bitmap.Config.ARGB_8888
        }) ?: return null
        output=image
        val noise=iso(original)
        val refSample=sample(original,noise,night) ?: return null
        val ref=if(frames.size>1) BitmapRegionDecoder.newInstance(original.absolutePath,false) else null
        reference=ref
        val orientation=exifOrientation(original)
        val threshold=if(noise>=1600) 32 else if(noise>=800) 25 else 18
        for(frame in frames.drop(1).take(5)){
            if(ref==null) break
            if(exifOrientation(frame.file)!=orientation)continue
            val other=sample(frame.file) ?: continue
            if(other.w!=refSample.w||other.h!=refSample.h)continue
            val g=gain(refSample,other)
            if(!frame.bracket && g !in .83f..1.20f)continue
            val shift=smartAlign(refSample.luma,other.luma,refSample.w,refSample.h,g)
            if(shift.error>18f)continue
            val decoder=BitmapRegionDecoder.newInstance(frame.file.absolutePath,false) ?: continue
            var keep=false
            try {
                if(decoder.width!=w||decoder.height!=h)continue
                val refined=refine(ref,decoder,refSample,shift,g)
                if(refined.error>22f||abs(refined.dx)>w/25||abs(refined.dy)>h/25)continue
                candidates.add(Candidate(decoder,refined.dx,refined.dy,g,frame.bracket));keep=true
            } finally { if(!keep)decoder.recycle() }
        }
        val accepted=LongArray(candidates.size)
        var hdrPixels=0L
        val stripeHeight=128
        if(candidates.isNotEmpty()) for(y in 0 until h step stripeHeight){
            val rows=minOf(stripeHeight,h-y)
            val pixels=IntArray(w*rows);image.getPixels(pixels,0,w,0,y,w,rows)
            val stripes=candidates.map { c ->
                val top=(y+c.dy).coerceIn(0,h);val end=(y+rows+c.dy).coerceIn(0,h)
                val data=if(end>top)decode(c.decoder,Rect(0,top,w,end))else IntArray(0)
                val blocks=(w+7)/8
                val stable=BooleanArray(blocks*((rows+7)/8))
                for(by in 0 until rows step 8)for(bx in 0 until w step 8){
                    var error=0;var samples=0
                    for(yy in by until minOf(rows,by+8) step 2)for(xx in bx until minOf(w,bx+8) step 2){
                        val sx=xx+c.dx;val sy=y+yy+c.dy-top
                        if(sx !in 0 until w||sy !in 0 until end-top)continue
                        val a=smartLuma(pixels[yy*w+xx])
                        val b=(smartLuma(data[sy*w+sx])*c.gain).roundToInt().coerceIn(0,255)
                        error+=abs(a-b);samples++
                    }
                    stable[(by/8)*blocks+bx/8]=samples>0 && error<=samples*(if(c.bracket) 32 else threshold*3/4)
                }
                Stripe(c,top,data,end-top,stable)
            }
            for(yy in 0 until rows)for(x in 0 until w){
                val i=yy*w+x;val center=pixels[i]
                val detailWeight=referenceWeight(center,pixels[if(x+1<w)i+1 else i],
                    pixels[if(yy+1<rows)i+w else i],noise)
                var r=red(center)*detailWeight;var g=green(center)*detailWeight;var b=blue(center)*detailWeight;var n=detailWeight
                for(j in stripes.indices){
                    val stripe=stripes[j];val c=stripe.candidate
                    if(c.bracket||!stripe.stable[(yy/8)*((w+7)/8)+x/8])continue
                    val xx=x+c.dx;val sy=y+yy+c.dy-stripe.top
                    if(xx !in 0 until w || sy !in 0 until stripe.rows)continue
                    val p=normalize(stripe.pixels[sy*w+xx],c.gain)
                    if(smartAccept(center,p,if(detailWeight>2) threshold*3/4 else threshold)){
                        r+=red(p)*2;g+=green(p)*2;b+=blue(p)*2;n+=2;accepted[j]++
                    }
                }
                var fused=rgb(r/n,g/n,b/n)
                for(j in stripes.indices){
                    val stripe=stripes[j];val c=stripe.candidate
                    if(!c.bracket||!stripe.stable[(yy/8)*((w+7)/8)+x/8])continue
                    val xx=x+c.dx;val sy=y+yy+c.dy-stripe.top
                    if(xx !in 0 until w || sy !in 0 until stripe.rows)continue
                    val hdr=smartHdrPixel(fused,stripe.pixels[sy*w+xx],c.gain)
                    if(hdr!=fused){fused=hdr;accepted[j]++;hdrPixels++}
                }
                pixels[i]=fused
            }
            image.setPixels(pixels,0,w,0,y,w,rows)
        }
        val used=1+candidates.indices.count { accepted[it]>(if(candidates[it].bracket) count/500 else count/10) }
        val profile=refSample.profile ?: return null
        // Rear portraits also receive detail protection; front opt-out remains respected.
        val masks=if(selfie.enabled || !selfie.frontCamera) detectSelfieMasks(original) else emptyList()
        val effectiveIso=if(used>=3) (noise*.8f).toInt() else noise
        var top=IntArray(w);var mid=IntArray(w);var bottom=IntArray(w)
        val row=IntArray(w);val neighbors=IntArray(8)
        image.getPixels(mid,0,w,0,0,w,1);mid.copyInto(top)
        for(y in 0 until h){
            if(y+1<h)image.getPixels(bottom,0,w,0,y+1,w,1)else mid.copyInto(bottom)
            for(x in 0 until w){
                val l=(x-1).coerceAtLeast(0);val r=(x+1).coerceAtMost(w-1)
                neighbors[0]=top[l];neighbors[1]=top[x];neighbors[2]=top[r];neighbors[3]=mid[l]
                neighbors[4]=mid[r];neighbors[5]=bottom[l];neighbors[6]=bottom[x];neighbors[7]=bottom[r]
                var weight=0f
                for(mask in masks) weight=maxOf(weight,mask.weight(x.toFloat()/w,y.toFloat()/h))
                val beauty=if(selfie.enabled) weight*selfie.beauty.coerceIn(0,100)/100f else 0f
                val clean=smartCleanPixel(mid[x],neighbors,effectiveIso,0f,beauty,weight,profile.light)
                val color=adaptiveColorPixel(clean,profile,weight)
                row[x]=if(selfie.enabled) selfieTonePixel(color,weight) else color
            }
            image.setPixels(row,0,w,0,y,w,1)
            val old=top;top=mid;mid=bottom;bottom=old
        }
        val file=File.createTempFile("aka-computed-", ".jpg",context.cacheDir)
        temp=file
        check(file.outputStream().use{image.compress(Bitmap.CompressFormat.JPEG,98,it)})
        copyExif(original,file)
        temp=null
        return ComputedPhoto(file,w,h,used,hdrPixels>count/500)
    } catch(_:Exception){return null}
    catch(_:OutOfMemoryError){return null}
    finally{
        output?.recycle();reference?.recycle()
        candidates.forEach{it.decoder.recycle()};temp?.delete()
    }
}


// Fast single-frame path: use four cardinal neighbors with a conservative edge
// gate. No downsampling of output, no per-pixel allocations or synthetic detail.
// Preserve strong edges and use an integer-weighted chroma and luma average.
internal fun fastCleanPixel(center:Int,left:Int,right:Int,above:Int,below:Int,iso:Int):Int {
    val y=smartLuma(center);val r=red(center);val g=green(center);val b=blue(center)
    val gate=if(iso>=2000) 27 else if(iso>=800) 18 else 10
    val gradient=maxOf(abs(smartLuma(left)-smartLuma(right)),abs(smartLuma(above)-smartLuma(below)))
    if(gradient>gate*2) {
        // Only low-ISO moderate edges receive a bounded detail boost.
        if(iso<400 && gradient<48) {
            val average=(smartLuma(left)+smartLuma(right)+smartLuma(above)+smartLuma(below))/4
            val delta=((y-average)/8).coerceIn(-3,3)
            return rgb(r+delta,g+delta,b+delta)
        }
        return center
    }
    val base=if(iso>=1600) 3 else 4
    var rr=r*base;var gg=g*base;var bb=b*base;var weight=base
    // Inline loop over scalar neighbors to avoid allocating a new array for every pixel.
    for(i in 0..3) {
        val p=when(i){0->left;1->right;2->above;else->below}
        if(abs(smartLuma(p)-y)>gate) continue
        if(maxOf(abs(red(p)-r),abs(green(p)-g),abs(blue(p)-b))>gate*2+8)continue
        rr+=red(p);gg+=green(p);bb+=blue(p);weight++
    }
    val ar=rr/weight;val ag=gg/weight;val ab=bb/weight
    val ay=(77*ar+150*ag+29*ab) ushr 8
    val correction=(y-ay)*(if(iso>=1600) 2 else 3)/4
    return rgb(ar+correction,ag+correction,ab+correction)
}

// Time limit is cooperative between rows; platform decode/encode may take longer.
// A missed budget returns the untouched original rather than partial output.
internal fun renderFastPhoto(context:Context,original:File,selfie:SelfieOptions,night:Boolean=false):File? {
    val deadline=android.os.SystemClock.elapsedRealtime()+3500L
    var output:Bitmap?=null
    var temp:File?=null
    try {
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(original.absolutePath,bounds)
        val w=bounds.outWidth;val h=bounds.outHeight
        val rt=Runtime.getRuntime()
        val available=rt.maxMemory()-(rt.totalMemory()-rt.freeMemory())
        if(w<3||h<3||w.toLong()*h*4+16L*1024*1024>available*2/3)return null
        val noise=iso(original)
        val profile=sample(original,noise,night)?.profile ?: return null
        val masks=if(selfie.enabled || (!selfie.frontCamera && profile.light!=SceneLight.DAYLIGHT)) detectSelfieMasks(original) else emptyList()
        val grade=FastSceneColor(profile)
        val image=BitmapFactory.decodeFile(original.absolutePath,BitmapFactory.Options().apply{
            inMutable=true;inPreferredConfig=Bitmap.Config.ARGB_8888
        }) ?: return null
        output=image
        var top=IntArray(w);var mid=IntArray(w);var bottom=IntArray(w)
        val row=IntArray(w)
        image.getPixels(mid,0,w,0,0,w,1);mid.copyInto(top)
        for(y in 0 until h) {
            if(y%16==0 && android.os.SystemClock.elapsedRealtime()>deadline)return null
            if(y+1<h)image.getPixels(bottom,0,w,0,y+1,w,1)else mid.copyInto(bottom)
            val fy=y.toFloat()/h
            val activeMasks=masks.filter{abs(fy-it.y)<it.ry}
            for(x in 0 until w) {
                val center=mid[x]
                val cleaned=fastCleanPixel(center,mid[(x-1).coerceAtLeast(0)],mid[(x+1).coerceAtMost(w-1)],top[x],bottom[x],noise)
                var face=0f
                if(activeMasks.isNotEmpty()) {
                    val fx=x.toFloat()/w
                    for(mask in activeMasks) if(abs(fx-mask.x)<mask.rx) face=maxOf(face,mask.weight(fx,fy))
                }
                // Keep adjustable beauty in the fast path; small edge-gated luma change only.
                val beauty=if(selfie.enabled && face>0f && selfie.beauty>0) {
                    val y0=smartLuma(center);val y1=smartLuma(cleaned)
                    val blend=((y1-y0)*face*selfie.beauty.coerceIn(0,100)/100f).roundToInt()
                    rgb(red(cleaned)+blend,green(cleaned)+blend,blue(cleaned)+blend)
                } else cleaned
                row[x]=grade.pixel(beauty,(face*256).roundToInt())
            }
            image.setPixels(row,0,w,0,y,w,1)
            val old=top;top=mid;mid=bottom;bottom=old
        }
        if(android.os.SystemClock.elapsedRealtime()>deadline)return null
        val file=File.createTempFile("aka-fast-", ".jpg",context.cacheDir)
        temp=file
        check(file.outputStream().use{image.compress(Bitmap.CompressFormat.JPEG,98,it)})
        copyExif(original,file)
        temp=null
        return file
    } catch(_:Exception){return null}
    catch(_:OutOfMemoryError){return null}
    finally { output?.recycle();temp?.delete() }
}

internal fun saveComputationalPhoto(context:Context,frames:List<NightFrame>, name:String,night:Boolean,selfie:SelfieOptions=SelfieOptions()):ComputedSave {
    require(frames.isNotEmpty())
    val rendered=renderComputationalPhoto(context,frames,night,selfie)
    val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    val source=rendered?.file ?: frames.first().file
    BitmapFactory.decodeFile(source.absolutePath,bounds)
    val uri=saveQualityPhoto(context,name,false,existing=source,selfie=selfie)
    return ComputedSave(uri,bounds.outWidth,bounds.outHeight,rendered?.used ?: 1,rendered?.hdr ?: false,rendered!=null)
}

