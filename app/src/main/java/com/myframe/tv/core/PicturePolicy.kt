package com.myframe.tv.core

import kotlin.math.max
import kotlin.math.min

/** A rectangle in 0..1 picture coordinates (left, top, right, bottom). Used for detected faces. */
data class NormRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/**
 * How one picture is placed on the 16:9 screen when no decorative frame is on.
 *  - Paintings always cover the screen and crop the overflow (see [CoverPolicy] for which ones play at all).
 *  - Photos: landscape-ish (aspect at least [PHOTO_COVER_MIN_ASPECT]) cover too, keeping every detected face inside;
 *    portraits and near-squares show whole, centred over a blurred copy of themselves.
 */
object PicturePolicy {
    /** At or above this aspect (about 30% crop to cover 16:9) a photo is cropped to fill the screen. */
    const val PHOTO_COVER_MIN_ASPECT = 1.25f

    /** Vertical anchor when no faces are known: a little above centre keeps skies, heads and horizons. */
    const val UPPER_CENTRE = 0.35f

    /** Margin around the faces' union that must stay inside the crop window, as a share of the picture's size. */
    const val FACE_MARGIN = 0.06f

    data class Placement(val scale: ScaleMode, val alignX: Float, val alignY: Float, val blurBackdrop: Boolean) {
        val whole: Boolean get() = scale == ScaleMode.FIT
    }

    private val COVER = Placement(ScaleMode.FILL, 0.5f, 0.5f, false)

    fun whole() = Placement(ScaleMode.FIT, 0.5f, 0.5f, true)

    /** Placement of a painting: cover with the usual anchor rules (user crop choices are applied by the caller). */
    fun art(): Placement = COVER

    /**
     * Placement of a photo. [faces] is null when detection was not possible (then upper-centre is used), or the
     * rectangles of every face found. If the crop window cannot contain all of them, the whole photo is shown.
     */
    fun photo(width: Int, height: Int, faces: List<NormRect>?): Placement {
        if (width <= 0 || height <= 0) return whole()
        val aspect = width.toFloat() / height
        if (aspect < PHOTO_COVER_MIN_ASPECT) return whole()
        // Fraction of the picture visible once it covers 16:9, per axis.
        val screen = CoverPolicy.SCREEN_ASPECT
        val visW = if (aspect > screen) screen / aspect else 1f
        val visH = if (aspect > screen) 1f else aspect / screen
        if (faces.isNullOrEmpty()) return Placement(ScaleMode.FILL, 0.5f, if (visH < 1f) UPPER_CENTRE else 0.5f, false)

        val left = faces.minOf { it.left } - FACE_MARGIN
        val right = faces.maxOf { it.right } + FACE_MARGIN
        val top = faces.minOf { it.top } - FACE_MARGIN
        val bottom = faces.maxOf { it.bottom } + FACE_MARGIN
        // Faces touching the very edge of the picture are fine: the margin is clamped to the picture.
        val u = NormRect(max(0f, left), max(0f, top), min(1f, right), min(1f, bottom))
        if (u.width > visW + 1e-4f || u.height > visH + 1e-4f) return whole()
        return Placement(ScaleMode.FILL, anchor(u.left, u.right, visW), anchor(u.top, u.bottom, visH), false)
    }

    /** Alignment (0..1) of a visible window of size [vis] that is as centred on [lo]..[hi] as the picture allows. */
    private fun anchor(lo: Float, hi: Float, vis: Float): Float {
        val slack = 1f - vis
        if (slack <= 1e-4f) return 0.5f
        val start = ((lo + hi) / 2f - vis / 2f).coerceIn(0f, slack)
        return (start / slack).coerceIn(0f, 1f)
    }
}
