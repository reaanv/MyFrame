package com.myframe.tv

import com.myframe.tv.core.CoverPolicy
import com.myframe.tv.core.FrameConfig
import com.myframe.tv.core.FrameGeometry
import com.myframe.tv.core.FrameStyle
import com.myframe.tv.core.NormRect
import com.myframe.tv.core.PicturePolicy
import com.myframe.tv.core.ScaleMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PicturePolicyTest {
    @Test fun landscapesCoverIncludingTheFiveByFourBoundary() {
        for ((w, h) in listOf(4 to 3, 3 to 2, 16 to 9, 5 to 4)) {
            val placement = PicturePolicy.photo(w * 100, h * 100, null)
            assertEquals("$w:$h", ScaleMode.FILL, placement.scale)
            assertFalse("$w:$h", placement.blurBackdrop)
            assertFalse(placement.whole)
            assertEquals(0.5f, placement.alignX, 1e-4f)
            assertEquals(if (w.toFloat() / h < CoverPolicy.SCREEN_ASPECT) PicturePolicy.UPPER_CENTRE else 0.5f, placement.alignY, 1e-4f)
        }
    }

    @Test fun squaresAndPortraitsFillTheScreenFromALittleAboveCentre() {
        for ((w, h) in listOf(1 to 1, 4 to 5, 3 to 4, 2 to 3, 9 to 16)) {
            val placement = PicturePolicy.photo(w * 100, h * 100, null)
            assertEquals("$w:$h", ScaleMode.FILL, placement.scale)
            assertFalse("$w:$h", placement.blurBackdrop)
            assertEquals("$w:$h", PicturePolicy.UPPER_CENTRE, placement.alignY, 1e-4f)
        }
    }

    /** Phone screenshots and tall panoramas would keep barely a quarter of themselves, so they stay whole. */
    @Test fun veryTallPicturesStayWhole() {
        assertWhole(PicturePolicy.photo(1080, 2340, null))
        assertWhole(PicturePolicy.photo(1000, 3000, listOf(NormRect(0.3f, 0.1f, 0.7f, 0.2f))))
    }

    /** A face that is already inside the default window must not drag the window up and cut what is below it. */
    @Test fun portraitKeepsTheDefaultWindowWhenTheFaceIsAlreadyInside() {
        val placement = PicturePolicy.photo(1440, 1920, listOf(NormRect(0.5f, 0.27f, 0.85f, 0.42f)))
        assertEquals(ScaleMode.FILL, placement.scale)
        assertEquals(PicturePolicy.UPPER_CENTRE, placement.alignY, 1e-4f)
    }

    @Test fun portraitMovesOnlyAsFarAsTheFaceNeeds() {
        // Visible share is 0.421875; a face near the top pulls the window up to it, one near the bottom pushes it down.
        assertFacesInsideCrop(1440, 1920, listOf(NormRect(0.3f, 0.08f, 0.6f, 0.25f)))
        assertFacesInsideCrop(1440, 1920, listOf(NormRect(0.3f, 0.72f, 0.6f, 0.9f)))
        assertTrue(PicturePolicy.photo(1440, 1920, listOf(NormRect(0.3f, 0.08f, 0.6f, 0.25f))).alignY < PicturePolicy.UPPER_CENTRE)
        assertTrue(PicturePolicy.photo(1440, 1920, listOf(NormRect(0.3f, 0.72f, 0.6f, 0.9f))).alignY > PicturePolicy.UPPER_CENTRE)
    }

    /** The margin around faces is a nicety: a face that fits without it still fills the screen. */
    @Test fun aFaceThatFitsOnlyWithoutItsMarginStillFills() {
        val face = NormRect(0.3f, 0.2f, 0.8f, 0.58f)
        val placement = PicturePolicy.photo(1440, 1920, listOf(face))
        assertEquals(ScaleMode.FILL, placement.scale)
        val top = placement.alignY * (1f - 0.421875f)
        assertTrue(top <= face.top + 1e-4f)
        assertTrue(top + 0.421875f >= face.bottom - 1e-4f)
    }

    /** A face-safe window that lands on the exact centre must survive the layout's portrait bias (F-159c2b74). */
    @Test fun aComputedCentreIsNotReplacedByThePortraitBias() {
        assertFacesInsideCrop(1440, 1920, listOf(NormRect(0.3f, 0.5f, 0.6f, 0.6509375f)))
        // A face exactly as tall as the window leaves no room to nudge it.
        val exact = NormRect(0.3f, 0.2890625f, 0.6f, 0.7109375f)
        val placement = PicturePolicy.photo(1440, 1920, listOf(exact))
        val layout = FrameGeometry.compute(1920f, 1080f, 1440, 1920, FrameConfig.of(FrameStyle.BORDERLESS), placement.scale, placement.alignX, placement.alignY)
        assertTrue(layout.image.top + exact.top * layout.image.height >= layout.opening.top - 0.01f)
        assertTrue(layout.image.top + exact.bottom * layout.image.height <= layout.opening.bottom + 0.01f)
    }

    @Test fun portraitWithFacesAtBothEndsStaysWhole() {
        assertWhole(PicturePolicy.photo(1440, 1920, listOf(NormRect(0.3f, 0.05f, 0.5f, 0.2f), NormRect(0.3f, 0.7f, 0.5f, 0.9f))))
    }

    @Test fun invalidDimensionsShowWhole() {
        for ((w, h) in listOf(0 to 100, 100 to 0, -1 to 100, 100 to -1)) {
            assertWhole(PicturePolicy.photo(w, h, null))
        }
    }

    @Test fun noDetectedFacesUsesTheSameFallbackAsUnavailableDetection() {
        assertEquals(PicturePolicy.photo(400, 300, null), PicturePolicy.photo(400, 300, emptyList()))
    }

    @Test fun facesNearTopAndBottomMoveTheCropToKeepThemInside() {
        for (face in listOf(NormRect(0.3f, 0.02f, 0.6f, 0.2f), NormRect(0.3f, 0.8f, 0.6f, 0.98f))) {
            assertFacesInsideCrop(400, 300, listOf(face))
        }
        assertTrue(PicturePolicy.photo(400, 300, listOf(NormRect(0.3f, 0.8f, 0.6f, 0.98f))).alignY > 0.5f)
    }

    @Test fun multipleFacesThatFitStayInsideTheSameCrop() {
        assertFacesInsideCrop(400, 300, listOf(NormRect(0.05f, 0.1f, 0.2f, 0.3f), NormRect(0.7f, 0.4f, 0.9f, 0.6f)))
    }

    @Test fun facesTooFarApartVerticallyFallBackToWholeWithBlur() {
        assertWhole(PicturePolicy.photo(400, 300, listOf(NormRect(0.2f, 0.02f, 0.4f, 0.2f), NormRect(0.6f, 0.8f, 0.8f, 0.98f))))
    }

    @Test fun panoramicCropKeepsFacesNearEitherSideInside() {
        for (face in listOf(NormRect(0.02f, 0.2f, 0.2f, 0.5f), NormRect(0.8f, 0.2f, 0.98f, 0.5f))) {
            assertFacesInsideCrop(300, 100, listOf(face))
        }
    }

    @Test fun facesTooFarApartHorizontallyFallBackToWholeWithBlur() {
        assertWhole(PicturePolicy.photo(300, 100, listOf(NormRect(0.02f, 0.2f, 0.2f, 0.5f), NormRect(0.8f, 0.2f, 0.98f, 0.5f))))
    }

    private fun assertWhole(placement: PicturePolicy.Placement) {
        assertEquals(ScaleMode.FIT, placement.scale)
        assertTrue(placement.whole)
        assertTrue(placement.blurBackdrop)
        assertEquals(0.5f, placement.alignX, 1e-4f)
        assertEquals(0.5f, placement.alignY, 1e-4f)
    }

    /** Check the actual rendered geometry, including the policy's margin, rather than just an anchor value. */
    private fun assertFacesInsideCrop(w: Int, h: Int, faces: List<NormRect>) {
        val placement = PicturePolicy.photo(w, h, faces)
        assertEquals(ScaleMode.FILL, placement.scale)
        assertFalse(placement.blurBackdrop)
        val layout = FrameGeometry.compute(1920f, 1080f, w, h, FrameConfig.of(FrameStyle.BORDERLESS), placement.scale, placement.alignX, placement.alignY)
        for (face in faces) {
            val left = (face.left - PicturePolicy.FACE_MARGIN).coerceAtLeast(0f)
            val top = (face.top - PicturePolicy.FACE_MARGIN).coerceAtLeast(0f)
            val right = (face.right + PicturePolicy.FACE_MARGIN).coerceAtMost(1f)
            val bottom = (face.bottom + PicturePolicy.FACE_MARGIN).coerceAtMost(1f)
            assertTrue(layout.image.left + left * layout.image.width >= layout.opening.left - 0.01f)
            assertTrue(layout.image.top + top * layout.image.height >= layout.opening.top - 0.01f)
            assertTrue(layout.image.left + right * layout.image.width <= layout.opening.right + 0.01f)
            assertTrue(layout.image.top + bottom * layout.image.height <= layout.opening.bottom + 0.01f)
        }
    }

    /** The viewer's "Centre" crop stores 0.5001, which must not be mistaken for the automatic value 0.5 (F-3d2d6913). */
    @Test fun explicitCentreCropIsHonouredWhileExactlyHalfIsAutomatic() {
        assertEquals(CoverPolicy.PORTRAIT_ALIGN_Y, CoverPolicy.alignY(1000, 1500, 0.5f), 1e-6f)
        assertEquals(0.5001f, CoverPolicy.alignY(1000, 1500, 0.5001f), 1e-6f)
    }
}
