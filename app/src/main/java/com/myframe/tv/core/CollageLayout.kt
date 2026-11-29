package com.myframe.tv.core

/**
 * Three-photo collage: one large tile on the left (two thirds of the width) and two stacked tiles on the right.
 * The tiles cover the whole screen; only a thin gutter of [gap] separates them.
 */
object CollageLayout {
    data class Tile(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    const val TILES = 3

    /** Gutter between tiles as a share of the screen height. */
    const val GAP_SHARE = 0.006f

    fun tiles(width: Float, height: Float, gap: Float = height * GAP_SHARE): List<Tile> {
        val bigRight = (width - gap) * 2f / 3f
        val smallLeft = bigRight + gap
        val midY = height / 2f
        return listOf(
            Tile(0f, 0f, bigRight, height),
            Tile(smallLeft, 0f, width, midY - gap / 2f),
            Tile(smallLeft, midY + gap / 2f, width, height),
        )
    }
}
