package com.abukaiser.akacam

import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Test

class NativePhotoTest {
    @Test fun jpegOrientationUsesRearSensorRotation() {
        assertEquals(90, jpegOrientation(90,false,Surface.ROTATION_0))
        assertEquals(0, jpegOrientation(90,false,Surface.ROTATION_90))
        assertEquals(180, jpegOrientation(90,false,Surface.ROTATION_270))
    }
    @Test fun jpegOrientationAccountsForFrontSensor() {
        assertEquals(270,jpegOrientation(270,true,Surface.ROTATION_0))
        assertEquals(0,jpegOrientation(270,true,Surface.ROTATION_90))
    }
}
