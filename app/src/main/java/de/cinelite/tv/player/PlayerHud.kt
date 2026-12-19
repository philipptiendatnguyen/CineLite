@file:OptIn(ExperimentalComposeUiApi::class)

package de.cinelite.tv.player

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.cinelite.core.CineCore
import de.cinelite.core.NightAudio
import de.cinelite.core.clockText
import de.cinelite.ui.COUNTDOWN
import de.cinelite.ui.Choice
import de.cinelite.ui.DimOverlay
import de.cinelite.ui.Glyphs
import de.cinelite.ui.LocalAccent
import de.cinelite.ui.LocalUi
import de.cinelite.ui.Loading
import de.cinelite.ui.Obsidian
import de.cinelite.ui.PanelShape
import de.cinelite.ui.Pill
import de.cinelite.ui.PillKind
import de.cinelite.ui.PillShape
import de.cinelite.ui.ReadyDots
import de.cinelite.ui.Stepper
import de.cinelite.ui.Tokens
import de.cinelite.ui.Txt
import de.cinelite.ui.glass
import de.cinelite.ui.requestFocusWhenReady
import kotlinx.coroutines.delay

/**
 * Player overlay state. The position is extrapolated from the last report, so a source only has to
 * report now and then and the bar still moves smoothly. A hidden HUD reads nothing and recomposes nothing.
 */
@Stable
class HudState(val title: String) {
    var visible by mutableStateOf(false)
    var paused by mutableStateOf(false)
        private set
    var ended by mutableStateOf(false)
    var loading by mutableStateOf(true)
    var label by mutableStateOf("")
    /** Source name and latency. */
    var route by mutableStateOf("")
    var hasNext by mutableStateOf(false)
    var canFailover by mutableStateOf(false)
    var audioRefused by mutableStateOf(false)
    /** Stays on screen while the next source is being looked for. */
    var status by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)
    var upNext by mutableStateOf(false)
    var skipTo by mutableStateOf<Long?>(null)
    var skipPill by mutableStateOf(false)
    var duration by mutableLongStateOf(0L)
        private set
    var interaction by mutableIntStateOf(0)
        private set
    var toast by mutableStateOf<String?>(null)
    var toastSeq by mutableIntStateOf(0)
        private set
    private var anchorPos by mutableLongStateOf(0L)
    private var anchorAt by mutableLongStateOf(SystemClock.elapsedRealtime())

    /** Something on screen wants the D-pad; otherwise the keys control the film directly. */
    val takesKeys: Boolean get() = visible || upNext || error != null

    fun position(now: Long = SystemClock.elapsedRealtime()): Long {
        val p = anchorPos + if (paused) 0L else (now - anchorAt) / 1000L
        return if (duration > 0) p.coerceIn(0L, duration) else p.coerceAtLeast(0L)
    }

    fun sync(pos: Long, dur: Long, isPaused: Boolean?) {
        anchorPos = pos
        anchorAt = SystemClock.elapsedRealtime()
        if (dur > 0) duration = dur
        if (isPaused != null) paused = isPaused
    }

    fun markPaused(p: Boolean) {
        val now = SystemClock.elapsedRealtime()
        anchorPos = position(now); anchorAt = now; paused = p
    }

    fun nudge(delta: Int) {
        val now = SystemClock.elapsedRealtime()
        anchorPos = (position(now) + delta).coerceAtLeast(0L); anchorAt = now
    }

    fun reset() {
        sync(0L, 0L, false)
        duration = 0L
        ended = false; upNext = false; skipTo = null; skipPill = false; audioRefused = false; error = null
    }

    fun bump() { interaction++ }
    fun showToast(text: String) { toast = text; toastSeq++ }
}

class HudActions(
    val seek: (Int) -> Unit, val toggle: () -> Unit, val next: () -> Unit, val cancelNext: () -> Unit, val skip: () -> Unit,
    val failover: () -> Unit, val retry: () -> Unit, val exit: () -> Unit
)

private val HudScrim = Brush.verticalGradient(listOf(Color.Transparent, Obsidian.Bg.copy(alpha = 0.7f), Obsidian.Bg.copy(alpha = 0.9f)))

@Composable
fun PlayerHud(core: CineCore, s: HudState, act: HudActions) {
    val ui = LocalUi.current
    val cfg by core.settings.config.collectAsState()
    val room by core.party.state.collectAsState()
    LaunchedEffect(s.visible, s.interaction, s.paused) { if (s.visible && !s.paused) { delay(6_000); s.visible = false } }
    LaunchedEffect(s.toastSeq) { if (s.toast != null) { delay(1_500); s.toast = null } }
    Box(Modifier.fillMaxSize()) {
        DimOverlay(cfg.dim, cfg.warm)
        if (s.loading && s.error == null) Loading(Modifier.align(Alignment.Center))
        AnimatedVisibility(s.visible && s.error == null, enter = fadeIn(Tokens.Motion.fade), exit = fadeOut(Tokens.Motion.fade)) {
            Box(Modifier.fillMaxSize()) {
                HudPanel(core, s, act, Modifier.align(Alignment.BottomCenter))
            }
        }
        room?.let { if (s.visible) Box(Modifier.align(Alignment.TopEnd).padding(end = ui.side, top = ui.top)) { ReadyDots(it, core.party.device) } }
        val note = s.status ?: s.toast
        if (note != null && !s.visible && s.error == null) Text(
            note, style = Txt.Button, color = Obsidian.Text,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = ui.top).glass(PillShape).padding(horizontal = 22.dp, vertical = 10.dp)
        )
        when {
            s.error != null -> ErrorCard(s, act, Modifier.align(Alignment.Center))
            s.upNext && !s.visible -> UpNextCard(s, cfg.autoplayNext, act, Modifier.align(Alignment.BottomEnd).padding(end = ui.side, bottom = ui.bottom))
            s.skipPill && !s.visible -> Text(
                "OK: Intro überspringen", style = Txt.Button, color = Obsidian.Bg,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = ui.side, bottom = ui.bottom).background(Obsidian.Text, PillShape).padding(horizontal = 22.dp, vertical = 12.dp)
            )
        }
    }
}

@Composable
private fun UpNextCard(s: HudState, auto: Boolean, act: HudActions, modifier: Modifier) {
    val fr = remember { FocusRequester() }
    var left by remember { mutableIntStateOf(COUNTDOWN) }
    LaunchedEffect(Unit) { fr.requestFocusWhenReady() }
    LaunchedEffect(auto) {
        if (!auto) return@LaunchedEffect
        while (left > 0) { delay(1_000); if (!s.paused || s.ended) left-- }
        act.next()
    }
    Column(
        modifier.widthIn(max = 420.dp).glass(PanelShape).padding(22.dp).focusProperties { exit = { FocusRequester.Cancel } }.focusGroup(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(if (auto) "Nächste Folge in $left s" else "Nächste Folge", style = Txt.Section)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Pill("Jetzt ansehen", act.next, Icons.Filled.PlayArrow, PillKind.PRIMARY, Modifier.focusRequester(fr))
            Pill("Abbrechen", act.cancelNext)
        }
    }
}

@Composable
private fun ErrorCard(s: HudState, act: HudActions, modifier: Modifier) {
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { fr.requestFocusWhenReady() }
    Column(
        modifier.widthIn(max = 620.dp).glass(PanelShape).padding(26.dp).focusProperties { exit = { FocusRequester.Cancel } }.focusGroup(),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(s.error.orEmpty(), style = Txt.Body)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (s.canFailover) Pill("Nächste Quelle", act.failover, kind = PillKind.PRIMARY, modifier = Modifier.focusRequester(fr))
            Pill("Erneut versuchen", act.retry, kind = if (s.canFailover) PillKind.GLASS else PillKind.PRIMARY, modifier = if (s.canFailover) Modifier else Modifier.focusRequester(fr))
            Pill("Beenden", act.exit)
        }
    }
}

@Composable
private fun HudPanel(core: CineCore, s: HudState, act: HudActions, modifier: Modifier) {
    val ui = LocalUi.current
    val playFr = remember { FocusRequester() }
    var tools by remember { mutableStateOf(false) }
    // Also when the focused button disappears, e.g. after skipping the intro.
    var inside by remember { mutableStateOf(false) }
    LaunchedEffect(inside) { if (!inside) playFr.requestFocusWhenReady() }
    // One-second tick only while the panel is on screen.
    val tick by produceState(SystemClock.elapsedRealtime()) { while (true) { delay(1_000); value = SystemClock.elapsedRealtime() } }
    Column(
        modifier.fillMaxWidth().background(HudScrim).padding(start = ui.side, end = ui.side, top = 110.dp, bottom = ui.bottom - 12.dp)
            .onFocusChanged { inside = it.hasFocus }
            .focusProperties { exit = { FocusRequester.Cancel } }   // the focus never leaks into the web view
            .focusGroup(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column {
            Text(s.title, style = Txt.Title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOf(s.label, s.route).filter { it.isNotEmpty() }.joinToString("   ·   "), style = Txt.Meta)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(clockText(s.position(tick)), style = Txt.Meta, color = Obsidian.Text)
            SeekBar(s, { tick }, act.seek, Modifier.weight(1f))
            Text(if (s.duration > 0) clockText(s.duration) else "--:--", style = Txt.Meta)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Pill(if (s.paused) "Abspielen" else "Pause", act.toggle, if (s.paused) Icons.Filled.PlayArrow else Glyphs.Pause, PillKind.PRIMARY, Modifier.focusRequester(playFr))
            if (s.skipTo != null) Pill("Intro überspringen", act.skip)
            if (s.hasNext) Pill("Nächste Folge", act.next, Glyphs.SkipNext)
            Pill("Bild und Ton", { tools = !tools })
            if (s.canFailover) Pill("Andere Quelle", act.failover)
        }
        if (tools) Tools(core, s)
    }
}

@Composable
private fun Tools(core: CineCore, s: HudState) {
    val cfg by core.settings.config.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            Stepper("Abdunkeln", cfg.dim, 0..70, 10, " %") { v -> s.bump(); core.settings.update { it.copy(dim = v) } }
            Stepper("Wärme", cfg.warm, 0..60, 10, " %") { v -> s.bump(); core.settings.update { it.copy(warm = v) } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(NightAudio.OFF, NightAudio.NIGHT, NightAudio.DIALOGUE).forEach { m -> Choice(NightAudio.label(m), cfg.nightAudio == m) { s.bump(); core.settings.update { it.copy(nightAudio = m) } } }
            if (s.audioRefused) Text("Diese Quelle erlaubt keine Tonbearbeitung.", style = Txt.Meta)
        }
    }
}

/** Focusable scrubber: LEFT and RIGHT jump 10 s, slowed down while the key repeats. Drawn in the draw phase only. */
@Composable
private fun SeekBar(s: HudState, now: () -> Long, onSeek: (Int) -> Unit, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val grow = animateFloatAsState(if (focused) 1f else 0f, Tokens.Motion.focus, label = "bar")
    val accent = LocalAccent.current
    val last = remember { LongArray(1) }
    Box(
        modifier.height(28.dp)
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                val d = when (e.key) { Key.DirectionLeft -> -10; Key.DirectionRight -> 10; else -> return@onKeyEvent false }
                val t = SystemClock.uptimeMillis()
                if (t - last[0] >= 220) { last[0] = t; onSeek(d) }
                true
            }
            .focusable(interactionSource = interaction)
            .drawBehind {
                val p = grow.value.coerceIn(0f, 1f)
                val h = (4f + 3f * p) * density
                val y = size.height / 2f
                val dur = s.duration
                val frac = if (dur > 0) (s.position(now()).toFloat() / dur).coerceIn(0f, 1f) else 0f
                val r = CornerRadius(h / 2f)
                drawRoundRect(Color.White.copy(alpha = 0.25f), Offset(0f, y - h / 2f), Size(size.width, h), r)
                drawRoundRect(accent, Offset(0f, y - h / 2f), Size(size.width * frac, h), r)
                if (p > 0.01f) drawCircle(Color.White, radius = 8f * density * p, center = Offset(size.width * frac, y))
            }
    )
}
