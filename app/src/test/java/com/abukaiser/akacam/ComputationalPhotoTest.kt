package com.abukaiser.akacam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class ComputationalPhotoTest {
    @Test fun alignmentRecoversKnownTranslation(){
        val w=96; val h=80
        val a=IntArray(w*h){i -> ((i%w)*37+(i/w)*23+(i%w)*(i/w)*7)%233}
        val b=IntArray(w*h)
        for(y in 0 until h-2)for(x in 0 until w-3)b[(y+2)*w+x+3]=a[y*w+x]
        val result=smartAlign(a,b,w,h,1f,6)
        assertEquals(3,result.dx);assertEquals(2,result.dy)
        assertTrue(result.error<1f)
    }
    @Test fun motionGateRejectsStrongColorAndLumaChanges(){
        val gray=0xff808080.toInt()
        assertTrue(smartAccept(gray,0xff828184.toInt(),20))
        assertFalse(smartAccept(gray,0xffe02020.toInt(),20))
        assertFalse(smartAccept(gray,0xffc0c0c0.toInt(),20))
    }
    @Test fun naturalFlatFieldRetained(){
        val p=0xff888888.toInt()
        assertEquals(p,smartCleanPixel(p,IntArray(8){p},1600,0f))
    }
    @Test fun darkNoiseReducedWithoutLiftingBlack(){
        val p=0xff202020.toInt()
        val result=smartCleanPixel(p,IntArray(8){0xff282828.toInt()},2000,0f)
        assertTrue((result and 255) in 33..40)
        assertEquals(0xff000000.toInt(),smartCleanPixel(0xff000000.toInt(),IntArray(8){0xff000000.toInt()},2000,.5f))
    }
    @Test fun hdrLeavesMidtonesAndRollsHighlights(){
        val gray=0xff808080.toInt()
        assertEquals(gray,smartHdrPixel(gray,0xff404040.toInt(),2f))
        val highlight=smartHdrPixel(0xfffafafa.toInt(),0xff888888.toInt(),2f)
        assertTrue((highlight and 255) in 210..249)
    }
}
