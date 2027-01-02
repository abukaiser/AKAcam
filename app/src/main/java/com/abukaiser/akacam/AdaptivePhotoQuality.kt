package com.abukaiser.akacam

import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class SceneLight { DAYLIGHT, INDOOR, LOW_LIGHT }
internal data class SceneProfile(val light:SceneLight,val black:Int,val median:Int,val white:Int,
    val tintR:Float,val tintG:Float,val tintB:Float,val shadow:Float,val contrast:Float,val vibrance:Float) {
    val tone:IntArray=IntArray(256){ y ->
        val t=y/255f
        // Smooth monotonic curve, with fixed black/white endpoints.
        (y+shadow*y*(1-t)*(1-t)+contrast*(y-128)*4*t*(1-t)).roundToInt().coerceIn(0,255)
    }
}

private fun chR(p:Int)=(p ushr 16) and 255
private fun chG(p:Int)=(p ushr 8) and 255
private fun chB(p:Int)=p and 255
private fun pack(r:Float,g:Float,b:Float):Int {
    return (0xff shl 24) or (r.roundToInt().coerceIn(0,255) shl 16) or
        (g.roundToInt().coerceIn(0,255) shl 8) or b.roundToInt().coerceIn(0,255)
}
internal fun analyzeScene(pixels:IntArray,w:Int,h:Int,iso:Int,night:Boolean=false):SceneProfile {
    require(w>0 && h>0 && pixels.size==w*h)
    val hist=IntArray(256)
    val counts=IntArray(9);val r=FloatArray(9);val g=FloatArray(9);val b=FloatArray(9)
    for(y in 0 until h)for(x in 0 until w){
        val p=pixels[y*w+x];val l=smartLuma(p);hist[l]++
        val rr=chR(p);val gg=chG(p);val bb=chB(p)
        val spread=maxOf(rr,gg,bb)-minOf(rr,gg,bb)
        // Bright near-neutral areas only; don't treat saturated scenery as white.
        if(l in 105..230 && spread<=24){
            val t=(y*3/h)*3+x*3/w
            counts[t]++;r[t]+=rr-l;g[t]+=gg-l;b[t]+=bb-l
        }
    }
    fun quantile(q:Float):Int {
        val target=(pixels.size*q).roundToInt().coerceIn(1,pixels.size)
        var n=0
        for(i in 0..255){n+=hist[i];if(n>=target)return i}
        return 255
    }
    val p10=quantile(.10f);val p50=quantile(.50f);val p90=quantile(.90f)
    val light=when{
        night || p50<65 || (iso>=1600 && p50<125)->SceneLight.LOW_LIGHT
        iso>=400 || p50<115 ->SceneLight.INDOOR
        else->SceneLight.DAYLIGHT
    }
    // Require spatial agreement: one colored object must not set the white balance.
    val eligible=counts.indices.filter { counts[it]>=maxOf(5,pixels.size/180) }
    fun correction(a:FloatArray):Float {
        if(eligible.size<3 || counts.sum()<pixels.size/12)return 0f
        val values=eligible.map{a[it]/counts[it]}.sorted()
        val middle=values[values.size/2]
        if(abs(middle)<2f || values.count{abs(it-middle)<=5f}<((values.size*2+2)/3))return 0f
        return (-middle*.45f).coerceIn(-5f,5f)
    }
    val shadow=when(light){
        SceneLight.DAYLIGHT->if(p10<55 && p90>175) .32f else .06f
        SceneLight.INDOOR->if(p50<115) .38f else if(p10<65 && p90>175) .32f else .14f
        SceneLight.LOW_LIGHT->if(night) ((95-p50)/95f).coerceIn(.08f,.48f) else .36f
    }
    val range=p90-p10
    val contrast=when(light){
        SceneLight.DAYLIGHT->if(range<145 && p10>45) .08f else .015f
        SceneLight.INDOOR->if(range<130 && p10>35) .06f else .01f
        SceneLight.LOW_LIGHT->.018f
    }
    val vibrance=when(light){
        SceneLight.DAYLIGHT->.11f
        SceneLight.INDOOR->.085f
        SceneLight.LOW_LIGHT->.035f
    }
    return SceneProfile(light,p10,p50,p90,correction(r),correction(g),correction(b),shadow,contrast,vibrance)
}

// White balance and vibrance are restrained near neutral, saturated or clipped pixels;
// face masks dial back color enhancement rather than applying a synthetic skin color.
internal fun adaptiveColorPixel(p:Int,profile:SceneProfile,face:Float=0f):Int {
    val y=smartLuma(p)
    if(y<=5||y>=250)return p
    val r=chR(p);val g=chG(p);val b=chB(p)
    val chroma=maxOf(r,g,b)-minOf(r,g,b)
    val f=face.coerceIn(0f,1f)
    val headroom=minOf(r,g,b,255-r,255-g,255-b).coerceAtLeast(0)
    val tintWeight=(minOf(y,255-y)/55f).coerceIn(0f,1f)*(headroom/12f).coerceIn(0f,1f)
    val vibrance=profile.vibrance*(chroma/22f).coerceIn(0f,1f)*(1f-chroma/180f).coerceIn(0f,1f)*
        (1f-.65f*f)*(headroom/26f).coerceIn(0f,1f)
    val delta=(profile.tone[y]-y).toFloat().coerceIn(-headroom*.8f,headroom*.8f)
    return pack(r+delta+(r-y)*vibrance+profile.tintR*tintWeight,
        g+delta+(g-y)*vibrance+profile.tintG*tintWeight,
        b+delta+(b-y)*vibrance+profile.tintB*tintWeight)
}

// Strong local gradients use a higher reference weight to avoid temporal texture blur.
internal fun referenceWeight(center:Int,right:Int,below:Int,iso:Int):Int {
    val v=smartLuma(center)
    val gradient=maxOf(abs(v-smartLuma(right)),abs(v-smartLuma(below)))
    val threshold=if(iso>=1600) 36 else if(iso>=800) 28 else 19
    return if(gradient>=threshold) 6 else 2
}


// Integer tables built once per capture, rather than repeated floating-point
// curve/chroma calculations for every full-resolution pixel.
internal class FastSceneColor(private val profile:SceneProfile) {
    private val tone=IntArray(256){profile.tone[it]-it}
    private val warmth=IntArray(256){y->(minOf(y,255-y)*256/55).coerceIn(0,256)}
    private val vib=IntArray(256){c->
        (profile.vibrance*256f*(c/22f).coerceIn(0f,1f)*(1f-c/180f).coerceIn(0f,1f)).roundToInt()
    }
    private val faceLift=IntArray(256){y->
        val t=y/255f
        (.72f*y*(1-t)*(1-t)).roundToInt()
    }
    private val tintR=(profile.tintR*256).roundToInt()
    private val tintG=(profile.tintG*256).roundToInt()
    private val tintB=(profile.tintB*256).roundToInt()

    fun pixel(p:Int,face:Int=0):Int {
        val r=chR(p);val g=chG(p);val b=chB(p)
        val y=(77*r+150*g+29*b) ushr 8
        if(y<=5||y>=250)return p
        val hi=maxOf(r,g,b);val lo=minOf(r,g,b)
        val f=face.coerceIn(0,256)
        val chroma=hi-lo
        val upper=255-hi
        val head=minOf(lo,upper)
        val tint=warmth[y]*minOf(256,head*256/12) ushr 8
        val v=(vib[chroma]*(256-166*f/256) ushr 8)*minOf(256,head*256/26) ushr 8
        val delta=tone[y].coerceIn(-lo*4/5,upper*4/5)
        val local=(faceLift[y]*f ushr 8).coerceAtMost((upper-delta).coerceAtLeast(0)*3/4)
        val d=delta+local
        fun channel(c:Int,t:Int)= (c+d+((c-y)*v shr 8)+(t*tint shr 16)).coerceIn(0,255)
        return (0xff shl 24) or (channel(r,tintR) shl 16) or (channel(g,tintG) shl 8) or channel(b,tintB)
    }
}
