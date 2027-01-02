package com.abukaiser.akacam

import org.junit.Assert.*
import org.junit.Test

class AdaptivePhotoQualityTest {
    private fun rgb(r:Int,g:Int,b:Int)=(0xff shl 24) or (r shl 16) or (g shl 8) or b
    @Test fun sceneProfilesTrackBrightnessAndIso(){
        assertEquals(SceneLight.DAYLIGHT,analyzeScene(IntArray(900){rgb(170,170,170)},30,30,100).light)
        assertEquals(SceneLight.INDOOR,analyzeScene(IntArray(900){rgb(135,135,135)},30,30,800).light)
        assertEquals(SceneLight.LOW_LIGHT,analyzeScene(IntArray(900){rgb(45,45,45)},30,30,2400).light)
    }
    @Test fun toneLutsPreserveEndpointsAndOrder(){
        for(n in listOf(40,110,175)){
            val profile=analyzeScene(IntArray(900){rgb(n,n,n)},30,30,100)
            assertEquals(0,profile.tone[0]);assertEquals(255,profile.tone[255])
            assertTrue((1..255).all{profile.tone[it]>=profile.tone[it-1]})
            assertEquals(rgb(0,0,0),adaptiveColorPixel(rgb(0,0,0),profile))
            assertEquals(rgb(255,255,255),adaptiveColorPixel(rgb(255,255,255),profile))
        }
    }
    @Test fun neutralCastCorrectionRequiresSpatialSupport(){
        val p=IntArray(900){rgb(156,160,166)}
        val profile=analyzeScene(p,30,30,100)
        assertTrue(profile.tintR>0f && profile.tintB<0f)
        val isolated=IntArray(900){i->if(i/30<10 && i%30<10) rgb(156,160,166) else rgb(190,80,30)}
        val rejected=analyzeScene(isolated,30,30,100)
        assertEquals(0f,rejected.tintR,.001f)
        assertEquals(0f,rejected.tintB,.001f)
    }
    @Test fun textureKeepsReferenceWeightAndFlatDetailStaysFlat(){
        val p=rgb(128,128,128)
        assertEquals(2,referenceWeight(p,p,p,100))
        assertEquals(6,referenceWeight(p,rgb(30,30,30),p,100))
        for(scene in SceneLight.values()) assertEquals(p,smartCleanPixel(p,IntArray(8){p},100,0f,0f,1f,scene))
    }
}
