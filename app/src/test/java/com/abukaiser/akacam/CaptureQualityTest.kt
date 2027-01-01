package com.abukaiser.akacam

import org.junit.Assert.*
import org.junit.Test

class CaptureQualityTest {
    @Test fun toneLiftsShadowsWithoutClippingAnchors() {
        val curve = nightTone(30)
        assertEquals(0,curve.first())
        assertEquals(255,curve.last())
        assertTrue(curve[32] > 32)
        assertTrue((1 until curve.size).all { curve[it-1] <= curve[it] })
        assertEquals(80,nightTone(200)[80])
    }
    @Test fun strongEdgesAreNotAveragedIntoDarkPixels() {
        val dark = 0xff202020.toInt()
        val white = 0xffffffff.toInt()
        val tone = IntArray(256) { it }
        assertEquals(dark,nightPixel(dark,white,white,white,white,tone))
    }
    @Test fun similarShadowNeighborsReduceNoise() {
        val pixel = 0xff202020.toInt()
        val nearby = 0xff282828.toInt()
        val output = nightPixel(pixel,nearby,nearby,nearby,nearby,IntArray(256) { it })
        assertTrue(luma(output) > luma(pixel))
        assertTrue(luma(output) < luma(nearby))
    }
}
