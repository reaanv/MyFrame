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
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import com.myframe.tv.ui.kit.Glyph
import com.myframe.tv.ui.kit.GlyphIcon
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.myframe.tv.LocalNav
import com.myframe.tv.Nav
import com.myframe.tv.Screen
import com.myframe.tv.core.AssistantAnswer
import com.myframe.tv.core.AssistantRouter
import com.myframe.tv.core.AssistantTarget
import com.myframe.tv.data.MediaRepository
import com.myframe.tv.graph
import com.myframe.tv.system.Apps
import com.myframe.tv.ui.kit.Txt
import com.myframe.tv.ui.kit.Type
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Shared between the activity's key handling and the island. Back and OK are caught in the activity so a slideshow's
 * own key handling cannot swallow them while the popup is showing.
 */
internal object AskIslandBus {
    var visible by mutableStateOf(false)
    var closeRequests by mutableIntStateOf(0)
    var okRequests by mutableIntStateOf(0)
    /** True when OK means something to the popup: stop listening, send, or try again. */
    var acceptsOk by mutableStateOf(false)
}

private enum class IslandPhase { HIDDEN, LISTENING, REVIEW, THINKING, ANSWERED, PROBLEM }

private const val BAR_COUNT = 48
private const val SAMPLE_MS = 70f
private const val REST = 0.12f

private val Red = Color(0xFFF87171)
private val PanelBg = Color(0xF2101013)
private val Ink = Color(0xFFF5F2EC)
private val Muted = Color(0xFF9C978E)

private fun formatTime(seconds: Int) = "%02d:%02d".format(seconds / 60, seconds % 60)

/** Squeezes a whole take into [BAR_COUNT] bars, keeping each slice's peak. */
private fun condense(take: List<Float>): FloatArray {
    if (take.isEmpty()) return FloatArray(BAR_COUNT) { 0.25f + 0.5f * kotlin.math.abs(kotlin.math.sin(it * 0.55f) * kotlin.math.cos(it * 0.21f)) }
    return FloatArray(BAR_COUNT) { i ->
        val from = (i.toFloat() / BAR_COUNT * take.size).toInt()
        val to = maxOf(from + 1, ((i + 1).toFloat() / BAR_COUNT * take.size).toInt())
        var peak = REST
        for (j in from until minOf(to, take.size)) peak = maxOf(peak, take[j])
        peak
    }
}

/** Speech-like level for speech services that report no volume: about four or five syllables a second. */
private fun syllableLevel(ms: Float): Float {
    val t = ms / 1000f
    return 0.2f + 0.7f * kotlin.math.abs(kotlin.math.sin(t * Math.PI.toFloat() * 4.4f + kotlin.math.sin(t * 1.7f) * 2f))
}

/**
 * A small notch at the top of every screen except the slideshows (Art, Photos and Mixed playing full screen).
 * The remote's microphone button grows it into a voice pill, like Wispr Flow: live bars that move with your voice,
 * a timer, the words heard so far, and Discard (Back) and Send (OK) from the start. Send turns it into three
 * small dots while the answer is worked out; then the answer shows and the pill shrinks back into the notch.
 * [trigger] goes up for each microphone press; [idleVisible] is false while a slideshow is playing.
 */
@Composable
fun AskIsland(trigger: Int, idleVisible: Boolean) {
    val context = LocalContext.current
    val graph = context.graph
    val nav = LocalNav.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    fun inFront() = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    val scope = rememberCoroutineScope()
    var phase by remember { mutableStateOf(IslandPhase.HIDDEN) }
    var heard by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf("") }
    var speaking by remember { mutableStateOf(false) }
    var level by remember { mutableFloatStateOf(0f) }
    var rmsSeen by remember { mutableStateOf(false) }
    var seconds by remember { mutableIntStateOf(0) }
    var takeId by remember { mutableIntStateOf(0) }
    var frame by remember { mutableIntStateOf(0) }
    var scroll by remember { mutableFloatStateOf(0f) }
    var lastSample by remember { mutableFloatStateOf(REST) }
    var condensed by remember { mutableStateOf(FloatArray(BAR_COUNT) { REST }) }
    // What to open once the answer has been read; null for a plain answer.
    var pendingOpen by remember { mutableStateOf<AssistantTarget?>(null) }
    // A screen that may already do what was wished for. It is only offered: it opens if OK is pressed.
    var offer by remember { mutableStateOf<AssistantTarget?>(null) }
    // Send was pressed while still listening: send as soon as the words arrive.
    var sendPending by remember { mutableStateOf(false) }
    // Each attempt gets a number; callbacks and timers from an abandoned attempt are ignored.
    val session = remember { intArrayOf(0) }
    val samples = remember { FloatArray(BAR_COUNT + 1) { REST } }
    val take = remember { ArrayList<Float>() }
    val voiceAvailable = remember { runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false) }
    // Each recording gets its own recognizer; the previous one is cancelled and destroyed first, so a result or error
    // still in flight from a discarded recording can never reach the next one's listener (F-6d1d9262).
    val recognizer = remember { arrayOfNulls<SpeechRecognizer>(1) }
    // A recognizer kept connected and waiting, so a press starts listening at once instead of after the ~1.5 s it takes
    // to connect to the speech service (the remote's microphone only streams for a short moment after the button).
    val spare = remember { arrayOfNulls<SpeechRecognizer>(1) }
    fun prepareSpare() {
        if (spare[0] == null && voiceAvailable && inFront()) spare[0] = runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
    }
    // The request for the current question; cancelled when it times out or the pill is closed (F-3e535be9).
    val request = remember { arrayOfNulls<Job>(1) }
    fun releaseRecognizer() {
        val old = recognizer[0] ?: return
        recognizer[0] = null
        runCatching { old.cancel() }
        runCatching { old.destroy() }
    }
    DisposableEffect(Unit) { onDispose { releaseRecognizer(); runCatching { spare[0]?.destroy() }; spare[0] = null; request[0]?.cancel(); AskIslandBus.visible = false } }

    fun close() {
        session[0]++
        releaseRecognizer()
        request[0]?.cancel()
        pendingOpen = null
        offer = null
        phase = IslandPhase.HIDDEN
    }

    fun problem(text: String) { reply = text; phase = IslandPhase.PROBLEM }

    fun toReview(text: String) {
        heard = text
        condensed = condense(take)
        phase = IslandPhase.REVIEW
    }

    /** Shows what was understood: a screen to open, a screen to offer, or just words. */
    fun show(a: AssistantAnswer) {
        val existing = a.existing.takeIf { a.target == AssistantTarget.IDEA }
        if (a.target == AssistantTarget.IDEA) {
            reply = if (existing != null) "MyFrame may already do this. Press OK to open ${existing.label}."
            else "That sounds like a new idea. Open Ask MyFrame on the Home screen to save it."
            pendingOpen = null
        } else {
            reply = a.reply
            pendingOpen = a.target.takeIf { it != AssistantTarget.NONE }
        }
        offer = existing
        phase = IslandPhase.ANSWERED
    }

    /** Send: the button becomes three dots while the helper works out what was asked. */
    fun answer(question: String) {
        val q = AssistantRouter.clean(question)
        if (q.isEmpty()) { problem("I didn't catch that. Press the microphone and try again."); return }
        heard = q
        phase = IslandPhase.THINKING
        val mine = session[0]
        request[0]?.cancel()
        request[0] = scope.launch {
            val a = graph.ask.ask(q)
            if (mine != session[0] || phase != IslandPhase.THINKING) return@launch
            show(a)
        }
    }

    // A small private log of each voice attempt (read over adb from files/voice.log), so a failure can be diagnosed
    // remotely. It records what happened and how much was heard, never the words themselves.
    fun vlog(line: String) {
        runCatching {
            val f = java.io.File(context.filesDir, "voice.log")
            if (f.length() > 60_000) f.writeText("")
            f.appendText(java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date()) + " " + line + "\n")
        }
    }

    fun listen() {
        // A late permission reply or press must not open the microphone once MyFrame has been left (F-2bacce38).
        if (!inFront()) return
        // Invalidate the previous attempt before touching its recognizer, then give this attempt a fresh one.
        val mine = ++session[0]
        releaseRecognizer()
        request[0]?.cancel()
        if (!voiceAvailable) { problem("Voice isn't available on this TV. Open Ask MyFrame on the Home screen to type."); return }
        val r = (spare[0].also { spare[0] = null } ?: runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull())
            ?: run { problem("Voice didn't start. Try again in a moment."); return }
        recognizer[0] = r
        vlog("listen: take=${takeId + 1} spareUsed=${spare[0] == null}")
        heard = ""; reply = ""; speaking = false; level = 0f; rmsSeen = false; seconds = 0; pendingOpen = null; offer = null; sendPending = false
        takeId++
        // Callbacks count only for this attempt, and only while it is still recording.
        fun live() = mine == session[0] && recognizer[0] === r && phase == IslandPhase.LISTENING
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { vlog("ready") }
            override fun onBeginningOfSpeech() { vlog("beginSpeech"); if (live()) speaking = true }
            override fun onRmsChanged(rmsdB: Float) { if (!rmsSeen) vlog("firstRms=$rmsdB"); if (live()) { rmsSeen = true; level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) } }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() { vlog("endSpeech"); if (live()) level = 0f }
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
            override fun onPartialResults(partialResults: Bundle?) {
                if (!live()) return
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { heard = it; vlog("partial chars=${it.length}") }
            }
            override fun onResults(results: Bundle?) {
                if (!live()) return
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                vlog("results chars=${text.length} sendPending=$sendPending")
                if (text.isBlank()) problem("I didn't hear anything. Press the microphone and talk after a moment.") else if (sendPending) answer(text) else toReview(text)
            }
            override fun onError(error: Int) {
                vlog("error=$error live=${live()}")
                if (!live()) return
                problem(when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "I didn't hear anything. Press the microphone and talk after a moment."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> "Voice needs the internet. Check the Wi-Fi."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "MyFrame isn't allowed to use the microphone."
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "The microphone is busy. Try again in a moment."
                    else -> "Voice didn't work this time. Press the microphone to try again."
                })
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        phase = IslandPhase.LISTENING
        runCatching { r.startListening(intent) }.onFailure { problem("Voice didn't start. Try again in a moment.") }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else problem("MyFrame needs permission to use the remote's microphone.")
    }

    fun start() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) listen()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    // Leaving MyFrame ends the attempt: the microphone is let go and nothing opens later behind the viewer's back (F-2bacce38).
    // The idle spare is let go as well, and connected again on return so the next press starts at once.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { close(); runCatching { spare[0]?.destroy() }; spare[0] = null }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        if (takeId > 0 && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) prepareSpare()
    }

    // Keep one recognizer connected ahead of time (after the microphone permission exists), and refill it after each use.
    LaunchedEffect(takeId) {
        delay(if (takeId == 0) 2_000L else 600L)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) prepareSpare()
    }
    // Each press of the microphone button starts a fresh take, even while an answer is showing.
    LaunchedEffect(trigger) { if (trigger != 0) start() }
    // The bus outlives this screen, so only presses made after it appeared count (F-68680ca2).
    val closesBefore = remember { AskIslandBus.closeRequests }
    val oksBefore = remember { AskIslandBus.okRequests }
    LaunchedEffect(AskIslandBus.closeRequests) { if (AskIslandBus.closeRequests != closesBefore) close() }
    LaunchedEffect(AskIslandBus.okRequests) {
        if (AskIslandBus.okRequests == oksBefore) return@LaunchedEffect
        when (phase) {
            IslandPhase.LISTENING -> {
                if (heard.isBlank() && !speaking) {
                    // Nothing has reached the recognizer yet; say so now rather than after a long wait.
                    session[0]++
                    releaseRecognizer()
                    problem("I haven't heard you yet. Press the microphone and speak straight away.")
                } else { sendPending = true; runCatching { recognizer[0]?.stopListening() } }
            }
            IslandPhase.REVIEW -> answer(heard)
            IslandPhase.ANSWERED -> offer?.let { target ->
                offer = null
                val mine = session[0]
                val opened = openTarget(target, nav, graph, context)
                if (mine != session[0]) return@let
                if (opened) phase = IslandPhase.HIDDEN else problem("${target.label.replaceFirstChar { it.uppercase() }} isn't available on this TV box.")
            }
            IslandPhase.PROBLEM -> start()
            else -> Unit
        }
    }
    LaunchedEffect(phase) {
        AskIslandBus.visible = phase != IslandPhase.HIDDEN
        AskIslandBus.acceptsOk = phase == IslandPhase.LISTENING || phase == IslandPhase.REVIEW || phase == IslandPhase.PROBLEM ||
            (phase == IslandPhase.ANSWERED && offer != null)
    }

    // Recording: a new sample enters on the right every 70 ms and the row slides left between samples, so the bars
    // scroll smoothly. With no volume from the speech service, a speech-like level plays while a voice is heard.
    LaunchedEffect(phase, takeId) {
        if (phase != IslandPhase.LISTENING) return@LaunchedEffect
        java.util.Arrays.fill(samples, REST)
        take.clear()
        val startedAt = System.nanoTime()
        var last = androidx.compose.runtime.withFrameNanos { it }
        var acc = 0f
        while (true) {
            val now = androidx.compose.runtime.withFrameNanos { it }
            val dt = minOf((now - last) / 1_000_000f, 100f)
            last = now
            acc += dt / SAMPLE_MS
            while (acc >= 1f) {
                acc -= 1f
                val live = if (rmsSeen) level else if (speaking) syllableLevel(now / 1_000_000f) else 0f
                val s = live.coerceIn(REST, 1f)
                System.arraycopy(samples, 1, samples, 0, samples.size - 1)
                samples[samples.size - 1] = s
                take.add(s)
                lastSample = s
            }
            scroll = acc
            seconds = ((System.nanoTime() - startedAt) / 1_000_000_000L).toInt()
            frame++
        }
    }

    // Timers: never wait forever on silence; let an answer be read, then open what was asked for or tuck away.
    LaunchedEffect(phase, heard, speaking, takeId) {
        val mine = session[0]
        when (phase) {
            IslandPhase.LISTENING -> {
                delay(if (!speaking && heard.isBlank()) 10_000L else 30_000L)
                if (mine != session[0] || phase != IslandPhase.LISTENING) return@LaunchedEffect
                session[0]++
                releaseRecognizer()
                if (heard.isNotBlank()) { if (sendPending) answer(heard) else toReview(heard) } else problem("I didn't hear anything. Press the microphone and talk after a moment.")
            }
            IslandPhase.REVIEW -> {
                delay(30_000L)
                if (mine == session[0] && phase == IslandPhase.REVIEW) phase = IslandPhase.HIDDEN
            }
            IslandPhase.THINKING -> {
                delay(20_000L)
                if (mine == session[0] && phase == IslandPhase.THINKING) {
                    session[0]++
                    request[0]?.cancel()
                    // The internet helper is slow: what the box itself understands is still better than giving up.
                    val onBox = AssistantRouter.withoutAi(heard)
                    if (onBox != null) show(onBox) else problem("That took too long. Please try again.")
                }
            }
            IslandPhase.ANSWERED -> {
                val target = pendingOpen
                if (target != null) {
                    delay(1_400L)
                    if (mine != session[0] || phase != IslandPhase.ANSWERED) return@LaunchedEffect
                    if (!openTarget(target, nav, graph, context)) { problem("${target.label.replaceFirstChar { it.uppercase() }} isn't available on this TV box."); return@LaunchedEffect }
                    delay(2_000L)
                } else delay(if (offer != null) 20_000L else (6_000L + reply.length * 55L).coerceAtMost(16_000L))
                if (mine == session[0] && phase == IslandPhase.ANSWERED) phase = IslandPhase.HIDDEN
            }
            IslandPhase.PROBLEM -> {
                delay(15_000L)
                if (mine == session[0] && phase == IslandPhase.PROBLEM) phase = IslandPhase.HIDDEN
            }
            IslandPhase.HIDDEN -> Unit
        }
    }

    Box(Modifier.fillMaxSize().padding(top = 14.dp), contentAlignment = Alignment.TopCenter) {
        AnimatedVisibility(
            visible = idleVisible || phase != IslandPhase.HIDDEN,
            enter = fadeIn(tween(220)) + slideInVertically(tween(280)) { -it },
            exit = fadeOut(tween(200)) + slideOutVertically(tween(240)) { -it },
        ) {
            val shape = RoundedCornerShape(30.dp)
            Box(
                Modifier
                    .shadow(if (phase == IslandPhase.HIDDEN) 8.dp else 26.dp, shape, ambientColor = Color.Black, spotColor = Color.Black)
                    .background(PanelBg, shape)
                    .border(1.dp, Color.White.copy(alpha = 0.12f), shape)
                    // The notch grows into the voice pill and shrinks back, like a dynamic island.
                    .animateContentSize(spring(dampingRatio = 0.78f, stiffness = 360f)),
            ) {
                AnimatedContent(
                    targetState = when (phase) {
                        IslandPhase.HIDDEN -> 0
                        IslandPhase.LISTENING, IslandPhase.REVIEW -> 1
                        IslandPhase.THINKING -> 2
                        IslandPhase.ANSWERED -> 3
                        IslandPhase.PROBLEM -> 4
                    },
                    transitionSpec = { fadeIn(tween(180, delayMillis = 90)).togetherWith(fadeOut(tween(90))).using(null) },
                    label = "pill",
                ) { group ->
                    when (group) {
                        // At rest: a small notch with a microphone, always at the top outside the slideshows.
                        0 -> Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            GlyphIcon(Glyph.MIC, Muted, Modifier.size(14.dp))
                            Box(Modifier.padding(start = 8.dp).size(width = 20.dp, height = 4.dp).background(Muted.copy(alpha = 0.55f), RoundedCornerShape(50)))
                        }
                        // Listening: live bars, the timer, what was heard so far, and Discard / Send from the start.
                        1 -> Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            val recording = phase == IslandPhase.LISTENING
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(8.dp).background(if (recording) Red else Muted, CircleShape))
                                LiveBars(phase, samples, condensed, frame, scroll, Modifier.padding(horizontal = 12.dp))
                                Txt(formatTime(seconds), Type.label.copy(fontFamily = FontFamily.Monospace), color = if (recording) Ink.copy(alpha = 0.85f) else Muted)
                            }
                            Txt(
                                heard.ifBlank { if (recording) "Listening… say what you want" else "" },
                                Type.label, Modifier.padding(top = 6.dp).widthIn(max = 440.dp),
                                color = if (heard.isBlank()) Muted else Ink, maxLines = 2,
                            )
                            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                KeyButton("✕  Discard", "Delete", primary = false)
                                KeyButton("Send  ↑", "OK", primary = true)
                            }
                        }
                        // Sent: three small dots while the answer is worked out.
                        2 -> Row(Modifier.padding(horizontal = 22.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            DotsGlyph()
                            Box(Modifier.padding(start = 12.dp)) { ShimmerText("Thinking…") }
                        }
                        3 -> Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            MarkGlyph(failed = false)
                            Column(Modifier.padding(start = 12.dp)) {
                                if (heard.isNotBlank()) Txt("“$heard”", Type.caption, Modifier.widthIn(max = 560.dp), color = Muted, maxLines = 1)
                                Txt(reply, Type.heading, Modifier.padding(top = 2.dp).widthIn(max = 560.dp), color = Ink, maxLines = 4)
                                if (offer != null) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    KeyButton("✕  Close", "Back", primary = false)
                                    KeyButton("Open", "OK", primary = true)
                                }
                            }
                        }
                        4 -> Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            MarkGlyph(failed = true)
                            Column(Modifier.padding(start = 12.dp)) {
                                Txt(reply, Type.heading, Modifier.widthIn(max = 520.dp), color = Red, maxLines = 2)
                                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    KeyButton("✕  Close", "Back", primary = false)
                                    KeyButton("Try again", "OK", primary = true)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A pill with the remote key that presses it, so nobody has to move focus to reach it. */
@Composable
private fun KeyButton(label: String, key: String, primary: Boolean) {
    Row(
        Modifier.background(if (primary) Ink else Color.White.copy(alpha = 0.08f), RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(label, Type.label, color = if (primary) Color(0xFF101013) else Ink)
        Box(
            Modifier.padding(start = 8.dp)
                .background(if (primary) Color(0x1F101013) else Color.White.copy(alpha = 0.10f), RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 1.dp),
        ) { Txt(key, Type.caption, color = if (primary) Color(0xB3101013) else Muted) }
    }
}

/** Bars like Wispr Flow / Kokonut's AI Voice: the newest sound enters on the right and the row slides left. */
@Composable
private fun LiveBars(phase: IslandPhase, samples: FloatArray, condensed: FloatArray, frame: Int, scroll: Float, modifier: Modifier) {
    val n = 32
    val recording = phase == IslandPhase.LISTENING
    val mix by animateFloatAsState(if (phase == IslandPhase.REVIEW) 1f else 0f, tween(500, easing = FastOutSlowInEasing), label = "mix")
    @Suppress("UNUSED_VARIABLE") val redraw = frame
    Canvas(
        modifier
            .size(width = (n * 6).dp, height = 30.dp)
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                if (recording) drawRect(
                    Brush.horizontalGradient(0f to Color.Transparent, 0.15f to Color.Black, 0.9f to Color.Black, 1f to Color.Transparent),
                    blendMode = BlendMode.DstIn,
                )
            },
    ) {
        val pitch = 6.dp.toPx()
        val bw = 3.5.dp.toPx()
        val shift = if (recording) -scroll * pitch else 0f
        val base = samples.size - (n + 1)
        for (i in 0..n) {
            val live = samples[base + i]
            val settled = condensed[(i * condensed.size / (n + 1)).coerceAtMost(condensed.size - 1)]
            val v = if (recording) live else live + (settled - live) * mix
            val h = size.height * v.coerceIn(REST, 1f)
            drawRoundRect(Ink.copy(alpha = 0.8f), Offset(i * pitch + shift, (size.height - h) / 2), Size(bw, h), CornerRadius(bw / 2, bw / 2))
        }
    }
}

/** Three small dots rising in turn, like the thinking dots in Claude Code. */
@Composable
private fun DotsGlyph() {
    val t = rememberInfiniteTransition(label = "dots")
    val dots by t.animateFloat(0f, 3f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "phase")
    Canvas(Modifier.size(width = 40.dp, height = 22.dp)) {
        val dp = 1.dp.toPx()
        repeat(3) { i ->
            val d = (dots - i + 3f) % 3f
            val lift = if (d < 1f) kotlin.math.sin(d * Math.PI).toFloat() else 0f
            drawCircle(Ink, radius = 3.6f * dp * (0.9f + 0.3f * lift), center = Offset(center.x + (i - 1) * 12 * dp, center.y + 3 * dp - lift * 7 * dp), alpha = 0.4f + 0.6f * lift)
        }
    }
}

/** A check that draws itself, or a red mark for a problem. */
@Composable
private fun MarkGlyph(failed: Boolean) {
    var go by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { go = true }
    val draw by animateFloatAsState(if (go) 1f else 0f, tween(420, delayMillis = 120, easing = FastOutSlowInEasing), label = "draw")
    Canvas(Modifier.size(30.dp)) {
        val c = center
        val dp = 1.dp.toPx()
        val color = if (failed) Red else Ink
        drawCircle(color.copy(alpha = 0.14f), radius = 15 * dp)
        val mark = Path()
        if (failed) { mark.moveTo(c.x, c.y - 7 * dp); mark.lineTo(c.x, c.y + 2 * dp) }
        else { mark.moveTo(c.x - 7 * dp, c.y); mark.lineTo(c.x - 2 * dp, c.y + 5 * dp); mark.lineTo(c.x + 7 * dp, c.y - 5 * dp) }
        val pm = PathMeasure(); pm.setPath(mark, false)
        val part = Path(); pm.getSegment(0f, pm.length * draw, part, true)
        drawPath(part, color, style = Stroke(2.6f * dp, cap = StrokeCap.Round, join = StrokeJoin.Round))
        if (failed) drawCircle(color, radius = 1.6f * dp * draw, center = Offset(c.x, c.y + 6.5f * dp))
    }
}

/** Opens what the helper understood. Returns false when it cannot be done on this box. */
private suspend fun openTarget(t: AssistantTarget, nav: Nav, graph: com.myframe.tv.Graph, context: android.content.Context): Boolean = when (t) {
    AssistantTarget.NONE, AssistantTarget.IDEA -> true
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
    AssistantTarget.YOUTUBE -> Apps.launchYouTube(context)
    AssistantTarget.APPLE_MUSIC -> Apps.launchAppleMusic(context)
    AssistantTarget.YT_MUSIC -> Apps.launchYouTubeMusic(context)
}

/** "Thinking…" with a light sweeping across it. */
@Composable
private fun ShimmerText(text: String) {
    val t = rememberInfiniteTransition(label = "shimmer")
    val x by t.animateFloat(-200f, 500f, infiniteRepeatable(tween(1_500, easing = LinearEasing)), label = "x")
    BasicText(text, style = Type.heading.copy(brush = Brush.horizontalGradient(listOf(Muted, Ink, Muted), startX = x, endX = x + 240f)))
}
