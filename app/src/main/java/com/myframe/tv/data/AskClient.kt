package com.myframe.tv.data

import android.content.Context
import com.myframe.tv.core.AssistantAnswer
import com.myframe.tv.core.AssistantRouter
import com.myframe.tv.core.AssistantTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * "Ask MyFrame": everyday requests are matched on the box ([AssistantRouter.local]); anything else goes to an
 * NVIDIA-hosted model. The key lives only in this app's private storage. It is never logged, never shown, and is
 * not part of the app's code, so the published APK carries no key.
 */
class AskClient(private val context: Context) {
    private val prefs = context.getSharedPreferences("assistant", Context.MODE_PRIVATE)

    val hasKey: Boolean get() = !prefs.getString(KEY, null).isNullOrBlank()

    fun setKey(value: String?) {
        val v = value?.trim().orEmpty()
        prefs.edit().apply { if (looksLikeKey(v)) putString(KEY, v) else remove(KEY) }.apply()
    }

    /**
     * Takes a key copied with adb into Android/data/com.myframe.tv/files/inbox/ai-key.txt, stores it privately and
     * deletes the file, so the key does not stay on shared storage. Returns true when a key was taken.
     */
    fun adoptKeyFromInbox(): Boolean {
        val dir = context.getExternalFilesDir("inbox") ?: return false
        val file = File(dir, INBOX_FILE)
        if (!file.isFile) return false
        val v = runCatching { file.readText().trim() }.getOrDefault("")
        // The shared-storage copy must not outlive this call: wipe it first, then delete it.
        runCatching { file.writeText("") }
        val removed = file.delete() || !file.exists()
        if (!removed) android.util.Log.w("MyFrame", "Helper key file could not be deleted from the inbox; its contents were wiped")
        if (!looksLikeKey(v)) return false
        setKey(v)
        return removed
    }

    /** Never throws: network problems become a plain answer that tells the viewer what to say instead. */
    suspend fun ask(question: String): AssistantAnswer {
        val q = AssistantRouter.clean(question)
        if (q.isEmpty()) return AssistantAnswer(AssistantTarget.NONE, "I didn't catch that. Please try again.")
        val local = AssistantRouter.local(q)
        val key = prefs.getString(KEY, null)?.takeIf { it.isNotBlank() }
        // Ideas go to the AI when it is available, so the wish is rewritten clearly and judged; everything else local stays local.
        val classify = key != null && AssistantRouter.leaveToAi(q)
        if (local != null && key != null && !classify && local.target != AssistantTarget.IDEA) return local
        if (key == null) return AssistantRouter.withoutAi(q) ?: AssistantAnswer(AssistantTarget.NONE, "I can help with things like \"show my photos\", \"start the paintings\" or \"open YouTube\".")
        for (model in MODELS) {
            val answer = withContext(Dispatchers.IO) { runCatching { call(model, key, q) }.getOrNull() } ?: continue
            // A wish stays an idea whatever the AI answers: a suggested screen is only offered, after confirmation (F-74eda5a5).
            if (local?.target == AssistantTarget.IDEA && answer.target != AssistantTarget.IDEA) {
                // A plain answer (no action) to a question that only looked like a wish is safe to show as it is.
                if (answer.target == AssistantTarget.NONE && local.existing != null) return answer
                val offer = answer.target.takeIf { it != AssistantTarget.NONE }
                return local.copy(reply = answer.reply.ifBlank { local.reply }, existing = offer)
            }
            return answer
        }
        return AssistantRouter.withoutAi(q) ?: AssistantAnswer(AssistantTarget.NONE, "I can't reach the internet helper right now. Try \"show my photos\" or \"start the paintings\".")
    }

    private fun call(model: String, key: String, question: String): AssistantAnswer? {
        val body = buildJsonObject {
            put("model", model)
            put("temperature", 0.2)
            put("max_tokens", 200)
            putJsonArray("messages") {
                addJsonObject { put("role", "system"); put("content", AssistantRouter.systemPrompt()) }
                addJsonObject { put("role", "user"); put("content", question) }
            }
        }.toString()
        val c = URL(ENDPOINT).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            // Short enough that both models fit inside the voice pill's 20 second wait.
            c.connectTimeout = 4_000
            c.readTimeout = 5_000
            c.doOutput = true
            c.setRequestProperty("Authorization", "Bearer $key")
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
            if (c.responseCode !in 200..299) return null
            val text = c.inputStream.use { it.readBytes().decodeToString() }
            val content = (Json.parseToJsonElement(text) as? JsonObject)?.get("choices")?.jsonArray?.firstOrNull()
                ?.jsonObject?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull ?: return null
            return AssistantRouter.parse(content)
        } finally {
            c.disconnect()
        }
    }

    /** The family's saved ideas, oldest first. */
    fun ideas(): List<com.myframe.tv.core.Idea> = runCatching { com.myframe.tv.core.IdeaList.decode(prefs.getString(IDEAS, null)) }.getOrDefault(emptyList())

    fun saveIdea(idea: com.myframe.tv.core.Idea) {
        prefs.edit().putString(IDEAS, com.myframe.tv.core.IdeaList.encode(com.myframe.tv.core.IdeaList.add(ideas(), idea))).apply()
    }

    fun clearIdeas() { prefs.edit().remove(IDEAS).apply() }

    companion object {
        private const val KEY = "nimKey"
        private const val IDEAS = "ideas"
        const val INBOX_FILE = "ai-key.txt"
        const val ENDPOINT = "https://integrate.api.nvidia.com/v1/chat/completions"

        /** Fast small model first (about half a second); the larger one only if the first fails. */
        val MODELS = listOf("nvidia/nemotron-3.5-bolt-e4b", "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning")

        fun looksLikeKey(v: String): Boolean = v.length in 20..200 && v.none { it.isWhitespace() }
    }
}
