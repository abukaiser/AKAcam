package com.abukaiser.akacam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoDetailTest {
    @Test fun flatColorIsPreserved() {
        val color = 0xff847a70.toInt()
        assertEquals(color, detailPixel(color, IntArray(8) { color }))
    }
    @Test fun strongEdgeIsPreserved() {
        val dark = 0xff202020.toInt()
        assertEquals(dark, detailPixel(dark, IntArray(8) { 0xffe0e0e0.toInt() }))
    }
    @Test fun smallNoiseIsReducedNotClipped() {
        val center = 0xff777777.toInt()
        val result = detailPixel(center, IntArray(8) { 0xff808080.toInt() }) and 255
        assertTrue(result in 120..127)
    }
}
