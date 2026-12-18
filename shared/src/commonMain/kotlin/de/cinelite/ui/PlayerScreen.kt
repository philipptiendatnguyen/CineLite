package de.cinelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.cinelite.core.CineCore
import de.cinelite.core.PlayTarget
import de.cinelite.core.PlaybackSession
import de.cinelite.core.PlayerJs
import kotlinx.coroutines.delay

/**
 * Player: slim glass bar (back, title, next episode, fullscreen) above the native embed view.
 * The bar sits beside the web view, never over it, because desktop/iOS native views are composited
 * above Compose content. Fullscreen hides the bar; Esc / Back leave fullscreen first.
 */
@Composable
fun PlayerScreen(core: CineCore, target: PlayTarget, onExit: () -> Unit, onOpenSettings: () -> Unit) {
    val host = LocalHost.current
    val session = remember(target) { PlaybackSession(core, target) }
    var url by remember(session) { mutableStateOf(session.url()) }
    var label by remember(session) { mutableStateOf(session.label) }
    var hasNext by remember(session) { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(host.kind != HostKind.DESKTOP) }
    var endedSeq by remember { mutableIntStateOf(0) }
    val controller = remember { EmbedController() }
    val focus = remember { FocusRequester() }

    LaunchedEffect(session) {
        session.loadEpisodeCounts()
        hasNext = session.nextEpisode() != null
    }
    DisposableEffect(session) {
        host.setPlayerMode(true)
        onDispose {
            session.persist()
            host.setPlayerMode(false)
            if (host.kind == HostKind.DESKTOP && host.isFullscreen()) host.setFullscreen(false)
        }
    }
    // Auto-next fallback: if the embed ends an episode and does not advance by itself within 4 s.
    LaunchedEffect(endedSeq) {
        if (endedSeq == 0 || !core.settings.value.autoplayNext) return@LaunchedEffect
        val before = session.season to session.episode
        delay(4_000)
        if (session.season to session.episode == before) session.advance()?.let { url = it; label = session.label; hasNext = session.nextEpisode() != null }
    }

    fun toggleFullscreen() {
        if (host.kind == HostKind.DESKTOP) {
            host.setFullscreen(!host.isFullscreen())
            fullscreen = host.isFullscreen()
        } else fullscreen = !fullscreen
    }

    fun onKey(k: PlayerKey) {
        when (k) {
            PlayerKey.TOGGLE -> controller.run(PlayerJs.control("toggle", 0))
            PlayerKey.SEEK_BACK -> controller.run(PlayerJs.control("seek", -10))
            PlayerKey.SEEK_FORWARD -> controller.run(PlayerJs.control("seek", 10))
            PlayerKey.FULLSCREEN -> toggleFullscreen()
            PlayerKey.EXIT -> if (host.kind == HostKind.DESKTOP && fullscreen) toggleFullscreen() else onExit()
        }
    }

    fun playNext() {
        session.advance()?.let { url = it; label = session.label; hasNext = session.nextEpisode() != null }
    }

    PlatformBackHandler(true) { onExit() }
    // Hiding the bar removes the clicked button and its focus; without this Esc/F would go nowhere in fullscreen.
    LaunchedEffect(fullscreen) { runCatching { focus.requestFocus() } }

    Column(
        Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(focus)
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val k = when (e.key) {
                    Key.Spacebar -> PlayerKey.TOGGLE
                    Key.DirectionLeft -> PlayerKey.SEEK_BACK
                    Key.DirectionRight -> PlayerKey.SEEK_FORWARD
                    Key.F -> PlayerKey.FULLSCREEN
                    Key.Escape -> PlayerKey.EXIT
                    else -> null
                } ?: return@onPreviewKeyEvent false
                onKey(k); true
            }
            .focusable()
    ) {
        val showBar = !fullscreen
        if (showBar || url == null) {
            Row(
                Modifier.fillMaxWidth().background(Obsidian.Bg).windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Pill(null, onExit, Icons.AutoMirrored.Filled.ArrowBack)
                Column(Modifier.weight(1f)) {
                    Text(target.media.title, style = Txt.CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(label, style = Txt.Meta, maxLines = 1)
                }
                if (hasNext) Pill("Nächste Folge", ::playNext, Icons.Filled.PlayArrow)
                if (url != null) Pill(if (host.kind == HostKind.DESKTOP) "Vollbild (F)" else "Vollbild", ::toggleFullscreen)
            }
        }
        val u = url
        if (u == null) {
            CenterMessage("Kein Player konfiguriert. Bitte in den Einstellungen eine Embed-Basis-URL eintragen.", "Einstellungen", onOpenSettings)
        } else {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                PlatformEmbedPlayer(
                    url = u,
                    lockHost = session.lockHost(),
                    controller = controller,
                    onMessage = { payload ->
                        session.onBridgeMessage(payload)?.let { upd ->
                            label = session.label
                            if (upd.event == "ended" && session.target.isEpisodic) endedSeq++
                        }
                    },
                    onKey = ::onKey,
                    modifier = Modifier.fillMaxSize()
                )
                if (host.kind != HostKind.DESKTOP && fullscreen) {
                    // Tiny glass handle to bring the bar back on touch devices (top-left, outside the player's controls).
                    Box(Modifier.align(Alignment.TopStart).windowInsetsPadding(WindowInsets.safeDrawing).padding(8.dp)) {
                        Pill(null, { fullscreen = false }, Icons.AutoMirrored.Filled.ArrowBack)
                    }
                }
            }
        }
    }
}
