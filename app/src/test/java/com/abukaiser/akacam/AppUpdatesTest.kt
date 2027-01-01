package com.abukaiser.akacam

import org.junit.Assert.*
import org.junit.Test

class AppUpdatesTest {
    private val hash="a".repeat(64)
    private fun release(code:Int,tag:String="preview-21",ready:Boolean=true)=AppRelease(tag,"release","changes",UpdateMetadata(code.toLong(),"0.9.0",hash),1000,ready)
    @Test fun parsesStrictMetadata(){
        assertEquals(UpdateMetadata(15,"0.9.0",hash),parseUpdateMetadata("<!-- AKACAM_UPDATE code=15 version=0.9.0 sha256=$hash -->"))
        assertNull(parseUpdateMetadata("<!-- AKACAM_UPDATE code=0 version=0.9.0 sha256=$hash -->"))
        assertNull(parseUpdateMetadata("<!-- AKACAM_UPDATE code=15 version=0.9.0 sha256=bad -->"))
        assertNull(parseUpdateMetadata("<!-- AKACAM_UPDATE code=9999999999 version=0.9.0 sha256=$hash -->"))
    }
    @Test fun choosesOnlyNewerVerifiedMetadata(){
        assertNull(selectAppUpdate(listOf(release(14),release(15,ready=false)),14))
        assertEquals(17L,selectAppUpdate(listOf(release(16),release(17),release(18,"../bad")),14)?.meta?.code)
        assertNull(selectAppUpdate(listOf(release(15)),15))
    }
}
