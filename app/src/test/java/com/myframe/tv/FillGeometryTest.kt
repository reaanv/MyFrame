package com.myframe.tv

import com.myframe.tv.core.CoverPolicy
import com.myframe.tv.core.FrameConfig
import com.myframe.tv.core.FrameGeometry
import com.myframe.tv.core.FrameStyle
import com.myframe.tv.core.ScaleMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Full-screen art: every picture covers the 1920x1080 screen exactly (no bars), and the rotation gate keeps heavy crops out. */
class FillGeometryTest {
    private val screenW = 1920f
    private val screenH = 1080f
    private val borderless = FrameConfig.of(FrameStyle.BORDERLESS)
    private val shapes = listOf("2:3" to (2 to 3), "3:4" to (3 to 4), "1:1" to (1 to 1), "4:3" to (4 to 3),
        "3:2" to (3 to 2), "16:9" to (16 to 9), "2.4:1" to (24 to 10))

    private fun layout(w: Int, h: Int, ay: Float = 0.5f) =
        FrameGeometry.compute(screenW, screenH, w * 1000, h * 1000, borderless, ScaleMode.FILL, 0.5f, ay).image

    @Test fun everyShapeCoversTheWholeScreen() {
        for ((name, wh) in shapes) {
            val b = layout(wh.first, wh.second)
            assertTrue("$name left", b.left <= 0.5f)
            assertTrue("$name top", b.top <= 0.5f)
            assertTrue("$name right", b.right >= screenW - 0.5f)
            assertTrue("$name bottom", b.bottom >= screenH - 0.5f)
            // Scaled, never stretched.
            assertEquals("$name aspect", wh.first.toFloat() / wh.second, b.width / b.height, 0.01f)
        }
    }

    @Test fun sixteenByNineFitsExactly() {
        val b = layout(16, 9)
        assertEquals(screenW, b.width, 0.5f)
        assertEquals(screenH, b.height, 0.5f)
    }

    @Test fun portraitsAnchorToTheUpperThird() {
        val b = layout(2, 3)
        val hidden = b.height - screenH
        assertEquals(-b.top / hidden, CoverPolicy.PORTRAIT_ALIGN_Y, 0.01f)
        // A landscape stays centred, and an explicit crop choice is respected.
        val land = layout(3, 2)
        assertEquals(0.5f, -land.top / (land.height - screenH), 0.01f)
        val chosen = layout(2, 3, ay = 1f)
        assertEquals(1f, -chosen.top / (chosen.height - screenH), 0.01f)
    }

    @Test fun cropFractionIsTheShareCutToCoverSixteenByNine() {
        assertEquals(0f, CoverPolicy.cropFraction(1920, 1080), 1e-4f)
        assertEquals(1f - (4f / 3f) / (16f / 9f), CoverPolicy.cropFraction(4, 3), 1e-4f)      // 25%
        assertEquals(1f - (16f / 9f) / 2.4f, CoverPolicy.cropFraction(24, 10), 1e-4f)         // 26%
        assertEquals(1f - 0.5f / (16f / 9f), CoverPolicy.cropFraction(1, 2), 1e-4f)           // 72%
        assertEquals(1f, CoverPolicy.cropFraction(0, 100), 1e-4f)
    }

    @Test fun gateAdmitsRoughlyOnePointFourToTwoPointThree() {
        assertTrue(CoverPolicy.cropFraction(1400, 1000) <= CoverPolicy.MAX_CROP)
        assertTrue(CoverPolicy.cropFraction(2250, 1000) <= CoverPolicy.MAX_CROP)
        assertFalse(CoverPolicy.cropFraction(1300, 1000) <= CoverPolicy.MAX_CROP)
        assertFalse(CoverPolicy.cropFraction(2400, 1000) <= CoverPolicy.MAX_CROP)
        assertFalse(CoverPolicy.cropFraction(2, 3) <= CoverPolicy.RELAXED_CROP)
    }

    private data class P(val w: Int, val h: Int)

    @Test fun rotationUsesTheStrictPoolWhenItIsBigEnough() {
        val good = List(CoverPolicy.MIN_POOL) { P(1920, 1080) }
        val pool = CoverPolicy.rotation(good + List(10) { P(2, 3) } + List(5) { P(4, 3) }, { it.w }, { it.h })
        assertEquals(good.size, pool.size)
    }

    @Test fun rotationRelaxesWhenTooFewPass() {
        val few = List(5) { P(1920, 1080) }
        val fourThree = List(10) { P(4, 3) }
        val pool = CoverPolicy.rotation(few + fourThree + List(10) { P(2, 3) }, { it.w }, { it.h })
        assertEquals(15, pool.size)
        assertTrue(pool.none { it.w == 2 })
    }

    @Test fun rotationNeverReturnsNothing() {
        val portraits = List(5) { P(2, 3) }
        assertEquals(5, CoverPolicy.rotation(portraits, { it.w }, { it.h }).size)
        assertTrue(CoverPolicy.rotation(emptyList<P>(), { it.w }, { it.h }).isEmpty())
    }
}
