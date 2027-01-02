package com.abukaiser.akacam

import org.junit.Assert.*
import org.junit.Test

class SelfieEngineTest {
    @Test fun mirrorIsReversibleAndPreservesRotatedOrientation() {
        for(o in 1..8) assertEquals(o,mirrorSelfieOrientation(mirrorSelfieOrientation(o)))
        assertEquals(5,mirrorSelfieOrientation(6))
        assertEquals(7,mirrorSelfieOrientation(8))
    }
    @Test fun rawMaskFollowsRotatedJpeg() {
        val m=rawFaceMask(FaceMask(.2f,.3f,.12f,.18f),6)
        assertEquals(.3f,m.x,.001f)
        assertEquals(.8f,m.y,.001f)
        assertEquals(.18f,m.rx,.001f)
        assertEquals(.12f,m.ry,.001f)
        assertEquals(1f,m.weight(m.x,m.y),.001f)
        assertEquals(0f,m.weight(0f,0f),.001f)
    }
    @Test fun tonePreservesEndpointsAndOnlyChangesMaskedPixels() {
        assertEquals(0xff000000.toInt(),selfieTonePixel(0xff000000.toInt(),1f))
        assertEquals(0xffffffff.toInt(),selfieTonePixel(0xffffffff.toInt(),1f))
        val dark=0xff45495a.toInt()
        assertEquals(dark,selfieTonePixel(dark,0f))
        assertTrue(smartLuma(selfieTonePixel(dark,1f))>smartLuma(dark))
    }
    @Test fun beautyDoesNotBlurStrongEdges() {
        val dark=0xff202020.toInt()
        val neighbors=IntArray(8){if(it<4) 0xffeeeeee.toInt() else dark}
        assertEquals(smartCleanPixel(dark,neighbors,800,0f),smartCleanPixel(dark,neighbors,800,0f,1f))
    }
}
