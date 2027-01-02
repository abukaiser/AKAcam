package com.abukaiser.akacam
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FastPhotoFilterTest {
    @Test fun uniformPixelsStayUnchanged() {
        val p=0xff898989.toInt()
        assertEquals(p,fastCleanPixel(p,p,p,p,p,2500))
    }
    @Test fun strongEdgeKeepsOriginal() {
        val p=0xff505050.toInt()
        assertEquals(p,fastCleanPixel(p,0xff101010.toInt(),0xffeeeeee.toInt(),p,p,2500))
    }
    @Test fun slightColorNoiseIsReducedWithoutStrongBrightnessChange() {
        val p=0xff807090.toInt()
        val q=0xff807880.toInt()
        val clean=fastCleanPixel(p,q,q,q,q,2500)
        assertTrue(kotlin.math.abs(smartLuma(clean)-smartLuma(p))<=2)
        assertTrue((clean and 255)<(p and 255))
    }
}
