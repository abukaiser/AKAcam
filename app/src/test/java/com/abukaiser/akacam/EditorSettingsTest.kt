package com.abukaiser.akacam
import org.junit.Assert.assertEquals
import org.junit.Test

class EditorSettingsTest {
    @Test fun cropsCenteredAndNeverUpscales() {
        assertEquals(CropBounds(1000,0,2000,2000),centerCrop(4000,2000,1.0))
        assertEquals(CropBounds(0,1500,2000,1000),centerCrop(2000,4000,2.0))
        assertEquals(CropBounds(0,0,2000,4000),centerCrop(2000,4000,null))
    }
    @Test fun validatesTrimWindow() {
        assertEquals(TrimWindow(1000,3000),validTrim(5000,1000,3000))
        assertEquals(TrimWindow(4750,5000),validTrim(5000,6000,7000))
        assertEquals(TrimWindow(2000,2250),validTrim(5000,2000,1000))
        assertEquals(TrimWindow(0,100),validTrim(100,80,0))
    }
}
