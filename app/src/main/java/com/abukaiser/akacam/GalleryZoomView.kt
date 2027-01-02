package com.abukaiser.akacam

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.ImageView
import kotlin.math.abs
import kotlin.math.min

/** Fit the photo at 1x; clamp translation to the actual image bounds at every zoom. */
internal class GalleryZoomView(context:Context):ImageView(context) {
    private var photo:Bitmap?=null
    private var zoom=1f
    private var fit=1f
    private var tx=0f
    private var ty=0f
    private var pinch=false
    var onToggleChrome:()->Unit={}
    var onBrowse:(Int)->Unit={}
    private val transform=Matrix()

    init {
        scaleType=ScaleType.MATRIX
        contentDescription="Photo preview. Double tap or pinch to zoom. Swipe to browse."
        isClickable=true
    }

    fun showPhoto(bitmap:Bitmap?) {
        if(photo===bitmap)return
        photo=bitmap
        setImageBitmap(bitmap)
        resetZoom()
    }

    private fun resetZoom() {
        zoom=1f
        val d=drawable ?: return
        if(width==0 || height==0 || d.intrinsicWidth<=0 || d.intrinsicHeight<=0)return
        fit=min(width.toFloat()/d.intrinsicWidth,height.toFloat()/d.intrinsicHeight)
        tx=(width-d.intrinsicWidth*fit)/2f
        ty=(height-d.intrinsicHeight*fit)/2f
        applyMatrix()
    }

    private fun applyMatrix() {
        val d=drawable ?: return
        val scale=fit*zoom
        val w=d.intrinsicWidth*scale
        val h=d.intrinsicHeight*scale
        tx=if(w<=width) (width-w)/2f else tx.coerceIn(width-w,0f)
        ty=if(h<=height) (height-h)/2f else ty.coerceIn(height-h,0f)
        transform.reset()
        transform.setScale(scale,scale)
        transform.postTranslate(tx,ty)
        imageMatrix=transform
    }

    private fun zoomAt(target:Float,x:Float,y:Float) {
        val next=target.coerceIn(1f,10f)
        val ratio=next/zoom
        tx=x-(x-tx)*ratio
        ty=y-(y-ty)*ratio
        zoom=next
        applyMatrix()
    }

    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        super.onSizeChanged(w,h,oldw,oldh)
        resetZoom()
    }

    private val scales=ScaleGestureDetector(context,object:ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector:ScaleGestureDetector):Boolean {
            pinch=true
            return true
        }
        override fun onScale(detector:ScaleGestureDetector):Boolean {
            zoomAt(zoom*detector.scaleFactor,detector.focusX,detector.focusY)
            return true
        }
    }).apply { isQuickScaleEnabled=false }

    private val gestures=GestureDetector(context,object:GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e:MotionEvent)=true
        override fun onDoubleTap(e:MotionEvent):Boolean {
            zoomAt(if(zoom>1.02f)1f else 2.5f,e.x,e.y)
            return true
        }
        override fun onSingleTapConfirmed(e:MotionEvent):Boolean {
            if(!pinch)performClick()
            return true
        }
        override fun onScroll(e1:MotionEvent?,e2:MotionEvent,distanceX:Float,distanceY:Float):Boolean {
            if(!scales.isInProgress && !pinch && zoom>1.02f) {
                tx-=distanceX;ty-=distanceY;applyMatrix()
            }
            return true
        }
        override fun onFling(e1:MotionEvent?,e2:MotionEvent,velocityX:Float,velocityY:Float):Boolean {
            if(e1==null || pinch || zoom>1.02f)return false
            val dx=e2.x-e1.x
            val dy=e2.y-e1.y
            if(abs(dx)>width*.13f && abs(dx)>abs(dy)*1.5f && abs(velocityX)>250f) {
                onBrowse(if(dx<0)1 else -1)
                return true
            }
            return false
        }
    })

    override fun onTouchEvent(event:MotionEvent):Boolean {
        if(event.actionMasked==MotionEvent.ACTION_DOWN) {
            pinch=false
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        if(event.pointerCount>1)pinch=true
        scales.onTouchEvent(event)
        gestures.onTouchEvent(event)
        if(event.actionMasked==MotionEvent.ACTION_UP || event.actionMasked==MotionEvent.ACTION_CANCEL) {
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    override fun performClick():Boolean {
        super.performClick()
        onToggleChrome()
        return true
    }
}
