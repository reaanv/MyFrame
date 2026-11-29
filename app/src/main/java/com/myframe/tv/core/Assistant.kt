package com.myframe.tv.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Everywhere "Ask MyFrame" can take you. The AI may only pick one of these ids; anything else is ignored. */
enum class AssistantTarget(val id: String, val label: String, val about: String) {
    HOME("home", "Home", "the main menu with all the tiles"),
    ART("art", "Art Mode", "the gallery of all the paintings, to browse or pick one"),
    PLAY_ART("play_art", "the painting slideshow", "start the paintings full screen straight away"),
    PHOTOS("photos", "My Photos", "the owner's own photographs, to browse or pick one"),
    PLAY_PHOTOS("play_photos", "the photo slideshow", "start the owner's photographs full screen straight away"),
    MIXED("mixed", "Mixed", "slideshows of paintings and photographs together"),
    ALBUMS("albums", "Albums", "collections of pictures the owner arranged"),
    UPLOAD("upload", "Add photos from your phone", "a QR code and PIN for sending photos from a phone"),
    SETTINGS("settings", "Settings", "frames, slideshow speed, dimming, startup, time format"),
    APPS("apps", "All Apps", "every other app installed on the TV box"),
    YOUTUBE("youtube", "YouTube", "watch videos"),
    APPLE_MUSIC("apple_music", "Apple Music", "listen to music through Sala Sound"),
    YT_MUSIC("yt_music", "YouTube Music", "listen to music on YouTube Music"),
    IDEA("idea", "your idea", "they wish MyFrame could do something new or work differently (a new feature); write their wish as a request"),
    NONE("none", "", "stay here and just answer the question"),
    ;

    companion object {
        fun byId(id: String?): AssistantTarget? = id?.trim()?.lowercase()?.let { v -> entries.firstOrNull { it.id == v } }
    }
}

/**
 * [idea] is the wish rewritten as one clear sentence (only for [AssistantTarget.IDEA]); [possible] is the AI's judgement
 * of whether it can be done on this TV box (null when unknown), [why] its reason when it cannot.
 */
data class AssistantAnswer(
    val target: AssistantTarget,
    val reply: String,
    val idea: String? = null,
    val possible: Boolean? = null,
    val why: String? = null,
    /** For an idea that MyFrame may already do: the place that does it, offered (never opened) after confirmation. */
    val existing: AssistantTarget? = null,
)

/**
 * Turns a spoken or typed question into a place to go. Common requests are matched here, instantly and offline;
 * only the rest is sent to the AI, whose reply is accepted only if it names one of [AssistantTarget].
 */
object AssistantRouter {
    const val MAX_QUESTION = 300
    const val MAX_REPLY = 240

    /** One limit for an idea everywhere: routing, confirmation and storage (F-e7907fda). */
    const val MAX_IDEA = MAX_QUESTION

    private val playWords = setOf("play", "start", "begin", "slideshow", "slide", "run", "put")

    /**
     * Words of plain command language. A question made only of these may open a screen straight away; any other word
     * ("weather", "birthdays") means it may be a wish, so it is never acted on without a check (F-2b9f2d6a).
     */
    private val known = (
        "i me my mine we our us you your the a an to on in of for and with from at please can could would will want like " +
        "d let s see show open play start go take put watch listen where are is how do what it this that some all now back " +
        "up get give turn switch look view display find them there here again just too also be am more other " +
        "family pictures picture photo photos art painting paintings gallery artwork artworks slideshow slide run begin " +
        "music song songs apple sala sound youtube yt video videos settings setting options album albums collection collections " +
        "mixed mix both apps app applications home main menu screen upload send phone qr pin change adjust speed faster slower " +
        "timing longer shorter dim dimmer dimming brightness brighter darker clock frame frames border borders " +
        "make night day evening morning little bit lot much so very when time"
        ).split(' ').toSet()

    fun clean(question: String): String = question.replace(Regex("\\s+"), " ").trim().take(MAX_QUESTION)

    /** A match for everyday requests, or null when the question needs the AI. */
    fun local(question: String): AssistantAnswer? {
        val q = " " + clean(question).lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ") + " "
        if (q.isBlank()) return null
        fun has(vararg words: String) = words.any { q.contains(" $it ") }
        val play = playWords.any { q.contains(" $it ") }
        // A wish for something new is kept as an idea, never treated as "open that screen" (F-2b9f2d6a). It is checked before
        // any destination word, so "I would like a weather clock" is an idea, not Settings.
        val strongWish = has(
            "feature", "features", "can you add", "please add", "could you add", "i wish", "it would be nice", "would be nice",
            "would be great", "new button", "new option", "an idea", "my idea", "is it possible", "make it possible",
            "should be able", "can myframe", "could myframe",
        )
        // "I would like a…", "we want an extra…": asking for a thing, unlike "I want to see my photos".
        val softWish = has("i would like", "i d like", "i want", "we want", "we would like", "can you make", "could you make") &&
            has("a", "an", "new", "extra", "another")
        if (strongWish || softWish) return AssistantAnswer(AssistantTarget.IDEA, "Here is your idea.", idea = clean(question).take(MAX_IDEA))
        val target = when {
            has("youtube music", "yt music") -> AssistantTarget.YT_MUSIC
            has("apple music", "sala sound", "sala") -> AssistantTarget.APPLE_MUSIC
            has("youtube", "video", "videos") -> AssistantTarget.YOUTUBE
            has("upload", "send", "qr", "pin") || (has("phone") && has("photo", "photos", "picture", "pictures")) -> AssistantTarget.UPLOAD
            has("settings", "setting", "options") -> AssistantTarget.SETTINGS
            // Questions about changing how things look or run belong in Settings, even when they mention photos or a slideshow.
            has("change", "adjust", "speed", "faster", "slower", "timing", "longer", "shorter", "dim", "dimmer", "dimming",
                "brightness", "brighter", "darker", "clock", "frame", "frames", "border", "borders") -> AssistantTarget.SETTINGS
            has("album", "albums", "collection", "collections") -> AssistantTarget.ALBUMS
            has("mixed", "mix", "both") -> AssistantTarget.MIXED
            has("apps", "app", "applications") -> AssistantTarget.APPS
            has("photo", "photos", "pictures", "picture", "family") -> if (play) AssistantTarget.PLAY_PHOTOS else AssistantTarget.PHOTOS
            has("art", "painting", "paintings", "gallery", "artwork", "artworks") -> if (play) AssistantTarget.PLAY_ART else AssistantTarget.ART
            has("home", "main menu", "menu", "start screen") -> AssistantTarget.HOME
            else -> null
        } ?: return null
        // Not plain command language: offer the screen on the double-check instead of opening it.
        val words = q.trim().split(' ').filter { it.isNotEmpty() }
        if (words.any { it !in known }) return AssistantAnswer(AssistantTarget.IDEA, "Here is your idea.", idea = clean(question).take(MAX_IDEA), existing = target)
        return AssistantAnswer(target, opening(target))
    }

    /**
     * Polite or "what if" questions ("could you show the weather on my photos?") may be a wish rather than a place to
     * go, so with the AI available they are classified by it instead of being matched here (F-2b9f2d6a).
     */
    fun needsClassification(question: String): Boolean {
        val q = " " + clean(question).lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ") + " "
        return listOf("could you", "can you", "would you", "will you", "is there a way", "how about", "what if", "is it possible")
            .any { q.contains(" $it ") }
    }

    /** Longest request still matched on the box when the AI is available; anything longer is left to the AI to understand. */
    const val DIRECT_WORDS = 5

    fun wordCount(question: String): Int =
        clean(question).lowercase().replace(Regex("[^a-z0-9 ]"), " ").split(' ').count { it.isNotBlank() }

    /** With the AI available, only short direct commands ("show my photos", "open YouTube") are matched here (F-2b9f2d6a). */
    fun leaveToAi(question: String): Boolean = needsClassification(question) || wordCount(question) > DIRECT_WORDS

    fun opening(t: AssistantTarget): String = when (t) {
        AssistantTarget.PLAY_ART, AssistantTarget.PLAY_PHOTOS -> "Starting ${t.label}."
        AssistantTarget.NONE, AssistantTarget.IDEA -> ""
        else -> "Opening ${t.label}."
    }

    /** Instructions for the AI: the places it may choose from, and the exact reply format. */
    fun systemPrompt(): String = buildString {
        append("You are the helper inside MyFrame, a TV app that shows paintings and family photos. The person asking may be elderly; ")
        append("be warm, simple and brief. Decide where they want to go. Reply with ONLY one JSON object, no other text: ")
        append("{\"target\":\"<id>\",\"reply\":\"<one short friendly sentence>\"}. Valid ids:\n")
        AssistantTarget.entries.forEach { append("- ").append(it.id).append(": ").append(it.about).append('\n') }
        append("If they ask a general question that is not about these places, use \"none\" and answer it in one or two short sentences. ")
        append("If they wish MyFrame could do something new, use \"idea\" and add \"idea\": their wish as one clear sentence starting with a verb, ")
        append("\"possible\": true if a picture-frame app on a small Android TV box with internet could do it, otherwise false, ")
        append("and \"why\": one short plain reason when it is false. If what they want already exists, use that place instead and say so. ")
        append("Never invent other ids. Never ask for personal details.")
    }

    /** Reads the AI's reply. Returns null for anything that is not a valid answer, so the caller can fall back. */
    fun parse(text: String): AssistantAnswer? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val obj = runCatching { Json.parseToJsonElement(text.substring(start, end + 1)) as? JsonObject }.getOrNull() ?: return null
        val target = AssistantTarget.byId(obj["target"]?.jsonPrimitive?.contentOrNull) ?: return null
        val reply = obj["reply"]?.jsonPrimitive?.contentOrNull?.replace(Regex("\\s+"), " ")?.trim()?.take(MAX_REPLY).orEmpty()
        if (target == AssistantTarget.NONE && reply.isEmpty()) return null
        if (target == AssistantTarget.IDEA) {
            val idea = obj["idea"]?.jsonPrimitive?.contentOrNull?.replace(Regex("\\s+"), " ")?.trim()?.take(MAX_IDEA)
            if (idea.isNullOrEmpty()) return null
            val possible = (obj["possible"] as? JsonPrimitive)?.booleanOrNull
            val why = obj["why"]?.jsonPrimitive?.contentOrNull?.replace(Regex("\\s+"), " ")?.trim()?.take(MAX_REPLY)?.takeIf { it.isNotEmpty() }
            return AssistantAnswer(target, reply.ifEmpty { "Here is your idea." }, idea, possible, if (possible == false) why else null)
        }
        return AssistantAnswer(target, reply.ifEmpty { opening(target) })
    }
}
