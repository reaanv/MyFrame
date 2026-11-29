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

    @Test fun theListIsCapped() {
        var l = emptyList<Idea>()
        repeat(IdeaList.MAX + 10) { l = IdeaList.add(l, Idea(it.toLong(), "idea $it", null, null)) }
        assertEquals(IdeaList.MAX, l.size)
        assertEquals("idea ${IdeaList.MAX + 9}", l.last().text)
        assertFalse(l.any { it.text == "idea 0" })
    }
}
