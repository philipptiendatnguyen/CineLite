@file:OptIn(ExperimentalComposeUiApi::class)

package de.cinelite.tv.player

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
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
import de.cinelite.tv.ui.PanelShape
import de.cinelite.tv.ui.Palette
import de.cinelite.tv.ui.PillShape
import de.cinelite.tv.ui.PillStyle
import de.cinelite.tv.ui.Safe
import de.cinelite.tv.ui.TvIcons
import de.cinelite.tv.ui.TvPill
import de.cinelite.tv.ui.Type
import de.cinelite.tv.ui.glass
import de.cinelite.tv.ui.rememberFocusAnim
import de.cinelite.tv.ui.requestFocusWhenReady
import kotlinx.coroutines.delay

/**
 * Player overlay state. Position is extrapolated from the last bridge report (anchor + elapsed time),
 * so the embed only has to report every few seconds and the HUD still ticks smoothly.
 * Written from the activity; read only by the visible HUD (hidden HUD -> zero recomposition).
 */
@Stable
class HudState(val title: String) {
    var visible by mutableStateOf(false)
    var paused by mutableStateOf(false)
        private set
    var label by mutableStateOf("")
    var hasNext by mutableStateOf(false)
    var duration by mutableLongStateOf(0L)
        private set
    var interaction by mutableIntStateOf(0)
        private set
    var toast by mutableStateOf<String?>(null)
    var toastSeq by mutableIntStateOf(0)
        private set
    private var anchorPos by mutableLongStateOf(0L)
    private var anchorAt by mutableLongStateOf(SystemClock.elapsedRealtime())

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

    fun reset() { sync(0L, 0L, false); duration = 0L }
    fun bump() { interaction++ }
    fun showToast(text: String) { toast = text; toastSeq++ }
}

private fun clock(sec: Long): String {
    val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

private val HudScrim = Brush.verticalGradient(listOf(Color.Transparent, Color(0xD9000000)))

@Composable
fun PlayerHud(s: HudState, onSeek: (Int) -> Unit, onToggle: () -> Unit, onNext: () -> Unit) {
    // Auto-hide after 6 s without input (stays while paused).
    LaunchedEffect(s.visible, s.interaction, s.paused) {
        if (s.visible && !s.paused) { delay(6000); s.visible = false }
    }
    LaunchedEffect(s.toastSeq) {
        if (s.toast != null) { delay(1300); s.toast = null }
    }
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(s.visible, enter = fadeIn(tween(150)), exit = fadeOut(tween(220))) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(300.dp).background(HudScrim))
                HudPanel(s, onSeek, onToggle, onNext, Modifier.align(Alignment.BottomCenter))
            }
        }
        val t = s.toast
        if (t != null && !s.visible) {
            Text(
                t, style = Type.Button, color = Palette.Text,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = Safe.V)
                    .glass(PillShape).padding(horizontal = 22.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun HudPanel(s: HudState, onSeek: (Int) -> Unit, onToggle: () -> Unit, onNext: () -> Unit, modifier: Modifier) {
    val playFr = remember { FocusRequester() }
    LaunchedEffect(Unit) { playFr.requestFocusWhenReady() }
    // 1 s tick only while the HUD is on screen.
    val tick by produceState(SystemClock.elapsedRealtime()) {
        while (true) { delay(1000); value = SystemClock.elapsedRealtime() }
    }
    Column(
        modifier
            .padding(horizontal = Safe.H, vertical = Safe.V)
            .fillMaxWidth()
            .glass(PanelShape)
            .padding(horizontal = 26.dp, vertical = 20.dp)
            .focusProperties { exit = { FocusRequester.Cancel } }   // focus never leaks to the WebView
            .focusGroup(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column {
            Text(s.title, style = Type.Title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (s.label.isNotEmpty()) Text(s.label, style = Type.Meta)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(clock(s.position(tick)), style = Type.Meta, color = Palette.Text)
            SeekBar(s, { tick }, onSeek, Modifier.weight(1f))
            Text(if (s.duration > 0) clock(s.duration) else "--:--", style = Type.Meta)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            TvPill("10 s", { onSeek(-10) }, icon = TvIcons.Rewind)
            TvPill(
                if (s.paused) "Abspielen" else "Pause", onToggle, Modifier.focusRequester(playFr),
                icon = if (s.paused) Icons.Filled.PlayArrow else TvIcons.Pause, style = PillStyle.Primary
            )
            TvPill("10 s", { onSeek(10) }, icon = TvIcons.Forward)
            if (s.hasNext) TvPill("Nächste Folge", onNext, icon = TvIcons.SkipNext)
        }
    }
}

/** Focusable scrubber: LEFT/RIGHT seek ±10 s (throttled for key repeat). Drawn entirely in draw phase. */
@Composable
private fun SeekBar(s: HudState, now: () -> Long, onSeek: (Int) -> Unit, modifier: Modifier) {
    val anim = rememberFocusAnim()
    val last = remember { LongArray(1) }
    Box(
        modifier
            .height(28.dp)
            .onFocusChanged { anim.onFocus(it.isFocused) }
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                val d = when (e.key) { Key.DirectionLeft -> -10; Key.DirectionRight -> 10; else -> return@onKeyEvent false }
                val t = SystemClock.uptimeMillis()
                if (t - last[0] >= 220) { last[0] = t; onSeek(d) }
                true
            }
            .focusable()
            .drawBehind {
                val p = anim.value.coerceIn(0f, 1f)
                val h = (4f + 3f * p) * density
                val y = size.height / 2f
                val dur = s.duration
                val frac = if (dur > 0) (s.position(now()).toFloat() / dur).coerceIn(0f, 1f) else 0f
                val r = CornerRadius(h / 2f)
                drawRoundRect(Color.White.copy(alpha = 0.25f), Offset(0f, y - h / 2f), Size(size.width, h), r)
                drawRoundRect(Palette.Accent, Offset(0f, y - h / 2f), Size(size.width * frac, h), r)
                if (p > 0.01f) drawCircle(Color.White, radius = 8f * density * p, center = Offset(size.width * frac, y))
            }
    )
}
