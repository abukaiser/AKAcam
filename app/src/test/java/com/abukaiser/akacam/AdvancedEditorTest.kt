package com.abukaiser.akacam
import org.junit.Assert.*
import org.junit.Test
class AdvancedEditorTest {
    @Test fun cropMovesOnlyWithinSourceBounds() {
        assertEquals(CropBounds(0,0,100,100),positionedCrop(200,100,1.0,-1f,0f))
        assertEquals(CropBounds(100,0,100,100),positionedCrop(200,100,1.0,1f,0f))
        assertEquals(CropBounds(0,100,100,100),positionedCrop(100,200,1.0,0f,1f))
    }
    @Test fun videoSizeLimitDoesNotUpscale() {
        assertNull(limitedVideoHeight(1280,720,1920))
        assertEquals(1080,limitedVideoHeight(3840,2160,1920))
        assertEquals(1920,limitedVideoHeight(2160,3840,1920))
    }
}
