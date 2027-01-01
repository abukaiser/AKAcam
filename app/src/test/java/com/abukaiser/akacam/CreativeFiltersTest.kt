package com.abukaiser.akacam

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class CreativeFiltersTest {
    @Test fun zeroIntensityIsIdentity() {
        PhotoFilter.entries.forEach { assertArrayEquals(PhotoFilter.ORIGINAL.matrix,it.atIntensity(0f),0.0001f) }
    }
    @Test fun fullIntensityMatchesPresetAndClamps() {
        PhotoFilter.entries.forEach {
            assertArrayEquals(it.matrix,it.atIntensity(1f),0.0001f)
            assertArrayEquals(it.matrix,it.atIntensity(4f),0.0001f)
        }
    }
    @Test fun preservesAspectAndDoesNotUpscale() {
        assertEquals(4096 to 2048,boundedPhotoSize(8192,4096))
        assertEquals(2048 to 4096,boundedPhotoSize(4096,8192))
        assertEquals(640 to 480,boundedPhotoSize(640,480))
    }
}
