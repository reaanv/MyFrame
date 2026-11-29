package com.myframe.tv.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.myframe.tv.LocalNav
import com.myframe.tv.Screen
import com.myframe.tv.core.AssistantRouter
import com.myframe.tv.core.AssistantTarget
import com.myframe.tv.data.MediaRepository
import com.myframe.tv.graph
import com.myframe.tv.system.Apps
import com.myframe.tv.ui.kit.Glyph
import com.myframe.tv.ui.kit.LocalPalette
import com.myframe.tv.ui.kit.PillButton
import com.myframe.tv.ui.kit.ScreenScaffold
import com.myframe.tv.ui.kit.TextInputDialog
import com.myframe.tv.ui.kit.Txt
import com.myframe.tv.ui.kit.Type
import com.myframe.tv.ui.kit.rememberInitialFocus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class AskPhase { IDLE, LISTENING, THINKING, ANSWERED, PROBLEM, CONFIRM }

/**
 * "Ask MyFrame": opened by the remote's microphone button or from Settings → Devices. Listens once, shows what it
 * heard in large type, then either opens the place asked for or shows a short answer. Typing is always offered.
 */
@Composable
fun AskScreen() {
    val context = LocalContext.current
    val graph = context.graph
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val p = LocalPalette.current
    var phase by remember { mutableStateOf(AskPhase.IDLE) }
    var heard by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf("") }
    var typing by remember { mutableStateOf(false) }
    // An idea waiting for "Is this your idea?".
    var pending by remember { mutableStateOf<com.myframe.tv.core.AssistantAnswer?>(null) }
    val confirmFocus = remember { FocusRequester() }
    // True once the speech service reports a voice, even before any words arrive.
    var speaking by remember { mutableStateOf(false) }
    // Each listening attempt gets a number; callbacks from an abandoned attempt are ignored (F-008e7f0f).
    val session = remember { intArrayOf(0) }
    val voice = remember { runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false) }
    val recognizer = remember { if (voice) runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull() else null }
    DisposableEffect(Unit) { onDispose { runCatching { recognizer?.destroy() } } }

    suspend fun open(t: AssistantTarget) {
        val launched = when (t) {
            AssistantTarget.NONE, AssistantTarget.IDEA -> return
            AssistantTarget.HOME -> { while (nav.back()) Unit; true }
            AssistantTarget.ART -> { nav.show(Screen.Art); true }
            AssistantTarget.PHOTOS -> { nav.show(Screen.Photos); true }
            AssistantTarget.MIXED -> { nav.show(Screen.Mixed); true }
            AssistantTarget.ALBUMS -> { nav.show(Screen.Collections); true }
            AssistantTarget.UPLOAD -> { nav.show(Screen.Upload); true }
            AssistantTarget.SETTINGS -> { nav.show(Screen.Settings); true }
            AssistantTarget.APPS -> { nav.show(Screen.Apps); true }
            AssistantTarget.PLAY_ART, AssistantTarget.PLAY_PHOTOS -> {
                val builtin = if (t == AssistantTarget.PLAY_ART) MediaRepository.BUILTIN_ART else MediaRepository.BUILTIN_PHOTOS
                graph.repo.presets.byBuiltin(builtin)?.let { nav.show(Screen.Viewer(it.id)); true } ?: false
            }
            AssistantTarget.YOUTUBE -> Apps.launchYouTube(context).also { if (it) nav.back() }
            AssistantTarget.APPLE_MUSIC -> Apps.launchAppleMusic(context).also { if (it) nav.back() }
            AssistantTarget.YT_MUSIC -> Apps.launchYouTubeMusic(context).also { if (it) nav.back() }
        }
        if (!launched) {
            reply = "${t.label.replaceFirstChar { it.uppercase() }} isn't available on this TV box."
            phase = AskPhase.PROBLEM
        }
    }

    fun answer(question: String) {
        val q = AssistantRouter.clean(question)
        if (q.isEmpty()) return
        heard = q
        phase = AskPhase.THINKING
        scope.launch {
            val a = graph.ask.ask(q)
            reply = a.reply
            if (a.target == AssistantTarget.IDEA && !a.idea.isNullOrBlank()) {
                // An idea is never acted on straight away: the double-check below decides whether it is kept.
                pending = a
                phase = AskPhase.CONFIRM
                return@launch
            }
            phase = AskPhase.ANSWERED
            if (a.target != AssistantTarget.NONE) {
                delay(1_200)
                open(a.target)
            }
        }
    }

    /** Ends any listening attempt at once, so a result already on its way cannot run after the box is in typing mode. */
    fun openTyping() {
        session[0]++
        runCatching { recognizer?.cancel() }
        typing = true
    }

    fun listen() {
        val r = recognizer ?: run { openTyping(); return }
        heard = ""; reply = ""; speaking = false
        val mine = ++session[0]
        fun live() = mine == session[0]
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { if (live()) phase = AskPhase.LISTENING }
            override fun onBeginningOfSpeech() { if (live()) speaking = true }
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() { if (live()) phase = AskPhase.THINKING }
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
            override fun onPartialResults(partialResults: Bundle?) {
                if (!live()) return
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { heard = it }
            }
            override fun onResults(results: Bundle?) {
                if (!live()) return
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (text.isBlank()) { phase = AskPhase.PROBLEM; reply = "I didn't hear anything. Press Speak again and talk after a moment." } else answer(text)
            }
            override fun onError(error: Int) {
                if (!live()) return
                phase = AskPhase.PROBLEM
                reply = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "I didn't hear anything. Press Speak again and talk after a moment."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> "Voice needs the internet. Check the Wi-Fi, or type instead."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "MyFrame isn't allowed to use the microphone. You can type instead."
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "The microphone is busy. Press Speak again in a moment."
                    else -> "Voice didn't work this time. Press Speak again, or type instead."
                }
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        runCatching { r.cancel(); r.startListening(intent); phase = AskPhase.LISTENING }
            .onFailure { phase = AskPhase.PROBLEM; reply = "Voice didn't start. You can type instead." }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else { phase = AskPhase.PROBLEM; reply = "MyFrame needs permission to hear the remote's microphone. You can type instead." }
    }

    fun start() {
        if (recognizer == null) { openTyping(); return }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) listen()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    LaunchedEffect(Unit) { start() }

    // Some speech services end without reporting "nothing heard"; never leave the screen waiting on silence.
    // Limits: 12 s of silence before anyone speaks, 30 s for one question, 8 s for the words after speech ends (F-93b7a7ce).
    LaunchedEffect(phase, heard, speaking) {
        val wait = when {
            phase == AskPhase.LISTENING && !speaking && heard.isBlank() -> 12_000L
            phase == AskPhase.LISTENING -> 60_000L
            phase == AskPhase.THINKING && heard.isBlank() -> 8_000L
            else -> return@LaunchedEffect
        }
        delay(wait)
        session[0]++
        runCatching { recognizer?.cancel() }
        if (heard.isNotBlank() && phase == AskPhase.LISTENING) { answer(heard); return@LaunchedEffect }
        phase = AskPhase.PROBLEM
        reply = if (speaking) "I couldn't make out the words. Press Speak again, or choose Type instead."
        else "I didn't hear anything. Press Speak again and talk, or choose Type instead."
    }

    // Typing stops the microphone, so the two never compete.

    ScreenScaffold(
        "Ask MyFrame", overline = "Voice helper",
        subtitle = "Say what you want, like \"show my photos\", \"start the paintings\" or \"open YouTube\". Press Back to leave.",
        actions = {
            PillButton(if (voice) "Speak again" else "Type a question", { if (voice) start() else openTyping() }, Modifier.focusRequester(rememberInitialFocus()), primary = true, icon = Glyph.PLAY)
            if (voice) PillButton("Type instead", { openTyping() })
        },
    ) {
        val status = when (phase) {
            AskPhase.IDLE -> if (voice) "Getting ready…" else "Press OK to type your question."
            AskPhase.LISTENING -> "Listening… speak now."
            AskPhase.THINKING -> "One moment…"
            AskPhase.ANSWERED, AskPhase.PROBLEM, AskPhase.CONFIRM -> reply
        }
        val idea = pending
        if (phase == AskPhase.CONFIRM && idea != null) {
            Txt("Is this your idea?", Type.heading, Modifier.padding(top = 8.dp), color = p.muted)
            Txt("\u201C${idea.idea}\u201D", Type.title, Modifier.padding(top = 10.dp), maxLines = 3)
            if (idea.possible == false) {
                Txt("This one can't be done on this TV box" + (idea.why?.let { ": $it" } ?: "."), Type.body, Modifier.padding(top = 10.dp), color = p.accent, maxLines = 3)
            }
            val existing = idea.existing
            if (existing != null) {
                Txt("MyFrame may already do this: " + idea.reply, Type.body, Modifier.padding(top = 10.dp), color = p.accent, maxLines = 3)
            }
            Row(Modifier.padding(top = 22.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PillButton(if (idea.possible == false) "Save it anyway" else "Yes, save my idea", {
                    graph.ask.saveIdea(com.myframe.tv.core.Idea(System.currentTimeMillis(), idea.idea.orEmpty(), idea.possible, idea.why))
                    pending = null
                    reply = "Saved. Your idea is on the list, and the family will look at it soon."
                    phase = AskPhase.ANSWERED
                }, Modifier.focusRequester(confirmFocus), primary = true, icon = Glyph.CHECK)
                if (existing != null) PillButton("Open ${existing.label}", { pending = null; phase = AskPhase.ANSWERED; reply = AssistantRouter.opening(existing); scope.launch { open(existing) } })
                PillButton("No, that's not it", { pending = null; reply = "Not saved. Say your idea again whenever you like."; phase = AskPhase.ANSWERED })
            }
            LaunchedEffect(idea) { runCatching { confirmFocus.requestFocus() } }
            return@ScreenScaffold
        }
        if (heard.isNotBlank()) Txt("You said: “$heard”", Type.heading, Modifier.padding(top = 8.dp), color = p.muted, maxLines = 2)
        Txt(status, Type.title, Modifier.padding(top = 18.dp), color = if (phase == AskPhase.PROBLEM) p.accent else p.text, maxLines = 4)
        Txt("OR CHOOSE ONE", Type.overline, Modifier.padding(top = 36.dp, bottom = 10.dp), color = p.muted)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton("Show my photos", { answer("show my photos") }, icon = Glyph.PHOTO)
            PillButton("Start the paintings", { answer("start the paintings") }, icon = Glyph.FRAME)
            PillButton("Open YouTube", { answer("open youtube") }, icon = Glyph.PLAY)
            PillButton("Music", { answer("open apple music") }, icon = Glyph.NOTE)
            PillButton("Settings", { answer("open settings") }, icon = Glyph.GEAR)
        }
    }

    if (typing) {
        TextInputDialog("Type your question", "", maxLength = AssistantRouter.MAX_QUESTION, focusField = true, onDismiss = { typing = false }) { typed ->
            typing = false
            answer(typed)
        }
    }
}
