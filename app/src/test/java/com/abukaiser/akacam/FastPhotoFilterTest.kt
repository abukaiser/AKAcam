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
    @Test fun shadowAndFaceLiftPreserveBlackWhiteAndHighlights() {
        val profile=SceneProfile(SceneLight.INDOOR,30,95,210,0f,0f,0f,.38f,.01f,.08f)
        val color=FastSceneColor(profile)
        val shadow=0xff404040.toInt()
        assertTrue(smartLuma(color.pixel(shadow))>smartLuma(shadow))
        assertTrue(smartLuma(color.pixel(shadow,256))>smartLuma(color.pixel(shadow)))
        assertEquals(0xff000000.toInt(),color.pixel(0xff000000.toInt(),256))
        assertEquals(0xffffffff.toInt(),color.pixel(0xffffffff.toInt(),256))
    }
    @Test fun daylightBacklitSceneLiftsShadows() {
        val pixels=IntArray(100){if(it<25)0xff303030.toInt() else if(it>80)0xffdddddd.toInt() else 0xff909090.toInt()}
        val profile=analyzeScene(pixels,10,10,100)
        assertTrue(profile.shadow>=.3f)
        assertTrue(profile.tone[48]>48)
    }
}

