package com.myframe.tv.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** One wish the family said to "Ask MyFrame", kept until the owner builds it (with Claude Code) or clears it. */
data class Idea(val at: Long, val text: String, val possible: Boolean?, val why: String?)

object IdeaList {
    const val MAX = 100

    fun encode(ideas: List<Idea>): String = buildJsonArray {
        ideas.takeLast(MAX).forEach { i ->
            add(buildJsonObject {
                put("at", i.at); put("text", i.text)
                i.possible?.let { put("possible", it) }
                i.why?.let { put("why", it) }
            })
        }
    }.toString()

    /** Anything unreadable is dropped, never thrown: a damaged list must not break the helper. */
    fun decode(text: String?): List<Idea> {
        if (text.isNullOrBlank()) return emptyList()
        val arr = runCatching { Json.parseToJsonElement(text) as? JsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val t = o["text"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Idea(
                at = (o["at"] as? JsonPrimitive)?.longOrNull ?: 0L,
                text = t.take(AssistantRouter.MAX_REPLY),
                possible = (o["possible"] as? JsonPrimitive)?.booleanOrNull,
                why = o["why"]?.jsonPrimitive?.contentOrNull,
            )
        }.takeLast(MAX)
    }

    fun add(ideas: List<Idea>, idea: Idea): List<Idea> = (ideas + idea).takeLast(MAX)
}
