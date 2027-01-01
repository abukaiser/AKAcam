package com.abukaiser.akacam

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.abs

class SuperResTest {
    @Test fun computedSizesPreserveAspect() {
        for(mp in listOf(25,50,100)) {
            val (w,h)=srSize(4064,3048,mp)
            assertTrue(abs(w.toLong()*h-mp*1_000_000L)<30000)
            assertEquals(4.0/3,w.toDouble()/h,.001)
        }
    }
    @Test fun streamingJpegDecodesWithOddEdges() {
        val out=ByteArrayOutputStream()
        SrJpeg.write(out,65,49,95,1) { y,count,pixels ->
            for(row in 0 until count) for(x in 0 until 65)
                pixels[row*65+x]=((x*3) shl 16) or (((y+row)*4) shl 8) or 90
        }
        // Desktop decoder is available in the JDK test runtime, not the Android compile stubs.
        val bitmap=Class.forName("javax.imageio.ImageIO").getMethod("read",java.io.InputStream::class.java)
            .invoke(null,ByteArrayInputStream(out.toByteArray())) ?: error("JPEG decoder rejected image")
        assertNotNull(bitmap)
        assertEquals(65,bitmap.javaClass.getMethod("getWidth").invoke(bitmap))
        assertEquals(49,bitmap.javaClass.getMethod("getHeight").invoke(bitmap))
        val p=bitmap.javaClass.getMethod("getRGB",Int::class.javaPrimitiveType,Int::class.javaPrimitiveType).invoke(bitmap,32,24) as Int
        assertTrue(abs(((p shr 16) and 255)-96)<12)
        assertTrue(abs(((p shr 8) and 255)-96)<12)
        assertTrue(abs((p and 255)-90)<12)
    }
}
