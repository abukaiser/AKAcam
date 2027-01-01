package com.abukaiser.akacam

import kotlin.math.roundToInt

internal enum class CropRatio(val label: String, val ratio: Double?) {
    ORIGINAL("Original",null), SQUARE("1:1",1.0), LANDSCAPE("4:3",4.0/3), PORTRAIT("3:4",3.0/4),
    WIDE("16:9",16.0/9), STORY("9:16",9.0/16)
}

internal data class CropBounds(val x:Int,val y:Int,val width:Int,val height:Int)

internal fun centerCrop(width:Int,height:Int,ratio:Double?):CropBounds {
    require(width>0 && height>0)
    if (ratio == null) return CropBounds(0,0,width,height)
    require(ratio.isFinite() && ratio>0)
    val w = if(width.toDouble()/height>ratio) (height*ratio).roundToInt().coerceIn(1,width) else width
    val h = if(width.toDouble()/height<ratio) (width/ratio).roundToInt().coerceIn(1,height) else height
    return CropBounds((width-w)/2,(height-h)/2,w,h)
}

internal data class TrimWindow(val startMs:Long,val endMs:Long) {
    val lengthMs:Long get() = endMs-startMs
}
internal fun validTrim(durationMs:Long, startMs:Long, endMs:Long):TrimWindow {
    require(durationMs>0)
    val minimum = minOf(250L,durationMs)
    val start = startMs.coerceIn(0,durationMs-minimum)
    return TrimWindow(start,endMs.coerceIn(start+minimum,durationMs))
}

internal fun positionedCrop(width:Int,height:Int,ratio:Double?,x:Float,y:Float):CropBounds {
    val center=centerCrop(width,height,ratio)
    return center.copy(x=((width-center.width)*(x.coerceIn(-1f,1f)+1f)/2).roundToInt(),
        y=((height-center.height)*(y.coerceIn(-1f,1f)+1f)/2).roundToInt())
}

// Null means retain source size. Even height respects common encoder alignment.
internal fun limitedVideoHeight(width:Int,height:Int,maxEdge:Int):Int? {
    if(width<=0 || height<=0 || maxEdge<=0 || maxOf(width,height)<=maxEdge) return null
    val target=(height.toDouble()*maxEdge/maxOf(width,height)).toInt().coerceAtLeast(2)
    return (target/2*2).coerceAtLeast(2)
}
