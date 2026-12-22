package de.cinelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import de.cinelite.core.DeviceConfig
import de.cinelite.core.NightAudio
import de.cinelite.core.Offer
import de.cinelite.core.PartyAction
import de.cinelite.core.PartyDriver
import de.cinelite.core.PlayTarget
import de.cinelite.core.PlaybackSession
import de.cinelite.core.PlayerJs
import de.cinelite.core.Route
import de.cinelite.core.StallWatch
import de.cinelite.core.nowMillis
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** "Quelle · 120 ms" for the player bar and the source list. */
fun Route.describe(): String = source.name + (latencyMs?.let { " · $it ms" } ?: "")

/** Where the failover stands; shown instead of a black picture while the next source is tried. */
fun noRouteText(core: CineCore): String =
    if (core.router.enabled().isEmpty()) "Noch keine Quelle eingerichtet. Trage in den Einstellungen deinen Web-Player, deinen Jellyfin-Server oder eine direkte Adresse ein."
    else "Keine deiner Quellen kann diesen Titel gerade abspielen."

/**
 * Player for touch and desktop. Bar and cards sit beside the native view, never over it, because desktop
 * and iOS draw native views above Compose content.
 */
@Composable
fun PlayerScreen(core: CineCore, target: PlayTarget, onExit: () -> Unit, onOpenSettings: () -> Unit) {
    val host = LocalHost.current
    val scope = rememberCoroutineScope()
    val session = remember(target) { PlaybackSession(core, target) }
    val party = remember(session) { PartyDriver(core.party) }
    val room by core.party.state.collectAsState()
    val cfg by core.settings.config.collectAsState()
    val controller = remember { EmbedController() }
    val focus = remember { FocusRequester() }

    var route by remember(session) { mutableStateOf<Route?>(null) }
    var opening by remember(session) { mutableStateOf(true) }
    var label by remember(session) { mutableStateOf(session.label) }
    var status by remember(session) { mutableStateOf<String?>(null) }
    var offer by remember(session) { mutableStateOf(Offer()) }
    var hasNext by remember(session) { mutableStateOf(false) }
    var cancelled by remember(session) { mutableStateOf<Pair<Int, Int>?>(null) }
    var started by remember(session) { mutableStateOf(false) }
    var paused by remember(session) { mutableStateOf(false) }
    var ended by remember(session) { mutableStateOf(false) }
    var audioRefused by remember(session) { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(host.kind != HostKind.DESKTOP) }
    var tools by remember { mutableStateOf(false) }
    val watch = remember(route) { StallWatch() }
    var stalled by remember(route) { mutableStateOf(false) }

    fun refresh() { label = session.label; hasNext = session.nextEpisode() != null }

    fun current() = session.target.copy(season = session.season, episode = session.episode, startSeconds = session.position)

    /** Opens whatever [pick] returns for the current episode and resets everything that belonged to the last one. */
    fun open(pick: suspend () -> Route?) {
        scope.launch {
            opening = true; started = false; ended = false; offer = Offer(); audioRefused = false
            route = pick()
            opening = false
            refresh()
            party.onStart(current())
            core.trackers.scrobble("start", current(), 0.0)
        }
    }

    fun failover(reason: String) {
        if (!session.canFailover) { status = reason; return }
        status = "${route?.source?.name ?: "Quelle"} spielt nicht. Nächste Quelle wird gesucht …"
        open { session.failover(reason).also { status = it?.let { r -> "Weiter auf ${r.describe()}" } } }
    }

    fun switchTo(id: String) {
        if (id == route?.source?.id) return
        scope.launch { session.switchTo(id).let { r -> if (r == null) status = "Diese Quelle kann den Titel nicht abspielen." else open { r } } }
    }

    fun playNext() {
        if (!session.advance()) return
        scope.launch { session.onEpisodeChanged() }
        open { session.openNow() ?: session.open() }
    }

    LaunchedEffect(session) {
        open { session.openNow() ?: session.open() }
        session.loadMeta()
        refresh()
    }
    // "Weiter auf …" explains a switch that already happened; it does not have to stay.
    LaunchedEffect(status, started) { if (started && status != null) { delay(4_000); status = null } }
    LaunchedEffect(watch) { while (true) { delay(2_000); stalled = !paused && watch.stalled(nowMillis()) } }
    // Web players in foreign frames may stay silent, so a missing signal is offered as a choice, not acted on.
    LaunchedEffect(route) {
        if (route == null) return@LaunchedEffect
        delay(20_000)
        if (!started && session.canFailover && status == null) status = "Noch keine Wiedergabe erkannt."
    }
    DisposableEffect(session) {
        host.setPlayerMode(true)
        controller.onFailure = { reason -> if (!started) failover(reason) }
        onDispose {
            controller.onFailure = null
            session.persist()
            if (session.duration > 0) core.trackers.scrobble("pause", current(), session.position * 100.0 / session.duration)
            host.setPlayerMode(false)
            if (host.kind == HostKind.DESKTOP && host.isFullscreen()) host.setFullscreen(false)
        }
    }
    val jsDimmer = host.kind != HostKind.ANDROID
    LaunchedEffect(cfg.dim, cfg.warm, started) { if (jsDimmer) controller.run(PlayerJs.dimmer(cfg.dim, cfg.warm)) }
    LaunchedEffect(cfg.nightAudio, started) { if (started) controller.run(PlayerJs.control("audio", cfg.nightAudio)) }

    fun toggleFullscreen() {
        if (host.kind == HostKind.DESKTOP) {
            host.setFullscreen(!host.isFullscreen())
            fullscreen = host.isFullscreen()
        } else fullscreen = !fullscreen
    }

    fun follow(actions: List<PartyAction>) = actions.forEach { a ->
        when (a) {
            PartyAction.Play -> controller.run(PlayerJs.control("play", 0))
            PartyAction.Pause -> controller.run(PlayerJs.control("pause", 0))
            is PartyAction.Seek -> controller.run(PlayerJs.control("seekTo", a.seconds))
            is PartyAction.Open -> if (a.target.media.key == session.target.media.key) {
                session.jump(a.target.season, a.target.episode, a.target.startSeconds)
                open { session.openNow() ?: session.open() }
            }
        }
    }

    fun onMessage(payload: String) {
        if (PlayerJs.audioRefused(payload)) { audioRefused = true; return }
        val before = session.season to session.episode
        val u = session.onBridgeMessage(payload) ?: return
        if (!started) { started = true; status = null }
        if (before != session.season to session.episode) scope.launch { session.onEpisodeChanged(); refresh() }
        ended = u.ended
        offer = session.offer(u.ended)
        u.paused?.let { p ->
            watch.report(u.currentTime, !p, nowMillis())
            if (p != paused) {
                paused = p
                val percent = if (session.duration > 0) session.position * 100.0 / session.duration else 0.0
                core.trackers.scrobble(if (p) "pause" else "start", current(), percent)
            }
        }
        follow(party.onUpdate(u, current()))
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

    val here = session.season to session.episode
    val upNext = offer.upNext && hasNext && cancelled != here
    var countdown by remember { mutableIntStateOf(COUNTDOWN) }
    LaunchedEffect(upNext, here, cfg.autoplayNext) {
        countdown = COUNTDOWN
        if (!upNext || !cfg.autoplayNext) return@LaunchedEffect
        while (countdown > 0) { delay(1_000); if (!paused || ended) countdown-- }
        playNext()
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
        val r = route
        if (!fullscreen || r == null) {
            Row(
                Modifier.fillMaxWidth().background(Obsidian.Bg).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Pill(null, onExit, Icons.AutoMirrored.Filled.ArrowBack, label = "Zurück")
                Column(Modifier.weight(1f)) {
                    Text(target.media.title, style = Txt.CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(label, r?.describe()).joinToString("  ·  "), style = Txt.Meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                room?.let { ReadyDots(it, core.party.device) }
                if (hasNext) Pill("Nächste Folge", ::playNext, Icons.Filled.PlayArrow)
                if (r != null) {
                    Pill(null, { tools = !tools }, Icons.Filled.Settings, label = "Bild und Ton")
                    Pill(if (host.kind == HostKind.DESKTOP) "Vollbild (F)" else "Vollbild", ::toggleFullscreen)
                }
            }
            if (tools && r != null) PictureAndSound(core, cfg, audioRefused, r.source.id, ::switchTo)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                r != null -> PlatformEmbedPlayer(
                    url = r.url, native = r.native, startSeconds = session.target.startSeconds,
                    lockHost = session.lockHost(), controller = controller,
                    onMessage = ::onMessage, onKey = ::onKey, modifier = Modifier.fillMaxSize()
                )
                opening -> CenterMessage("Quellen werden geprüft …")
                else -> CenterMessage(noRouteText(core), "Einstellungen", onOpenSettings)
            }
            if (host.kind != HostKind.DESKTOP && fullscreen && r != null) {
                Box(Modifier.align(Alignment.TopStart).windowInsetsPadding(WindowInsets.safeDrawing).padding(8.dp)) {
                    Pill(null, { fullscreen = false }, Icons.AutoMirrored.Filled.ArrowBack, label = "Leiste zeigen")
                }
            }
        }
        val skipTo = offer.skipTo
        val stuck = stalled && session.canFailover
        if (r != null && (upNext || skipTo != null || status != null || stuck)) {
            Row(
                Modifier.fillMaxWidth().background(Obsidian.Bg)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    when {
                        upNext -> session.nextLabel.orEmpty() + if (cfg.autoplayNext) " startet in $countdown s" else ""
                        status != null -> status.orEmpty()
                        stuck -> "Die Wiedergabe steht."
                        else -> label
                    },
                    style = Txt.CardTitle, maxLines = 2, modifier = Modifier.weight(1f)
                )
                when {
                    upNext -> {
                        Pill("Abbrechen", { cancelled = here })
                        Pill("Nächste Folge", ::playNext, Icons.Filled.PlayArrow, PillKind.PRIMARY)
                    }
                    status != null && session.canFailover && !started -> Pill("Nächste Quelle", { failover("keine Wiedergabe") }, kind = PillKind.PRIMARY)
                    stuck -> Pill("Nächste Quelle", { failover("steht") }, kind = PillKind.PRIMARY)
                    skipTo != null -> Pill("Intro überspringen", { session.onSkipped(); offer = offer.copy(skipTo = null); controller.run(PlayerJs.control("seekTo", skipTo.toInt())) }, kind = PillKind.PRIMARY)
                }
            }
        }
    }
}

const val COUNTDOWN = 10

/** Within reach of the film: which source plays, picture brightness, warmth and dialogue volume. */
@Composable
private fun PictureAndSound(core: CineCore, cfg: DeviceConfig, audioRefused: Boolean, source: String, onSource: (String) -> Unit) {
    val sources = core.router.enabled()
    Row(
        Modifier.fillMaxWidth().background(Obsidian.Bg).horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (sources.size > 1) {
            sources.forEach { s -> Choice(s.name, s.id == source) { onSource(s.id) } }
            Spacer(Modifier.padding(4.dp))
        }
        Stepper("Abdunkeln", cfg.dim, 0..70, 10, "%") { v -> core.settings.update { it.copy(dim = v) } }
        Stepper("Wärme", cfg.warm, 0..60, 10, "%") { v -> core.settings.update { it.copy(warm = v) } }
        Spacer(Modifier.padding(4.dp))
        for (m in listOf(NightAudio.OFF, NightAudio.NIGHT, NightAudio.DIALOGUE)) {
            Choice(NightAudio.label(m), cfg.nightAudio == m) { core.settings.update { it.copy(nightAudio = m) } }
        }
        if (audioRefused) Text("Diese Quelle erlaubt keine Tonbearbeitung.", style = Txt.Meta)
    }
}
