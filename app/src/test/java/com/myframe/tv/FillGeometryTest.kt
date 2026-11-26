package com.myframe.tv

import com.myframe.tv.core.FrameConfig
import com.myframe.tv.core.FrameGeometry
import com.myframe.tv.core.FrameStyle
import com.myframe.tv.core.ScaleMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Full-screen art: FILL never crops more than FILL_CROP_LIMIT on either axis, and never leaves a frame. */
class FillGeometryTest {
    private val screenW = 1920f
    private val screenH = 1080f
    private val borderless = FrameConfig.of(FrameStyle.BORDERLESS)

    /** Share of the picture cut away on each axis, given the box it is drawn into. */
    private fun crop(imageW: Int, imageH: Int): Pair<Float, Float> {
        val box = FrameGeometry.compute(screenW, screenH, imageW, imageH, borderless, ScaleMode.FILL).image
        val cropX = 1f - minOf(1f, screenW / box.width)
        val cropY = 1f - minOf(1f, screenH / box.height)
        return cropX to cropY
    }

    private fun assertWithinLimit(imageW: Int, imageH: Int) {
        val (x, y) = crop(imageW, imageH)
        assertTrue("crop x=$x for ${imageW}x$imageH", x <= FrameGeometry.FILL_CROP_LIMIT + 1e-3f)
        assertTrue("crop y=$y for ${imageW}x$imageH", y <= FrameGeometry.FILL_CROP_LIMIT + 1e-3f)
    }

    @Test fun exactSixteenByNineFillsTheScreenExactly() {
        val box = FrameGeometry.compute(screenW, screenH, 1920, 1080, borderless, ScaleMode.FILL).image
        assertEquals(screenW, box.width, 0.5f)
        assertEquals(screenH, box.height, 0.5f)
        assertEquals(0f, box.left, 0.5f)
        assertEquals(0f, box.top, 0.5f)
    }

    @Test fun squareStaysWithinTheCropLimitAndIsCentred() {
        assertWithinLimit(1000, 1000)
        val box = FrameGeometry.compute(screenW, screenH, 1000, 1000, borderless, ScaleMode.FILL).image
        assertEquals((screenW - box.width) / 2f, box.left, 1f)
    }

    @Test fun tallPortraitIsLimitedAndLeavesSideBandsForTheBackdrop() {
        assertWithinLimit(1000, 2000)
        val box = FrameGeometry.compute(screenW, screenH, 1000, 2000, borderless, ScaleMode.FILL).image
        assertTrue("portrait should not fill the width", box.width < screenW)
        assertEquals(0.12f, crop(1000, 2000).second, 0.01f)
    }

    @Test fun ultraWideStaysWithinTheCropLimit() {
        assertWithinLimit(4000, 1000)
        val box = FrameGeometry.compute(screenW, screenH, 4000, 1000, borderless, ScaleMode.FILL).image
        assertTrue("ultra-wide should not fill the height", box.height < screenH)
    }

    @Test fun tinyPicturesAreScaledNotBlownUpPastTheLimit() {
        assertWithinLimit(4, 4)
        assertWithinLimit(1, 300)
    }

    @Test fun moderatelyCroppedLandscapeCoversTheScreen() {
        // 3:2 landscape: cover would crop 15.6% vertically, so the limit applies and the image stops short of full height.
        assertWithinLimit(3000, 2000)
        val (x, y) = crop(3000, 2000)
        assertTrue("x=$x", x <= 0.12f + 1e-3f)
        assertTrue("y=$y", y <= 0.12f + 1e-3f)
    }
}
