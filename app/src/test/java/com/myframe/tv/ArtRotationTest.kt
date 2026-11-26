package com.myframe.tv

import com.myframe.tv.core.MediaKind
import com.myframe.tv.data.ArtUpdater
import com.myframe.tv.data.Media
import com.myframe.tv.data.UpdateProblem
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

    @Test fun theCapAllowsHundredsWithoutFloodingTheStick() {
        assertTrue(ArtUpdater.MAX_DOWNLOADED in 500..1500)
        assertTrue(ArtUpdater.MAX_PER_RUN in 10..50)
        assertTrue(ArtUpdater.LOW_SPACE_BYTES > com.myframe.tv.core.StickLimits.STORAGE_RESERVE_BYTES)
    }

    @Test fun lowSpaceOnlyAddsByReplacing() {
        val few = listOf(work(1, favorite = true), work(2))
        assertTrue(ArtUpdater.canAdd(few, lowSpace = true))
        assertEquals(false, ArtUpdater.canAdd(listOf(work(1, favorite = true)), lowSpace = true))
    }

    @Test fun classicMeansListedPainterOrOldEnough() {
        assertTrue(ArtUpdater.isClassic("Claude Monet", 1920))
        assertTrue(ArtUpdater.isClassic("Unknown Flemish master", 1520))
        assertEquals(false, ArtUpdater.isClassic("Some Modernist", 1955))
        assertEquals(false, ArtUpdater.isClassic("Anonymous", null))
    }

    @Test fun interleaveTakesFromEveryMuseumInTurn() {
        assertEquals(listOf(1, 10, 100, 2, 20, 3), ArtUpdater.interleave(listOf(listOf(1, 2, 3), listOf(10, 20), listOf(100))))
        assertTrue(ArtUpdater.interleave(emptyList<List<Int>>()).isEmpty())
    }

    @Test fun failuresMapToSomethingTheUserCanFix() {
        assertEquals(UpdateProblem.NO_INTERNET, ArtUpdater.classify(java.net.UnknownHostException("collectionapi.metmuseum.org")))
        assertEquals(UpdateProblem.NO_INTERNET, ArtUpdater.classify(java.net.SocketTimeoutException()))
        assertEquals(UpdateProblem.MUSEUMS_DOWN, ArtUpdater.classify(ArtUpdater.HttpError(503)))
        assertEquals(UpdateProblem.UNKNOWN, ArtUpdater.classify(IllegalStateException()))
        // One museum down and the others unreachable: the connection is the likelier cause.
        assertEquals(UpdateProblem.NO_INTERNET, ArtUpdater.classifyAll(listOf(ArtUpdater.HttpError(500), java.net.ConnectException())))
        assertEquals(UpdateProblem.MUSEUMS_DOWN, ArtUpdater.classifyAll(listOf(ArtUpdater.HttpError(500), ArtUpdater.HttpError(429))))
    }

    @Test fun everyProblemExplainsItsFix() {
        UpdateProblem.entries.forEach {
            assertTrue(it.title.isNotBlank())
            assertTrue(it.howToFix.contains("Retry"))
        }
        assertTrue(UpdateProblem.NO_NETWORK.needsWifi && UpdateProblem.NO_INTERNET.needsWifi)
        assertEquals(false, UpdateProblem.MUSEUMS_DOWN.needsWifi)
    }

    @Test fun worksInUserAlbumsAreProtected() {
        val victims = ArtUpdater.oldestRetirable(listOf(work(1), work(2), work(3)), 2, protectedIds = setOf(1L))
        assertEquals(listOf(2L, 3L), victims.map { it.id })
    }

    @Test fun canAddBelowTheCap() {
        assertTrue(ArtUpdater.canAdd(List(ArtUpdater.MAX_DOWNLOADED - 1) { work(it + 1L, favorite = true) }))
    }

    @Test fun atTheCapAddingNeedsSomethingRetirable() {
        val allFavourites = List(ArtUpdater.MAX_DOWNLOADED) { work(it + 1L, favorite = true) }
        assertEquals(false, ArtUpdater.canAdd(allFavourites))
        val oneFree = allFavourites.dropLast(1) + work(999L)
        assertTrue(ArtUpdater.canAdd(oneFree))
        assertEquals(false, ArtUpdater.canAdd(oneFree, protectedIds = setOf(999L)))
    }
}
