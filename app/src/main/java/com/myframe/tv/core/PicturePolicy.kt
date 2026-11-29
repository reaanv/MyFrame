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
 *  - Photos cover the screen too, portraits included, starting a little above centre and moving only as far as
 *    needed to keep every detected face inside. A photo is shown whole over a blurred copy of itself only when its
 *    faces cannot fit the window, or when it is so tall (see [PHOTO_FILL_MIN_ASPECT]) that little of it would remain.
 */
object PicturePolicy {
    /** Narrower than this (phone screenshots, tall panoramas) a photo would keep under 28% of itself, so it stays whole. */
    const val PHOTO_FILL_MIN_ASPECT = 0.5f

    /** Vertical anchor when no faces are known: a little above centre keeps skies, heads and horizons. */
    const val UPPER_CENTRE = 0.35f

    /** A computed centre: the next number after the "automatic" value 0.5, too close to move the crop by a visible amount. */
    const val TRUE_CENTRE = 0.50000006f

    /** Breathing room kept around the faces when it fits the window, as a share of the picture's size. */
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
        if (aspect < PHOTO_FILL_MIN_ASPECT) return whole()
        // Fraction of the picture visible once it covers 16:9, per axis.
        val screen = CoverPolicy.SCREEN_ASPECT
        val visW = if (aspect > screen) screen / aspect else 1f
        val visH = if (aspect > screen) 1f else aspect / screen
        if (faces.isNullOrEmpty()) return Placement(ScaleMode.FILL, 0.5f, if (visH < 1f) UPPER_CENTRE else 0.5f, false)

        val left = faces.minOf { it.left }
        val right = faces.maxOf { it.right }
        val top = faces.minOf { it.top }
        val bottom = faces.maxOf { it.bottom }
        if (right - left > visW + 1e-4f || bottom - top > visH + 1e-4f) return whole()
        // Sideways the window centres on the faces; vertically it stays high unless a face asks it to move.
        return Placement(
            ScaleMode.FILL,
            anchor(left, right, visW, (left + right) / 2f - visW / 2f),
            anchor(top, bottom, visH, UPPER_CENTRE * (1f - visH)),
            false,
        )
    }

    /**
     * Alignment (0..1) of a visible window of size [vis] that starts as near [preferred] as it can while containing
     * [lo]..[hi], with [FACE_MARGIN] around it when that fits too.
     */
    private fun anchor(lo: Float, hi: Float, vis: Float, preferred: Float): Float {
        val slack = 1f - vis
        if (slack <= 1e-4f) return 0.5f
        // Faces touching the very edge of the picture are fine: the margin is clamped to the picture.
        val paddedLo = max(0f, lo - FACE_MARGIN)
        val paddedHi = min(1f, hi + FACE_MARGIN)
        val padded = paddedHi - paddedLo <= vis + 1e-4f
        val a = if (padded) paddedLo else lo
        val b = if (padded) paddedHi else hi
        val start = preferred.coerceIn(min(b - vis, a), a).coerceIn(0f, slack)
        val align = (start / slack).coerceIn(0f, 1f)
        // Exactly 0.5 means "automatic" to the layout (see CoverPolicy.alignY), which would replace a computed centre (F-159c2b74).
        return if (align == 0.5f) TRUE_CENTRE else align
    }
}
