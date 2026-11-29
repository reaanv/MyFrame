package com.myframe.tv

import com.myframe.tv.core.AssistantRouter
import com.myframe.tv.core.AssistantTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantRouterTest {
    private fun local(q: String) = AssistantRouter.local(q)?.target

    @Test fun everydayQuestionsAreAnsweredWithoutTheAi() {
        assertEquals(AssistantTarget.PHOTOS, local("Where are my photos?"))
        assertEquals(AssistantTarget.PLAY_PHOTOS, local("play my family pictures"))
        assertEquals(AssistantTarget.ART, local("where are the paintings"))
        assertEquals(AssistantTarget.PLAY_ART, local("Start the art slideshow"))
        assertEquals(AssistantTarget.SETTINGS, local("open settings"))
        assertEquals(AssistantTarget.ALBUMS, local("show my albums"))
        assertEquals(AssistantTarget.HOME, local("go home"))
        assertEquals(AssistantTarget.APPS, local("where are the other apps"))
        assertEquals(AssistantTarget.MIXED, local("mix photos and paintings"))
    }

    @Test fun musicAndVideoAppsAreToldApart() {
        assertEquals(AssistantTarget.YT_MUSIC, local("play youtube music"))
        assertEquals(AssistantTarget.APPLE_MUSIC, local("open apple music"))
        assertEquals(AssistantTarget.YOUTUBE, local("I want to watch YouTube"))
        assertEquals(AssistantTarget.UPLOAD, local("how do I send photos from my phone"))
    }

    /** F-c27d6c03: a question about slideshow settings must not start the slideshow. */
    @Test fun settingsQuestionsOpenSettingsInsteadOfPlaying() {
        assertEquals(AssistantTarget.SETTINGS, local("how do I change the slideshow speed for my photos"))
        assertEquals(AssistantTarget.SETTINGS, local("make the paintings change slower"))
        assertEquals(AssistantTarget.SETTINGS, local("can the pictures be dimmer at night"))
        assertEquals(AssistantTarget.PLAY_ART, local("start the paintings"))
        assertEquals(AssistantTarget.PLAY_PHOTOS, local("play my photos"))
    }

    @Test fun unclearQuestionsGoToTheAi() {
        assertNull(local("what is the weather like"))
        assertNull(local(""))
        assertNull(local("   "))
    }

    @Test fun validAiRepliesAreAccepted() {
        val a = AssistantRouter.parse("""Sure! {"target":"play_photos","reply":"Here are your photos."} hope that helps""")
        assertEquals(AssistantTarget.PLAY_PHOTOS, a?.target)
        assertEquals("Here are your photos.", a?.reply)
        val b = AssistantRouter.parse("""{"target":"none","reply":"Van Gogh painted The Starry Night in 1889."}""")
        assertEquals(AssistantTarget.NONE, b?.target)
    }

    @Test fun unknownOrBrokenAiRepliesAreRejected() {
        assertNull(AssistantRouter.parse("""{"target":"delete_everything","reply":"ok"}"""))
        assertNull(AssistantRouter.parse("no json here"))
        assertNull(AssistantRouter.parse("""{"target":"none"}"""))
        assertNull(AssistantRouter.parse("""{"target": 5}"""))
    }

    @Test fun aMissingReplyGetsAPlainOne() {
        assertEquals("Opening Settings.", AssistantRouter.parse("""{"target":"settings"}""")?.reply)
    }

    @Test fun longRepliesAndQuestionsAreCapped() {
        val long = "x".repeat(1000)
        assertTrue(AssistantRouter.parse("""{"target":"none","reply":"$long"}""")!!.reply.length <= AssistantRouter.MAX_REPLY)
        assertTrue(AssistantRouter.clean(long).length <= AssistantRouter.MAX_QUESTION)
    }

    @Test fun thePromptListsEveryPlace() {
        val p = AssistantRouter.systemPrompt()
        AssistantTarget.entries.forEach { assertTrue(it.id, p.contains("- ${it.id}:")) }
    }
}
