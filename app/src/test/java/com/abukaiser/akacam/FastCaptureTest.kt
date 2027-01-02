package com.abukaiser.akacam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FastCaptureTest {
    @Test fun brightSceneUsesSingleFrame() {
        assertEquals(FastCapturePlan(1,false),chooseFastCapture(200,150,.08f,.001f,false))
    }
    @Test fun darkSceneRetainsThreeFrames() {
        assertEquals(3,chooseFastCapture(3200,55,.70f,.001f,false).frames)
    }
    @Test fun difficultIndoorSceneUsesTwoFrames() {
        assertEquals(2,chooseFastCapture(1800,118,.19f,.001f,false).frames)
    }
    @Test fun highContrastKeepsBracket() {
        val plan=chooseFastCapture(400,135,.20f,.02f,false)
        assertTrue(plan.bracket)
        assertEquals(2,plan.frames)
    }
    @Test fun qualityModeRetainsThreeFrames() {
        val plan=chooseFastCapture(100,160,.02f,.001f,true)
        assertEquals(3,plan.frames)
        assertFalse(plan.bracket)
    }
}
