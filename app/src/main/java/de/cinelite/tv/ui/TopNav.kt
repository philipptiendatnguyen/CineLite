@file:OptIn(ExperimentalComposeUiApi::class)

package de.cinelite.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

// ---- BACK chain ---------------------------------------------------------------------------

/**
 * Screen-level BACK steps (collapse search, rows -> top, ...). Consulted newest-first by the single
 * activity BackHandler, so precedence never depends on OnBackPressedDispatcher registration order.
 */
@Stable
class BackChain {
    private class Entry(val enabled: () -> Boolean, val action: () -> Unit)
    private val entries = ArrayList<Entry>()

    fun handle(): Boolean {
        for (i in entries.indices.reversed()) {
            val e = entries[i]
            if (e.enabled()) { e.action(); return true }
        }
        return false
    }

    internal fun add(enabled: () -> Boolean, action: () -> Unit): Any = Entry(enabled, action).also { entries.add(it) }
    internal fun remove(token: Any) { entries.remove(token) }
}

val LocalBackChain = staticCompositionLocalOf { BackChain() }

@Composable
fun BackIntercept(enabled: Boolean, action: () -> Unit) {
    val chain = LocalBackChain.current
    val on by rememberUpdatedState(enabled)
    val act by rememberUpdatedState(action)
    DisposableEffect(chain) {
        val token = chain.add({ on }, { act() })
        onDispose { chain.remove(token) }
    }
}

// ---- Floating navigation pill -------------------------------------------------------------

class NavTab(val route: String, val label: String?, val icon: ImageVector? = null)

val NavTabs = listOf(
    NavTab("start", "Start"),
    NavTab("movies", "Filme"),
    NavTab("series", "Serien"),
    NavTab("anime", "Anime"),
    NavTab("watchlist", "Merkliste"),
    NavTab("search", null, Icons.Filled.Search),
    NavTab("settings", null, Icons.Filled.Settings)
)

/** Focus handles of the nav pill, owned by the activity so BACK can jump into it. */
@Stable
class NavFocus {
    val group = FocusRequester()
    val tabs: Map<String, FocusRequester> = NavTabs.associate { it.route to FocusRequester() }
    var hasFocus = false
        internal set
}

/**
 * Glass capsule nav. D-Pad UP from any top row enters it on the selected tab; LEFT/RIGHT stop at its
 * ends (no wrap-around focus trap), DOWN returns to the content below.
 */
@Composable
fun TopNav(route: String, focus: NavFocus, onTab: (String) -> Unit) {
    val selected by rememberUpdatedState(route)
    Row(
        Modifier.fillMaxWidth().padding(start = Safe.H, end = Safe.H, top = Safe.V),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            remember {
                buildAnnotatedString {
                    append("CineLite")
                    withStyle(SpanStyle(color = Palette.Accent)) { append(".") }
                }
            },
            color = Palette.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp
        )
        Spacer(Modifier.width(28.dp))
        Row(
            Modifier
                .focusRequester(focus.group)
                .onFocusChanged { focus.hasFocus = it.hasFocus }
                .focusProperties {
                    enter = { focus.tabs[selected] ?: FocusRequester.Default }
                    exit = { dir ->
                        if (dir == FocusDirection.Left || dir == FocusDirection.Right) FocusRequester.Cancel
                        else FocusRequester.Default
                    }
                }
                .focusGroup()
                .glass(PillShape)
                .padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            NavTabs.forEach { t ->
                TvPill(
                    t.label, { onTab(t.route) },
                    Modifier.focusRequester(focus.tabs.getValue(t.route)),
                    icon = t.icon, style = PillStyle.Tab, selected = t.route == route
                )
            }
        }
    }
}

/** Soft scrim behind the floating nav on scrolling screens (posters slide beneath it). */
fun Modifier.navScrim(): Modifier = this.background(
    Brush.verticalGradient(listOf(Palette.Bg.copy(alpha = 0.92f), Palette.Bg.copy(alpha = 0.6f), Color.Transparent))
)

/** Subtle radial ambience, drawn as two bounded circles (no full-screen gradient passes). */
fun Modifier.ambient(): Modifier = this.drawWithCache {
    val r1 = size.width * 0.55f
    val c1 = Offset(size.width * 0.1f, size.height * 0.02f)
    val b1 = Brush.radialGradient(listOf(Color(0x2E3A5BA0), Color.Transparent), c1, r1)
    val r2 = size.width * 0.42f
    val c2 = Offset(size.width * 0.96f, size.height)
    val b2 = Brush.radialGradient(listOf(Color(0x1AFF3B4E), Color.Transparent), c2, r2)
    onDrawBehind {
        drawCircle(b1, r1, c1)
        drawCircle(b2, r2, c2)
    }
}

// ---- Exit confirmation --------------------------------------------------------------------

@Composable
fun ExitDialog(onExit: () -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.width(460.dp).glass(PanelShape).padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("CineLite beenden?", style = Type.Title)
            Text("Du kannst jederzeit dort weiterschauen, wo du aufgehört hast.", style = Type.Body)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                val cancelFr = rememberAutoFocus(true)
                TvPill("Abbrechen", onDismiss, Modifier.focusRequester(cancelFr), style = PillStyle.Primary)
                TvPill("Beenden", onExit)
            }
        }
    }
}
