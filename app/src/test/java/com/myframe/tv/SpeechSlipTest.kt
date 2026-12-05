package com.myframe.tv

import com.myframe.tv.core.AssistantRouter
import com.myframe.tv.core.AssistantTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the TV's speech recogniser really returns: slips, extra words, and words that only look like commands. */
class SpeechSlipTest {
    private fun local(q: String) = AssistantRouter.local(q)?.target

    @Test fun aSlippedDestinationWordStillOpensItsScreen() {
        assertEquals(AssistantTarget.PHOTOS, local("show my pictuers"))
        assertEquals(AssistantTarget.PHOTOS, local("show my photoes"))
        assertEquals(AssistantTarget.ART, local("show the paintngs"))
        assertEquals(AssistantTarget.SETTINGS, local("open setings"))
    }

    /** Both were heard from the family's remote on 2026-12-01 and were not understood as places. */
    @Test fun phrasesHeardOnTheTvOpenAScreen() {
        assertEquals(AssistantTarget.PHOTOS, local("get to make photo"))
        assertEquals(AssistantTarget.MIXED, local("how to get the mix images"))
    }

    @Test fun lookAlikeWordsAreNotReadAsCommands() {
        assertNull(local("this is broken and needs to be fixed"))
        assertNull(local("how do I order a pizza"))
        assertNull(local("move it over there"))
        assertNull(local("how much do they charge"))
        assertEquals(AssistantTarget.PHOTOS, local("move my photos"))
    }

    /** F-68d4e379: a real word one letter away from a destination is not a request to go there. */
    @Test fun aSlipIsOnlyForgivenInACommand() {
        assertNull(local("what is a photon"))
        assertNull(local("who was pointing"))
        assertNull(local("what do photons look like"))
        assertNull(local("show me a photon"))
        assertTrue(AssistantRouter.leaveToAi("what is a gallery"))
    }

    /** F-984a6633: with the AI available, an unfamiliar word means the AI judges it; slips and plain commands stay local. */
    @Test fun unfamiliarWordsAreLeftToTheAiWhenItIsThere() {
        assertTrue(AssistantRouter.leaveToAi("show weather on my photos"))
        assertFalse(AssistantRouter.leaveToAi("show my pictuers"))
        assertFalse(AssistantRouter.leaveToAi("show my photos"))
        assertFalse(AssistantRouter.leaveToAi("get to make photo"))
    }

    /** Found in review: ordinary "I want ... a" requests were filed as new ideas and opened nothing. */
    @Test fun plainRequestsPhrasedAsAWantAreNotIdeas() {
        assertEquals(AssistantTarget.YOUTUBE, local("I want to watch a movie"))
        assertEquals(AssistantTarget.PLAY_ART, local("I'd like a slideshow of paintings"))
        assertEquals(AssistantTarget.PHOTOS, local("I want to see a picture of mum"))
        assertEquals(AssistantTarget.PHOTOS, local("I want another picture"))
        assertEquals(AssistantTarget.IDEA, local("I want a weather clock"))
    }

    /** Found in review: stopping, negating or asking about what is on screen must not navigate. */
    @Test fun requestsThatAreNotAboutGoingSomewhereDoNotNavigate() {
        for (q in listOf("close youtube", "stop the pictures", "next picture", "don't play the photos", "turn off the video",
            "who painted this picture", "tell me about this picture")) assertNull(q, local(q))
        assertEquals(AssistantTarget.UPLOAD, local("how do I add photos"))
    }

    @Test fun politeRequestsWithAFamilyWordOfferThePlace() {
        val a = AssistantRouter.local("can you show grandma's photos")
        assertEquals(AssistantTarget.PHOTOS, a?.existing ?: a?.target)
    }

    /** F-984a6633: without the AI, an uncertain match is offered, never opened by itself. */
    @Test fun withoutTheAiAnUncertainMatchIsOnlyOffered() {
        val a = AssistantRouter.withoutAi("show weather on my photos")
        assertEquals(AssistantTarget.IDEA, a?.target)
        assertEquals(AssistantTarget.PHOTOS, a?.existing)
        assertEquals(AssistantTarget.ART, AssistantRouter.withoutAi("what is a gallery")?.existing)
        assertEquals(AssistantTarget.PHOTOS, AssistantRouter.withoutAi("show my pictuers")?.target)
        assertEquals(AssistantTarget.PHOTOS, AssistantRouter.withoutAi("where are my photos")?.target)
        assertNull(AssistantRouter.withoutAi("close youtube"))
    }

    /** F-286f1021, F-dbdf5125, F-270897f5: a slip keeps its destination, in longer and polite requests too. */
    @Test fun aSlipKeepsTheSameDestinationAsTheRightSpelling() {
        assertEquals(AssistantTarget.YT_MUSIC, local("open youtub music"))
        assertEquals(AssistantTarget.YT_MUSIC, AssistantRouter.withoutAi("open youtub music")?.target)
        assertEquals(AssistantTarget.PLAY_ART, AssistantRouter.withoutAi("I'd like a slideshow of paintngs")?.target)
        assertEquals(AssistantTarget.PHOTOS, AssistantRouter.withoutAi("can you show my pictuers")?.target)
        assertEquals(AssistantTarget.IDEA, local("could you show the weather on my pictuers"))
    }

    @Test fun otherWordsForPicturesWork() {
        assertEquals(AssistantTarget.PHOTOS, local("show my pics"))
        assertEquals(AssistantTarget.PHOTOS, local("I want to see my memories"))
        assertEquals(AssistantTarget.PLAY_PHOTOS, local("play my selfies"))
        assertEquals(AssistantTarget.YOUTUBE, local("play a movie"))
        assertEquals(AssistantTarget.ART, local("open the museum"))
    }

    @Test fun wishesWithUnfamiliarWordsAreStillOnlyOffered() {
        val a = AssistantRouter.local("could you show the weather on my pictuers")
        assertEquals(AssistantTarget.IDEA, a?.target)
        assertEquals(AssistantTarget.PHOTOS, a?.existing)
    }
}
