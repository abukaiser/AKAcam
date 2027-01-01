package com.abukaiser.akacam

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

internal data class NightShift(val x: Int, val y: Int, val error: Float)

// Match edge gradients rather than raw brightness, so darker exposure brackets can align.
internal fun nightAlignment(reference: IntArray, candidate: IntArray, w: Int, h: Int): NightShift {
    if(w<16 || h<16 || reference.size!=w*h || candidate.size!=w*h) return NightShift(0,0,999f)
    val margin=min(10,min(w,h)/5)
    fun score(dx:Int,dy:Int): Float {
        var total=0f; var count=0
        for(y in margin+1 until h-margin-1 step 3) for(x in margin+1 until w-margin-1 step 3) {
            val a=y*w+x; val b=(y+dy)*w+x+dx
            val ax=reference[a+1]-reference[a-1]; val ay=reference[a+w]-reference[a-w]
            val bx=candidate[b+1]-candidate[b-1]; val by=candidate[b+w]-candidate[b-w]
            val strength=abs(ax)+abs(ay)+abs(bx)+abs(by)
            if(strength>=16) {
                total+=(abs(ax-bx)+abs(ay-by)).toFloat()/(strength+10)
                count++
            }
        }
        return if(count>=25) total/count else 999f
    }
    var best=NightShift(0,0,score(0,0))
    for(y in -margin..margin step 2) for(x in -margin..margin step 2) {
        val e=score(x,y)+.001f*(abs(x)+abs(y))
        if(e<best.error) best=NightShift(x,y,e)
    }
    val coarse=best
    for(y in (coarse.y-1).coerceAtLeast(-margin)..(coarse.y+1).coerceAtMost(margin))
        for(x in (coarse.x-1).coerceAtLeast(-margin)..(coarse.x+1).coerceAtMost(margin)) {
            val e=score(x,y)+.001f*(abs(x)+abs(y))
            if(e<best.error) best=NightShift(x,y,e)
        }
    return best
}

internal fun nightExposureGain(reference: IntArray, candidate: IntArray): Float {
    var a=0L; var b=0L; var n=0
    for(i in reference.indices step 3) {
        val r=reference[i];val c=candidate[i]
        if(r in 25..200 && c in 10..215) { a+=r;b+=c;n++ }
    }
    return if(n>20 && b>0) (a.toFloat()/b).coerceIn(.75f,2.25f) else 1f
}

internal fun nightAdaptiveTone(median: Int, highlight: Int): IntArray {
    val gamma = when { median<20 -> .91; median<55 -> .83; median<95 -> .91; else -> 1.0 }
    val black=if(median<35) 3 else 2
    return IntArray(256) { y ->
        val x=((y-black).coerceAtLeast(0)/(255.0-black)).coerceIn(0.0,1.0)
        var lift=(255*x.pow(gamma)).roundToInt().coerceAtMost((y*1.5+5).roundToInt())
        // Retain highlight separation and avoid pushing lamps/foreground into clipping.
        if(highlight>225 && lift>210) lift=210+((lift-210)*.91).roundToInt()
        lift.coerceIn(0,255)
    }
}

internal fun nightFusePixel(reference: Int, running: Int, candidate: Int, gain: Float, count: Int, bracket: Boolean): Int? {
    fun ch(p:Int,shift:Int)=(p shr shift) and 255
    val y=luma(reference);val cy=luma(candidate)
    val normalized=(cy*gain).roundToInt().coerceIn(0,255)
    val tolerance=if(y<75) 28 else 18
    val highlight=bracket && y>198 && cy<245 && normalized>=y-45
    if(!highlight && abs(normalized-y)>tolerance) return null
    // Reject color changes as well as luminance changes, reducing motion ghosts.
    val rDiff=abs((ch(reference,16)-y)-(ch(candidate,16)-cy)*gain)
    val bDiff=abs((ch(reference,0)-y)-(ch(candidate,0)-cy)*gain)
    if(!highlight && (rDiff>32 || bDiff>32)) return null
    fun blend(shift:Int):Int {
        val value=ch(candidate,shift)*gain
        val recovered=if(highlight && ch(reference,shift)>215)
            min(value, 218f+(ch(candidate,shift)/255f)*32f)
        else value
        return ((ch(running,shift)*count+recovered.coerceIn(0f,255f))/(count+1)).roundToInt().coerceIn(0,255)
    }
    return 0xff000000.toInt() or (blend(16) shl 16) or (blend(8) shl 8) or blend(0)
}

internal fun nightCleanPixel(center:Int,left:Int,right:Int,above:Int,below:Int,tone:IntArray):Int {
    val y=luma(center)
    var sumY=y*4; var sumR=(((center shr 16) and 255)-y)*4; var sumB=((center and 255)-y)*4
    var weight=4;var cWeight=4
    val threshold=if(y<72) 21 else 12
    for(i in 0..3) {
        val p=when(i){0->left;1->right;2->above;else->below}
        val py=luma(p); val diff=abs(py-y)
        if(diff<=threshold) {sumY+=py;weight++}
        if(diff<=threshold+9) {sumR+=((p shr 16) and 255)-py;sumB+=(p and 255)-py;cWeight++}
    }
    val smooth=sumY/weight
    val cleaned=if(y<80) (smooth*3+y)/4 else (smooth+y*2)/3
    val delta=y-smooth
    // Modest midtone edge contrast, never sharpen dark sensor noise.
    val sharp=if(y in 85..200 && abs(delta) in 4..13) delta/5 else 0
    val outY=(tone[(cleaned+sharp).coerceIn(0,255)]).coerceIn(0,255)
    val r=(outY+sumR/cWeight).coerceIn(0,255)
    val b=(outY+sumB/cWeight).coerceIn(0,255)
    val g=((256*outY-77*r-29*b)/150).coerceIn(0,255)
    return 0xff000000.toInt() or (r shl 16) or (g shl 8) or b
}
