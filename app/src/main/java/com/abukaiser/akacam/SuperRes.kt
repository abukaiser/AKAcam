package com.abukaiser.akacam

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.activity.ComponentActivity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.*

internal data class SrResult(val uri: android.net.Uri,val used:Int,val width:Int,val height:Int,val sourceWidth:Int,val sourceHeight:Int)

internal fun srSize(w:Int,h:Int,mp:Int): Pair<Int,Int> {
    require(w>0 && h>0 && mp in listOf(25,50,100))
    val scale=sqrt(mp*1_000_000.0/(w.toDouble()*h))
    return ((w*scale/2).roundToInt()*2).coerceAtLeast(2) to ((h*scale/2).roundToInt()*2).coerceAtLeast(2)
}

private class SrFrame(val file:File,val w:Int,val h:Int,val thumb:IntArray,val tw:Int,val th:Int): AutoCloseable {
    val input=RandomAccessFile(file,"r")
    var dx=0f;var dy=0f;var gain=1f
    private var start=-1;private var lines=0
    private var pixels=IntArray(0)
    private var bytes=ByteArray(0)
    fun strip(first:Int,last:Int) {
        val a=first.coerceIn(0,h-1);val b=last.coerceIn(a,h-1)
        if(start>=0 && a>=start && b<start+lines) return
        start=a; lines=min(h-a,max(32,b-a+1))
        val n=w*lines
        if(pixels.size<n) {pixels=IntArray(n);bytes=ByteArray(n*4)}
        input.seek(a.toLong()*w*4);input.readFully(bytes,0,n*4)
        ByteBuffer.wrap(bytes,0,n*4).asIntBuffer().get(pixels,0,n)
    }
    fun pixel(x:Int,y:Int):Int = pixels[(y.coerceIn(0,h-1)-start)*w+x.coerceIn(0,w-1)]
    fun patch(x:Int,y:Int,size:Int):IntArray {
        strip(y,y+size-1)
        return IntArray(size*size){i->luma(pixel(x+i%size,y+i/size))}
    }
    override fun close(){try{input.close()}finally{file.delete()}}
}

private fun decodeSr(activity:ComponentActivity,input:File,edge:Int):SrFrame {
    val bitmap=ImageDecoder.decodeBitmap(ImageDecoder.createSource(input)){d,info,_->
        d.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
        val scale=min(1.0,edge.toDouble()/max(info.size.width,info.size.height))
        d.setTargetSize((info.size.width*scale).roundToInt().coerceAtLeast(1),(info.size.height*scale).roundToInt().coerceAtLeast(1))
    }
    var raw:File?=null
    try {
        val w=bitmap.width;val h=bitmap.height
        check(w>=64 && h>=64)
        check(activity.cacheDir.usableSpace>w.toLong()*h*4+100_000_000L){"Insufficient scratch storage"}
        val tw=max(16,w*240/max(w,h));val th=max(16,h*240/max(w,h))
        val small=Bitmap.createScaledBitmap(bitmap,tw,th,true)
        val thumb=IntArray(tw*th)
        try {small.getPixels(thumb,0,tw,0,0,tw,th);for(i in thumb.indices)thumb[i]=luma(thumb[i])}
        finally {if(small!==bitmap)small.recycle()}
        val out=File.createTempFile("aka_sr_",".rgb",activity.cacheDir);raw=out
        val pixels=IntArray(w*16);val bytes=ByteBuffer.allocate(w*16*4)
        out.outputStream().buffered().use { stream->
            for(y in 0 until h step 16){
                val n=min(16,h-y)
                bitmap.getPixels(pixels,0,w,0,y,w,n)
                bytes.asIntBuffer().put(pixels,0,w*n)
                stream.write(bytes.array(),0,w*n*4)
            }
        }
        return SrFrame(out,w,h,thumb,tw,th).also{raw=null}
    } finally {bitmap.recycle();raw?.delete()}
}

private data class SrPatch(val a:IntArray,val b:IntArray,val size:Int,val side:Int,val margin:Int)

private fun registerSr(ref:SrFrame,c:SrFrame):Boolean {
    if(ref.w!=c.w || ref.h!=c.h) return false
    c.gain=nightExposureGain(ref.thumb,c.thumb).coerceIn(.85f,1.18f)
    val normalized=IntArray(c.thumb.size){(c.thumb[it]*c.gain).roundToInt().coerceIn(0,255)}
    val coarse=nightAlignment(ref.thumb,normalized,ref.tw,ref.th)
    if(coarse.error>.53f || abs(coarse.x)>7 || abs(coarse.y)>7)return false
    val dx=(coarse.x.toFloat()*ref.w/ref.tw).roundToInt();val dy=(coarse.y.toFloat()*ref.h/ref.th).roundToInt()
    val radius=(max(ref.w.toFloat()/ref.tw,ref.h.toFloat()/ref.th)*.8f).roundToInt().coerceIn(4,18)
    val size=32;val margin=radius+2;val side=size+2*margin
    val patches=ArrayList<SrPatch>()
    for(fy in listOf(.25f,.5f,.75f))for(fx in listOf(.25f,.5f,.75f)){
        val x=(ref.w*fx).toInt()-size/2;val y=(ref.h*fy).toInt()-size/2
        if(x+dx-margin<0 || y+dy-margin<0 || x+dx-margin+side>ref.w || y+dy-margin+side>ref.h)continue
        val a=ref.patch(x,y,size)
        var texture=0
        for(j in 1 until size-1)for(i in 1 until size-1)texture+=abs(a[j*size+i+1]-a[j*size+i-1])+abs(a[(j+1)*size+i]-a[(j-1)*size+i])
        if(texture<size*size*4)continue
        patches+=SrPatch(a,c.patch(x+dx-margin,y+dy-margin,side),size,side,margin)
    }
    if(patches.size<2)return false
    fun score(sx:Float,sy:Float):Float {
        val ix=floor(sx).toInt();val iy=floor(sy).toInt();val tx=sx-ix;val ty=sy-iy
        var sum=0f;var count=0
        for(p in patches)for(y in 1 until p.size-1 step 3)for(x in 1 until p.size-1 step 3){
            val i=(y+p.margin+iy)*p.side+x+p.margin+ix
            val v=(p.b[i]*(1-tx)+p.b[i+1]*tx)*(1-ty)+(p.b[i+p.side]*(1-tx)+p.b[i+p.side+1]*tx)*ty
            sum+=min(45f,abs(p.a[y*p.size+x]-v*c.gain));count++
        }
        return sum/count
    }
    var bx=0f;var by=0f;var best=score(0f,0f)
    for(y in -radius..radius)for(x in -radius..radius){
        val e=score(x.toFloat(),y.toFloat())
        if(e<best){best=e;bx=x.toFloat();by=y.toFloat()}
    }
    for(step in listOf(.5f,.25f)){
        val ox=bx;val oy=by
        for(y in -1..1)for(x in -1..1){
            val xx=(ox+x*step).coerceIn(-radius.toFloat(),radius.toFloat());val yy=(oy+y*step).coerceIn(-radius.toFloat(),radius.toFloat())
            val e=score(xx,yy)
            if(e<best){best=e;bx=xx;by=yy}
        }
    }
    if(best>21f)return false
    c.dx=dx+bx;c.dy=dy+by
    return true
}

private fun channel(p:Int,s:Int)=(p shr s) and 255
private fun sample(f:SrFrame,x:Int,y:Int,wx:Float,wy:Float):Int {
    val a=f.pixel(x,y);val b=f.pixel(x+1,y);val c=f.pixel(x,y+1);val d=f.pixel(x+1,y+1)
    val wa=(1-wx)*(1-wy);val wb=wx*(1-wy);val wc=(1-wx)*wy;val wd=wx*wy
    fun ch(s:Int)=(channel(a,s)*wa+channel(b,s)*wb+channel(c,s)*wc+channel(d,s)*wd).roundToInt().coerceIn(0,255)
    return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}

// Phase-aware kernel: favor real samples closer to each reconstructed coordinate.
// Reject motion locally; no generative or synthetic texture is added.
private fun phase(t:Float):Float {val a=t*t;val b=(1-t)*(1-t);return a/(a+b)}
private class SrAxis(val f:SrFrame,val w:Int,val h:Int){
    val xs=IntArray(w);val fx=FloatArray(w);val weights=FloatArray(w)
    init{for(i in 0 until w){
        val x=((i+.5f)*f.w/w-.5f+f.dx).coerceIn(0f,f.w-1f)
        xs[i]=floor(x).toInt();val t=x-xs[i];fx[i]=phase(t);weights[i]=1f-.85f*min(t,1-t)
    }}
}

internal suspend fun processSuperResolution(activity:ComponentActivity,frames:List<NightFrame>,name:String,mp:Int,progress:(Int)->Unit):SrResult {
    require(frames.size>=2)
    val context=currentCoroutineContext()
    val memory=activity.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val edge=when {memory.isLowRamDevice || memory.memoryClass<128->1920;memory.memoryClass<192->3000;else->4096}
    val accepted=ArrayList<SrFrame>()
    try {
        val ref=decodeSr(activity,frames.first().file,edge);accepted+=ref
        for(frame in frames.drop(1)){
            context.ensureActive()
            val c=try{decodeSr(activity,frame.file,edge)}catch(e:Exception){continue}
            var keep=false
            try{keep=registerSr(ref,c);if(keep)accepted+=c}finally{if(!keep)c.close()}
        }
        check(accepted.size>=2){"Not enough aligned images"}
        val (ow,oh)=srSize(ref.w,ref.h,mp)
        val axes=accepted.map{SrAxis(it,ow,oh)}
        val uri=persistNightFile(activity,name+"_COMPUTED_"+mp+"MP"){out->
            SrJpeg.write(out,ow,oh,95,1,SrJpeg.Rows { y,count,rgb->
                context.ensureActive()
                val sy=FloatArray(axes.size);val iy=IntArray(axes.size);val wy=FloatArray(axes.size);val yw=FloatArray(axes.size)
                for(a in axes){
                    val start=floor((y+.5f)*a.f.h/oh-.5f+a.f.dy).toInt()
                    val end=floor((y+count+.5f)*a.f.h/oh-.5f+a.f.dy).toInt()
                    a.f.strip(start,end+2)
                }
                for(row in 0 until count){
                    for(k in axes.indices){
                        val f=axes[k].f
                        sy[k]=((y+row+.5f)*f.h/oh-.5f+f.dy).coerceIn(0f,f.h-1f)
                        iy[k]=floor(sy[k]).toInt();val t=sy[k]-iy[k];wy[k]=phase(t);yw[k]=1f-.85f*min(t,1-t)
                    }
                    for(x in 0 until ow){
                        val a=axes[0];val p=sample(ref,a.xs[x],iy[0],a.fx[x],wy[0])
                        val baseY=luma(p);var total=a.weights[x]*yw[0]
                        var r=channel(p,16)*total;var g=channel(p,8)*total;var b=channel(p,0)*total
                        for(k in 1 until axes.size){
                            val ax=axes[k];val f=ax.f
                            // Do not use edge-clamped data from a shifted-out region.
                            val trueX=(x+.5f)*f.w/ow-.5f+f.dx
                            val trueY=(y+row+.5f)*f.h/oh-.5f+f.dy
                            if(trueX<0 || trueX>f.w-1 || trueY<0 || trueY>f.h-1)continue
                            val q=sample(f,ax.xs[x],iy[k],ax.fx[x],wy[k])
                            val qy=luma(q)*f.gain;val difference=abs(baseY-qy)
                            val tolerance=if(baseY<80)30f else 20f
                            if(difference>=tolerance || abs((channel(p,16)-baseY)-(channel(q,16)-luma(q))*f.gain)>32 || abs((channel(p,0)-baseY)-(channel(q,0)-luma(q))*f.gain)>32)continue
                            val weight=ax.weights[x]*yw[k]*(1-difference/tolerance)
                            total+=weight;r+=channel(q,16)*f.gain*weight;g+=channel(q,8)*f.gain*weight;b+=channel(q,0)*f.gain*weight
                        }
                        val rr=(r/total).roundToInt().coerceIn(0,255);val gg=(g/total).roundToInt().coerceIn(0,255);val bb=(b/total).roundToInt().coerceIn(0,255)
                        rgb[row*ow+x]=(rr shl 16) or (gg shl 8) or bb
                    }
                }
                if(y%160==0)progress(y*100/oh)
            })
        }
        return SrResult(uri,accepted.size,ow,oh,ref.w,ref.h)
    } finally {accepted.forEach{runCatching{it.close()}}}
}
