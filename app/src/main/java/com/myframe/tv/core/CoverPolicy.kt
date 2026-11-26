package com.myframe.tv.core

import kotlin.math.max
import kotlin.math.min

/**
 * Full-screen art policy. A picture is scaled to COVER the whole 16:9 screen and the overflow is cropped, so there
 * are never bars. Pictures that would lose too much to that crop are kept out of the rotation (never deleted).
 */
object CoverPolicy {
    const val SCREEN_ASPECT = 16f / 9f

    /** Largest share of a picture that may be cropped away to cover the screen, for the normal rotation. */
    const val MAX_CROP = 0.22f

    /** Relaxed limit used when fewer than [MIN_POOL] pictures pass [MAX_CROP]. */
    const val RELAXED_CROP = 0.35f
    const val MIN_POOL = 40

    /** Where a taller-than-wide picture is anchored vertically (0 = top, 0.5 = centre): the upper third keeps heads. */
    const val PORTRAIT_ALIGN_Y = 0.33f

    /** Share of the picture lost when it covers a 16:9 screen: 0 for 16:9, 0.5 for a picture twice as tall as it is wide. */
    fun cropFraction(width: Int, height: Int, screenAspect: Float = SCREEN_ASPECT): Float {
        if (width <= 0 || height <= 0) return 1f
        val a = width.toFloat() / height
        return 1f - min(a / screenAspect, screenAspect / a).coerceIn(0f, 1f)
    }

    /**
     * The pictures that may play in Home and the slideshow: those needing at most [MAX_CROP] to cover 16:9, relaxed to
     * [RELAXED_CROP] if that leaves fewer than [MIN_POOL]. If still fewer than [MIN_POOL] qualify, the relaxed pool is
     * used as it is; if none qualifies, everything plays (cover never shows bars, it only crops more).
     */
    fun <T> rotation(items: List<T>, widthOf: (T) -> Int, heightOf: (T) -> Int): List<T> {
        fun within(limit: Float) = items.filter { cropFraction(widthOf(it), heightOf(it)) <= limit + 1e-4f }
        val strict = within(MAX_CROP)
        if (strict.size >= MIN_POOL) return strict
        val relaxed = within(RELAXED_CROP)
        return if (relaxed.isNotEmpty()) relaxed else items
    }

    /** Vertical anchor for a picture the user has not positioned themselves. */
    fun alignY(width: Int, height: Int, requested: Float): Float =
        if (requested == 0.5f && height > width) max(0f, PORTRAIT_ALIGN_Y) else requested
}
