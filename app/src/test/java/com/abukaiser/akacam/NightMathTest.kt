package com.abukaiser.akacam

import org.junit.Assert.*
import org.junit.Test

class NightMathTest {
    @Test fun findsKnownTranslation() {
        val w=48;val h=40
        val reference=IntArray(w*h){i->(i*73+i/9*17+i/48*47)%220+10}
        val candidate=IntArray(w*h)
        for(y in 2 until h) for(x in 0 until w-2) candidate[(y-2)*w+x+2]=reference[y*w+x]
        val shift=nightAlignment(reference,candidate,w,h)
        assertEquals(2,shift.x);assertEquals(-2,shift.y)
    }
    @Test fun rejectsUnrelatedMotion() {
        val dark=0xff303030.toInt()
        assertNull(nightFusePixel(dark,dark,0xffdddddd.toInt(),1f,1,false))
    }
    @Test fun averageReducesSmallIntensityDeviation() {
        val base=0xff505050.toInt()
        val result=nightFusePixel(base,base,0xff606060.toInt(),1f,1,false)
        assertEquals(88,luma(requireNotNull(result)))
    }
    @Test fun toneAvoidsSevereShadowLiftAndPreservesOrder() {
        val tone=nightAdaptiveTone(38,245)
        assertEquals(0,tone[0]);assertTrue(tone[64]<=101)
        assertTrue((1 until tone.size).all{tone[it]>=tone[it-1]})
    }
}
