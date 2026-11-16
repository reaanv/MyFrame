package com.myframe.tv

import com.myframe.tv.core.MediaKind
import com.myframe.tv.data.ArtUpdater
import com.myframe.tv.data.Media
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtRotationTest {
    private fun work(id: Long, favorite: Boolean = false) =
        Media(id = id, kind = MediaKind.ART, title = "t$id", uri = "/files/$id.jpg", width = 10, height = 10, favorite = favorite, sha256 = "s$id")

    @Test fun retiresTheOldestFirst() {
        val victims = ArtUpdater.oldestRetirable(listOf(work(5), work(2), work(9), work(1)), 2)
        assertEquals(listOf(1L, 2L), victims.map { it.id })
    }

    @Test fun neverRetiresAFavourite() {
        val victims = ArtUpdater.oldestRetirable(listOf(work(1, favorite = true), work(2), work(3)), 2)
        assertEquals(listOf(2L, 3L), victims.map { it.id })
    }

    @Test fun retiresNothingWhenOnlyFavouritesRemain() {
        assertTrue(ArtUpdater.oldestRetirable(listOf(work(1, true), work(2, true)), 3).isEmpty())
    }

    @Test fun nonPositiveCountsRetireNothing() {
        assertTrue(ArtUpdater.oldestRetirable(listOf(work(1)), 0).isEmpty())
        assertTrue(ArtUpdater.oldestRetirable(listOf(work(1)), -4).isEmpty())
    }

    @Test fun theCapLeavesRoomOnASmallStick() {
        assertTrue(ArtUpdater.MAX_DOWNLOADED in 100..200)
        assertTrue(ArtUpdater.MAX_PER_RUN in 1..20)
    }
}
