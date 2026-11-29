package com.myframe.tv

import com.myframe.tv.core.AssistantRouter
import com.myframe.tv.core.AssistantTarget
import com.myframe.tv.core.Idea
import com.myframe.tv.core.IdeaList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdeaTest {
    @Test fun wishesBecomeIdeasNotNavigation() {
        val a = AssistantRouter.local("I wish MyFrame could show the weather on the photos")
        assertEquals(AssistantTarget.IDEA, a?.target)
        assertEquals("I wish MyFrame could show the weather on the photos", a?.idea)
        assertEquals(AssistantTarget.IDEA, AssistantRouter.local("can you add a birthday reminder feature")?.target)
        // Ordinary requests are unchanged.
        assertEquals(AssistantTarget.PHOTOS, AssistantRouter.local("where are my photos")?.target)
    }

    @Test fun aiIdeasNeedTheIdeaTextAndKeepTheVerdict() {
        val ok = AssistantRouter.parse("""{"target":"idea","reply":"Nice idea!","idea":"Show the weather in a corner of the photos.","possible":true}""")
        assertEquals("Show the weather in a corner of the photos.", ok?.idea)
        assertEquals(true, ok?.possible)
        assertNull(ok?.why)
        val no = AssistantRouter.parse("""{"target":"idea","reply":"Hmm","idea":"Make the TV cook dinner.","possible":false,"why":"A TV box cannot control a kitchen."}""")
        assertEquals(false, no?.possible)
        assertEquals("A TV box cannot control a kitchen.", no?.why)
        assertNull(AssistantRouter.parse("""{"target":"idea","reply":"ok"}"""))
    }

    @Test fun theIdeaListSurvivesARoundTripAndBadData() {
        val list = listOf(Idea(1L, "Show the weather", true, null), Idea(2L, "Cook dinner", false, "Not a kitchen"))
        assertEquals(list, IdeaList.decode(IdeaList.encode(list)))
        assertTrue(IdeaList.decode("not json").isEmpty())
        assertTrue(IdeaList.decode(null).isEmpty())
        assertEquals(1, IdeaList.decode("""[{"text":"ok"},{"nope":1},5]""").size)
    }

    /** F-2b9f2d6a: other ways of wishing are ideas too, before any destination word. */
    @Test fun moreWishPhrasingsAreIdeas() {
        assertEquals(AssistantTarget.IDEA, AssistantRouter.local("I would like a weather clock on my photos")?.target)
        assertEquals(AssistantTarget.IDEA, AssistantRouter.local("is it possible to show birthdays")?.target)
        assertEquals(AssistantTarget.IDEA, AssistantRouter.local("we want an extra button for the news")?.target)
        assertEquals(AssistantTarget.PHOTOS, AssistantRouter.local("I want to see my photos")?.target)
        assertEquals(AssistantTarget.SETTINGS, AssistantRouter.local("can you make the pictures dimmer")?.target)
    }

    /** F-2b9f2d6a: polite or capability questions are left to the AI to classify when it is available. */
    @Test fun politeQuestionsAreClassifiedByTheAi() {
        assertTrue(AssistantRouter.needsClassification("Could you show the weather on my photos?"))
        assertTrue(AssistantRouter.needsClassification("what if the clock showed the date"))
        assertFalse(AssistantRouter.needsClassification("show my photos"))
        assertFalse(AssistantRouter.needsClassification("start the paintings"))
    }

    /** F-2b9f2d6a: anything beyond plain command words is never opened directly; the screen is only offered. */
    @Test fun unfamiliarWordsAreNeverOpenedDirectly() {
        for (q in listOf("I would like weather on my photos", "I want weather on my photos", "Could you show the weather on my photos?")) {
            val a = AssistantRouter.local(q)
            assertEquals(q, AssistantTarget.IDEA, a?.target)
            assertEquals(q, AssistantTarget.PHOTOS, a?.existing)
        }
        assertEquals(AssistantTarget.PHOTOS, AssistantRouter.local("show my family pictures")?.target)
        assertNull(AssistantRouter.local("show my family pictures")?.existing)
    }

    /** F-2b9f2d6a: with the AI available, longer requests are understood by it, not by keyword matching. */
    @Test fun longerRequestsAreLeftToTheAi() {
        assertTrue(AssistantRouter.leaveToAi("I want my photos to change with the music"))
        assertTrue(AssistantRouter.leaveToAi("I would like my photos to change with the music"))
        assertFalse(AssistantRouter.leaveToAi("show my photos"))
        assertFalse(AssistantRouter.leaveToAi("open YouTube"))
        assertFalse(AssistantRouter.leaveToAi("start the art slideshow"))
    }

    /** F-e7907fda: an accepted idea keeps all its text through storage. */
    @Test fun longIdeasKeepTheirTextThroughStorage() {
        val long = "I wish " + "x".repeat(AssistantRouter.MAX_IDEA)
        val idea = AssistantRouter.local(long)!!.idea!!
        assertEquals(AssistantRouter.MAX_IDEA, idea.length)
        val stored = IdeaList.decode(IdeaList.encode(listOf(Idea(1L, idea, null, null))))
        assertEquals(idea, stored.single().text)
    }

    /** F-51f06b30: a damaged entry is skipped, the rest still load. */
    @Test fun damagedEntriesAreSkippedOneByOne() {
        val list = IdeaList.decode("""[{"text":{"x":1}},{"text":"kept","why":[1,2]},{"text":"also kept","at":"soon"}]""")
        assertEquals(listOf("kept", "also kept"), list.map { it.text })
    }

    @Test fun theListIsCapped() {
        var l = emptyList<Idea>()
        repeat(IdeaList.MAX + 10) { l = IdeaList.add(l, Idea(it.toLong(), "idea $it", null, null)) }
        assertEquals(IdeaList.MAX, l.size)
        assertEquals("idea ${IdeaList.MAX + 9}", l.last().text)
        assertFalse(l.any { it.text == "idea 0" })
    }
}
