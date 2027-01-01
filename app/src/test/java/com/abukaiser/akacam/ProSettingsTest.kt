package com.abukaiser.akacam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProSettingsTest {
    @Test fun isoIncludesDeviceLimitsAndNeverExceedsThem() {
        val values = isoOptions(73, 1234)
        assertEquals(73, values.first())
        assertEquals(1234, values.last())
        assertTrue(values.all { it in 73..1234 })
        assertEquals(values.distinct().sorted(), values)
    }
    @Test fun shutterIncludesDeviceLimitsAndCapsSlowExposure() {
        val values = shutterOptions(123_000L, 5_000_000_000L)
        assertEquals(123_000L, values.first())
        assertEquals(1_000_000_000L, values.last())
        assertTrue(values.all { it in 123_000L..1_000_000_000L })
    }
    @Test fun singleValueRangeDoesNotInventSettings() {
        assertEquals(listOf(250), isoOptions(250,250))
        assertEquals(listOf(2_000_000_000L), shutterOptions(2_000_000_000L,2_000_000_000L))
    }
}
