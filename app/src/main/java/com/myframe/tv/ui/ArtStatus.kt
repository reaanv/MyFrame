package com.myframe.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.myframe.tv.LocalNav
import com.myframe.tv.Screen
import com.myframe.tv.data.ArtUpdateStatus
import com.myframe.tv.data.UpdateProblem
import com.myframe.tv.graph
import com.myframe.tv.system.Apps
import com.myframe.tv.ui.kit.FocusSurface
import com.myframe.tv.ui.kit.Glyph
import com.myframe.tv.ui.kit.GlyphIcon
import com.myframe.tv.ui.kit.LocalPalette
import com.myframe.tv.ui.kit.PillButton
import com.myframe.tv.ui.kit.Txt
import com.myframe.tv.ui.kit.Type
import com.myframe.tv.ui.kit.rememberInitialFocus
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** "Today 14:02", "Yesterday 09:30" or "3 Dec 18:45". */
internal fun whenText(at: Long, now: Long = System.currentTimeMillis()): String {
    if (at <= 0) return "never"
    val day = 24 * 60 * 60 * 1000L
    val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))
    val startOfToday = now - (now + java.util.TimeZone.getDefault().getOffset(now)) % day
    return when {
        at >= startOfToday -> "today $time"
        at >= startOfToday - day -> "yesterday $time"
        else -> SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(at))
    }
}

/** One line describing the last update, for Settings. */
internal fun statusLine(s: ArtUpdateStatus): String = when {
    s.running -> "Looking for new paintings…"
    s.problem != null -> "Last try ${whenText(s.lastAttemptAt)} failed: ${s.problem.title}. Last success: ${whenText(s.lastSuccessAt)}."
    s.lastSuccessAt == 0L -> "Not checked yet. The first check runs when the box is online."
    s.lastAdded > 0 -> "Last update ${whenText(s.lastSuccessAt)}: ${s.lastAdded} new paintings."
    else -> "Last checked ${whenText(s.lastSuccessAt)}: nothing new that time. Checks again tomorrow."
}

/**
 * Explains what went wrong and offers the fix: open Wi-Fi settings, manage photos or artwork, plus Retry.
 * Retry runs the update straight away; the dialog stays open and shows the new result.
 */
@Composable
fun ArtProblemDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val graph = context.graph
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val p = LocalPalette.current
    val status by graph.artUpdater.status.collectAsState()
    var result by remember { mutableStateOf<String?>(null) }
    val problem = status.problem

    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.widthIn(max = 520.dp).clip(RoundedCornerShape(16.dp)).background(p.bg)
                .border(1.dp, p.outline, RoundedCornerShape(16.dp)).padding(24.dp),
        ) {
            when {
                status.running -> {
                    Txt("Checking…", Type.heading)
                    Txt("Looking for new paintings. This can take a minute.", Type.body, Modifier.padding(top = 8.dp, bottom = 20.dp), color = p.muted)
                }
                problem != null -> {
                    Txt(problem.title, Type.heading)
                    Txt(problem.howToFix, Type.body, Modifier.padding(top = 8.dp), color = p.muted)
                    if (status.detail.isNotBlank()) Txt("Details: ${status.detail}", Type.caption, Modifier.padding(top = 6.dp), color = p.muted, maxLines = 2)
                    Txt("Last successful update: ${whenText(status.lastSuccessAt)}.", Type.caption, Modifier.padding(top = 6.dp, bottom = 20.dp), color = p.muted)
                }
                else -> {
                    Txt("New paintings are working", Type.heading)
                    Txt(result ?: statusLine(status), Type.body, Modifier.padding(top = 8.dp, bottom = 20.dp), color = p.muted)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (problem != null && !status.running) {
                    PillButton("Retry", {
                        result = null
                        // Runs in the app's own scope: closing this dialog must not cancel the download.
                        graph.scope.launch {
                            val n = graph.artUpdater.runNow()
                            if (n != null) result = if (n > 0) "$n new paintings added to Art Mode." else "Connected. Nothing new this time; MyFrame checks again tomorrow."
                        }
                    }, Modifier.focusRequester(rememberInitialFocus()), primary = true)
                    when {
                        problem.needsWifi -> PillButton("Open Wi-Fi settings", { Apps.openWifiSettings(context) })
                        problem == UpdateProblem.STORAGE_FULL -> PillButton("Manage photos", { onDismiss(); nav.go(Screen.Photos) })
                        problem == UpdateProblem.ALL_PROTECTED -> PillButton("Manage artwork", { onDismiss(); nav.go(Screen.Art) })
                        else -> Unit
                    }
                    PillButton("Close", onDismiss)
                } else {
                    PillButton("Close", onDismiss, Modifier.focusRequester(rememberInitialFocus()))
                }
            }
        }
    }
}

/** A small notice on the Home screen while new paintings cannot be downloaded. OK opens [ArtProblemDialog]. */
@Composable
fun ArtUpdateBanner(modifier: Modifier = Modifier) {
    val graph = LocalContext.current.graph
    val p = LocalPalette.current
    val status by graph.artUpdater.status.collectAsState()
    val enabled by graph.settings.flow.collectAsState()
    var open by remember { mutableStateOf(false) }
    val problem = status.problem

    // The banner disappears once the problem is gone, but an open dialog stays until the user closes it,
    // so a successful Retry can show its result.
    if (problem != null && enabled.artUpdates) {
        FocusSurface({ open = true }, modifier, shape = RoundedCornerShape(50), scale = 1.03f, background = p.surface.copy(alpha = 0.8f)) { focused ->
            Row(Modifier.padding(horizontal = 14.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                GlyphIcon(Glyph.INFO, p.accent, Modifier.size(16.dp))
                Txt(
                    "New paintings paused: ${problem.title}. Press OK to retry or fix.", Type.caption,
                    Modifier.padding(start = 8.dp), color = if (focused) p.accent else p.text, maxLines = 1,
                )
            }
        }
    }
    if (open) ArtProblemDialog { open = false }
}

/** The art-update block in Settings → Media: status, the problem with its fix, and "Get new paintings now". */
@Composable
fun ArtUpdateSettings() {
    val graph = LocalContext.current.graph
    val p = LocalPalette.current
    val status by graph.artUpdater.status.collectAsState()
    var open by remember { mutableStateOf(false) }
    val problem = status.problem

    Txt(statusLine(status), Type.body, Modifier.padding(top = 4.dp, bottom = 6.dp), color = if (problem != null) p.accent else p.muted)
    com.myframe.tv.ui.kit.SettingRow(
        if (problem != null) "Fix: ${problem.title}" else "Get new paintings now",
        if (status.running) "Looking…" else if (problem != null) "Open" else "Start",
        { if (!status.running) open = true },
        Modifier.fillMaxWidth(),
        subtitle = if (problem != null) problem.howToFix else "Checks the art list straight away. This can take a minute.",
    )
    if (open) {
        // Without a problem the dialog itself starts the run, so the user sees progress and the result in one place.
        val scope = rememberCoroutineScope()
        androidx.compose.runtime.LaunchedEffect(Unit) { if (status.problem == null) graph.scope.launch { graph.artUpdater.runNow() } }
        ArtProblemDialog { open = false }
    }
}
