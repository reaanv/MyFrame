package com.myframe.tv

import com.myframe.tv.core.CollageLayout
import com.myframe.tv.core.MediaSource
import com.myframe.tv.core.PlaybackConfig
import com.myframe.tv.core.PlaylistBuilder
import com.myframe.tv.core.Source
import com.myframe.tv.core.SourceType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CollageAndSourcesTest {
    @Test fun collageTilesCoverTheScreenWithOnlyAGutterBetweenThem() {
        val w = 1920f; val h = 1080f
        val (big, top, bottom) = CollageLayout.tiles(w, h)
        val gap = h * CollageLayout.GAP_SHARE
        assertEquals(0f, big.left, 1e-3f); assertEquals(0f, big.top, 1e-3f); assertEquals(h, big.bottom, 1e-3f)
        assertEquals(w, top.right, 1e-3f); assertEquals(w, bottom.right, 1e-3f)
        assertEquals(0f, top.top, 1e-3f); assertEquals(h, bottom.bottom, 1e-3f)
        assertEquals(gap, top.left - big.right, 1e-3f)
        assertEquals(gap, bottom.top - top.bottom, 1e-3f)
        assertEquals(top.height, bottom.height, 1e-3f)
        assertTrue(big.width > top.width)
        assertTrue(big.right <= top.left && top.bottom <= bottom.top)
    }

    private val source = object : MediaSource<Long> {
        override suspend fun art(favOnly: Boolean) = listOf(1L, 2L, 3L)
        override suspend fun photos(favOnly: Boolean) = listOf(10L)
        override suspend fun collection(id: Long) = emptyList<Long>()
        override suspend fun recentArt(sinceMs: Long) = if (sinceMs < 1_000L) listOf(3L, 2L) else emptyList()
    }

    @Test fun newPaintingsAreTheOnesAddedInsideTheWindow() {
        val now = PlaylistBuilder.NEW_WINDOW_MS + 500L
        assertEquals(listOf(3L, 2L), runBlocking { PlaylistBuilder.build(listOf(Source(SourceType.NEW_ART)), source, now) { it } })
        val later = PlaylistBuilder.NEW_WINDOW_MS + 5_000L
        assertTrue(runBlocking { PlaylistBuilder.build(listOf(Source(SourceType.NEW_ART)), source, later) { it } }.isEmpty())
    }

    @Test fun newPaintingsAndAllPaintingsPlayEachPictureOnce() {
        val now = PlaylistBuilder.NEW_WINDOW_MS + 500L
        val list = runBlocking { PlaylistBuilder.build(listOf(Source(SourceType.NEW_ART), Source(SourceType.ALL_ART)), source, now) { it } }
        assertEquals(listOf(3L, 2L, 1L), list)
    }

    @Test fun oldSavedPresetsLoadWithTheCollageOff() {
        val old = """{"sources":[{"type":"ALL_PHOTOS","collectionId":0}],"order":"SEQUENTIAL","durationSec":20}"""
        val config = Json { ignoreUnknownKeys = true; coerceInputValues = true }.decodeFromString(PlaybackConfig.serializer(), old)
        assertFalse(config.collage)
    }
}
