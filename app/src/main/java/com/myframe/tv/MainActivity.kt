package com.myframe.tv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.myframe.tv.core.StartupMode
import com.myframe.tv.data.MediaRepository
import com.myframe.tv.ui.AppsScreen
import com.myframe.tv.ui.AskScreen
import com.myframe.tv.ui.ArtScreen
import com.myframe.tv.ui.CollectionScreen
import com.myframe.tv.ui.CollectionsScreen
import com.myframe.tv.ui.EditorScreen
import com.myframe.tv.ui.HomeScreen
import com.myframe.tv.ui.MixedScreen
import com.myframe.tv.ui.PhotosScreen
import com.myframe.tv.ui.PickerScreen
import com.myframe.tv.ui.SettingsScreen
import com.myframe.tv.ui.UploadScreen
import com.myframe.tv.ui.kit.LocalPalette
import com.myframe.tv.ui.kit.paletteFor
import com.myframe.tv.ui.viewer.ViewerScreen

sealed interface Screen {
    data object Home : Screen
    data object Art : Screen
    data object Photos : Screen
    data object Collections : Screen
    data class Collection(val id: Long) : Screen
    data class Picker(val albumId: Long) : Screen
    data object Mixed : Screen
    data class Editor(val presetId: Long) : Screen
    data object Apps : Screen
    data object Settings : Screen
    data object Upload : Screen
    data object Ask : Screen
    data class Viewer(val presetId: Long, val startId: Long = 0, val nonce: Long = 0) : Screen
}

/** A plain back stack: small enough to reason about, and all the navigation a TV app needs. */
class Nav(val stack: SnapshotStateList<Screen>) {
    fun go(screen: Screen) { stack.add(screen) }
    fun back(): Boolean {
        if (stack.size <= 1) return false
        stack.removeAt(stack.lastIndex)
        return true
    }
    /** Replace everything above Home, used when the phone asks the TV to show something. */
    fun show(screen: Screen) {
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        stack.add(screen)
    }
}

val LocalNav = staticCompositionLocalOf<Nav> { error("Nav not provided") }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        // Setup extras come from an adb launch. Apply them once, on a genuine start, never when the system recreates the activity.
        if (savedInstanceState == null) applySetupExtras(intent)
        if (savedInstanceState == null && isVoiceButton(intent)) graph.pendingAsk.set(true)
        setContent { App() }
    }

    /**
     * This box's window manager turns the remote's voice button into a web-search start, before any app sees the key.
     * MyFrame answers that start (see the manifest) and opens its voice pill.
     */
    private fun isVoiceButton(intent: android.content.Intent?) = intent?.action == "android.speech.action.WEB_SEARCH"

    /** Key codes of the Back, OK and Delete presses the voice pill took on key-down and has not seen released. */
    private val islandKeys = mutableSetOf<Int>()

    /**
     * The remote's microphone and search buttons open "Ask MyFrame" from any screen. Handled here, before Compose, so
     * the slideshow's own key handling cannot swallow them. Some remotes send these keys only to the system.
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode in ASK_KEYS) {
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) graph.commands.tryEmit(RemoteCommand.Ask)
            return true
        }
        // While the voice pill is active it owns Back and OK: Back discards or closes it, OK stops and sends or tries again.
        // A press that starts while the pill is active belongs to it until the key is released, even if the pill changes
        // or closes in between, so half a press never reaches the screen underneath (F-8197b40e).
        val island = com.myframe.tv.ui.AskIslandBus
        val ok = event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == android.view.KeyEvent.KEYCODE_ENTER ||
            event.keyCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
        // The remote's delete key (the X on the right of Home) discards, the same as Back.
        val back = event.keyCode == android.view.KeyEvent.KEYCODE_BACK ||
            event.keyCode == android.view.KeyEvent.KEYCODE_DEL || event.keyCode == android.view.KeyEvent.KEYCODE_FORWARD_DEL
        if (ok || back) {
            when (event.action) {
                android.view.KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount == 0) { if (island.visible) islandKeys.add(event.keyCode) else islandKeys.remove(event.keyCode) }
                    if (event.keyCode in islandKeys) return true
                }
                android.view.KeyEvent.ACTION_UP -> if (islandKeys.remove(event.keyCode)) {
                    if (island.visible && !event.isCanceled) {
                        if (back) island.closeRequests++ else if (island.acceptsOk) island.okRequests++
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onSearchRequested(): Boolean {
        graph.commands.tryEmit(RemoteCommand.Ask)
        return true
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applySetupExtras(intent)
        if (isVoiceButton(intent)) {
            // The screens may not be listening yet (a restored activity), so the press is also kept for them.
            graph.pendingAsk.set(true)
            graph.commands.tryEmit(RemoteCommand.Ask)
        }
    }

    /**
     * Lets tools/appliance.sh switch the two startup options, because Android does not allow adb to enable another
     * app's Home entry directly. Only these two harmless switches are reachable, and both are also in Settings.
     *   adb shell am start -n com.myframe.tv/.MainActivity --ez myframe.home true --ez myframe.boot true
     */
    private fun applySetupExtras(intent: android.content.Intent?) {
        intent ?: return
        // Applied below, then removed, so a later recreation cannot replay old values over changes made in Settings.
        val hadHome = intent.hasExtra(EXTRA_HOME); val hadBoot = intent.hasExtra(EXTRA_BOOT)
        try { applyExtras(intent) } finally {
            if (hadHome) intent.removeExtra(EXTRA_HOME)
            if (hadBoot) intent.removeExtra(EXTRA_BOOT)
        }
    }

    private fun applyExtras(intent: android.content.Intent) {
        if (intent.hasExtra(EXTRA_HOME)) com.myframe.tv.system.HomeRole.setEnabled(this, intent.getBooleanExtra(EXTRA_HOME, false))
        if (intent.hasExtra(EXTRA_BOOT)) {
            val on = intent.getBooleanExtra(EXTRA_BOOT, false)
            graph.settings.update { it.copy(launchOnBoot = on) }
        }
    }

    companion object {
        const val EXTRA_HOME = "myframe.home"
        const val EXTRA_BOOT = "myframe.boot"
        private val ASK_KEYS = setOf(android.view.KeyEvent.KEYCODE_SEARCH, android.view.KeyEvent.KEYCODE_VOICE_ASSIST, android.view.KeyEvent.KEYCODE_ASSIST)
    }
}

@Composable
private fun App() {
    val graph = androidx.compose.ui.platform.LocalContext.current.graph
    val settings by graph.settings.flow.collectAsState()
    val nav = remember { Nav(mutableStateListOf(Screen.Home)) }
    var ready by remember { mutableStateOf(false) }
    // Goes up by one for each press of the remote's microphone button; the voice popup listens on each change.
    var askTrigger by remember { androidx.compose.runtime.mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        graph.repo.ensureSeeded()
        // A helper key copied with adb is taken into private storage before the inbox is scanned for photos.
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { graph.ask.adoptKeyFromInbox() } }
        runCatching { graph.importer.importInbox() }
        val s = graph.settings.value
        val presets = graph.repo.presets
        val target = when (s.startupMode) {
            StartupMode.HOME -> null
            StartupMode.ART -> presets.byBuiltin(MediaRepository.BUILTIN_ART)?.id
            StartupMode.PHOTOS -> presets.byBuiltin(MediaRepository.BUILTIN_PHOTOS)?.id
            StartupMode.MIXED -> presets.byId(s.mixedPresetId)?.id ?: presets.listAll().firstOrNull { it.builtin.isEmpty() }?.id
            StartupMode.RESUME -> presets.byId(s.lastPresetId)?.id
        }
        if (target != null) nav.go(Screen.Viewer(target))
        ready = true
    }
    LaunchedEffect(Unit) {
        // Started from cold by the voice button: open the voice pill now that commands are being heard.
        if (graph.pendingAsk.getAndSet(false)) askTrigger++
        graph.commands.collect { command ->
            when (command) {
                is RemoteCommand.Show -> nav.show(Screen.Viewer(command.presetId, nonce = System.nanoTime()))
                // The full Ask page (from the Home tile) has its own Speak button; everywhere else the popup answers.
                RemoteCommand.Ask -> { graph.pendingAsk.set(false); if (nav.stack.last() != Screen.Ask) askTrigger++ }
            }
        }
    }

    val palette = paletteFor(settings.theme)
    CompositionLocalProvider(LocalPalette provides palette, LocalNav provides nav) {
        Box(Modifier.fillMaxSize().background(palette.bg)) {
            if (ready) {
                BackHandler(enabled = nav.stack.size > 1) { nav.back() }
                val holder = rememberSaveableStateHolder()
                val screen = nav.stack.last()
                Crossfade(targetState = "${nav.stack.size}:$screen" to screen, animationSpec = tween(220), label = "screen") { (key, current) ->
                    holder.SaveableStateProvider(key) { ScreenContent(current, nav) }
                }
                // The notch rests at the top of every screen except a playing slideshow and the full Ask page.
                com.myframe.tv.ui.AskIsland(askTrigger, idleVisible = screen !is Screen.Viewer && screen != Screen.Ask)
            }
        }
    }
}

@Composable
private fun ScreenContent(screen: Screen, nav: Nav) {
    when (screen) {
        Screen.Home -> HomeScreen()
        Screen.Art -> ArtScreen()
        Screen.Photos -> PhotosScreen()
        Screen.Collections -> CollectionsScreen()
        is Screen.Collection -> CollectionScreen(screen.id)
        is Screen.Picker -> PickerScreen(screen.albumId)
        Screen.Mixed -> MixedScreen()
        is Screen.Editor -> EditorScreen(screen.presetId)
        Screen.Apps -> AppsScreen()
        Screen.Settings -> SettingsScreen()
        Screen.Upload -> UploadScreen()
        Screen.Ask -> AskScreen()
        is Screen.Viewer -> ViewerScreen(
            presetId = screen.presetId, startMediaId = screen.startId,
            onExit = { nav.back() }, onEdit = { nav.go(Screen.Editor(it)) }, onAddPhotos = { nav.go(Screen.Upload) },
        )
    }
}
