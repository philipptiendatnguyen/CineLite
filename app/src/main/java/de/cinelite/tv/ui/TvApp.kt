@file:OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)

package de.cinelite.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import de.cinelite.core.CineCore
import de.cinelite.core.Overscan
import de.cinelite.core.PlayTarget
import de.cinelite.ui.CineRoot
import de.cinelite.ui.ConfirmSheet
import de.cinelite.ui.FocusMemory
import de.cinelite.ui.FollowParty
import de.cinelite.ui.Gate
import de.cinelite.ui.KeepVisibleSpec
import de.cinelite.ui.LocalUi
import de.cinelite.ui.NavBar
import de.cinelite.ui.Navigator
import de.cinelite.ui.Obsidian
import de.cinelite.ui.Overlays
import de.cinelite.ui.OverscanScreen
import de.cinelite.ui.PageFocus
import de.cinelite.ui.PlatformHost
import de.cinelite.ui.Screen
import de.cinelite.ui.ScreenHost
import de.cinelite.ui.Txt
import de.cinelite.ui.UiMetrics
import de.cinelite.ui.frosted
import kotlinx.coroutines.delay

/** Space the projector cuts off, plus type that reads from three metres. Shared by the app and the player. [navRows]: rows of the bar on top. */
@Composable
fun TvFrame(o: Overscan, navRows: Int, content: @Composable () -> Unit) {
    val side = minOf(o.left, o.right)
    val density = LocalDensity.current
    val ui = remember(o, navRows) {
        UiMetrics(side.dp, (o.top + when (navRows) { 0 -> 12; 1 -> 60; else -> 96 }).dp, o.bottom.dp + 24.dp, 118.dp, compact = false, tv = true)
    }
    CompositionLocalProvider(LocalUi provides ui, LocalDensity provides remember(density) { Density(density.density, density.fontScale * 1.08f) }) {
        Box(Modifier.fillMaxSize().padding(start = (o.left - side).dp, end = (o.right - side).dp)) { content() }
    }
}

/** Root of the remote-control UI. The pages are the shared ones; home, navigation and player are built for TV. */
@Composable
fun TvApp(core: CineCore, host: PlatformHost, nav: Navigator, link: Pair<String, String>?, onExit: () -> Unit) {
    val cfg by core.settings.config.collectAsState()
    val focus = remember { TvFocus() }
    CineRoot(core, host, paint = { !focus.covered || cfg.overscan.left != cfg.overscan.right }) {
        TvFrame(cfg.overscan, if (nav.inParts) 2 else if (nav.stack.isEmpty()) 1 else 0) {
            Gate(core, link) {
                if (!cfg.overscanDone) OverscanScreen(core) { core.settings.update { it.copy(overscanDone = true) } }
                else TvShell(core, nav, focus, onExit)
            }
        }
    }
}

/** Focus handles of the navigation, plus the step BACK takes inside the current page before it leaves it. */
@Stable
class TvFocus {
    val main = FocusRequester()
    val sub = FocusRequester()
    private val items = HashMap<String, FocusRequester>()
    fun item(key: String): FocusRequester = items.getOrPut(key) { FocusRequester() }
    var navFocused = false
    var backStep: (() -> Boolean)? = null
    /** The page fills the screen with an opaque picture; nothing has to be painted behind it. */
    var covered by mutableStateOf(false)
}

@Composable
private fun TvShell(core: CineCore, nav: Navigator, focus: TvFocus, onExit: () -> Unit) {
    val searchFocus = remember { FocusRequester() }
    val fm = LocalFocusManager.current
    val margin = with(LocalDensity.current) { 96.dp.toPx() }
    var exitAsk by remember { mutableStateOf(false) }
    /** The row of the bar right above the page. */
    fun bar() = if (nav.inParts) focus.sub else focus.main
    FollowParty(core, nav)
    CompositionLocalProvider(LocalBringIntoViewSpec provides remember(margin) { KeepVisibleSpec(margin) }) {
        Overlays(core, nav) {
            Box(Modifier.fillMaxSize()) {
                WarmType()
                ScreenHost(core, nav, searchFocus, above = { if (nav.stack.isEmpty()) bar() else null }) { hub -> TvHub(core, hub, nav, focus) }
                if (nav.stack.isEmpty()) TvNav(core, nav, focus) { s -> if (s == nav.tab) fm.moveFocus(FocusDirection.Down) else nav.selectTab(s) }
            }
        }
    }
    // One order for BACK everywhere: page step, close page, jump to the navigation, home, leave.
    BackHandler {
        when {
            nav.stack.isEmpty() && focus.backStep?.invoke() == true -> Unit
            nav.stack.isNotEmpty() -> nav.back()
            !focus.navFocused -> runCatching { bar().requestFocus() }
            nav.tab != Screen.Home -> {
                FocusMemory.keepNavFocus = true
                val home = focus.item((if (nav.inParts) "sub-" else "main-") + Screen.Home.id)
                nav.selectTab(Screen.Home)
                runCatching { home.requestFocus() }
            }
            else -> exitAsk = true
        }
    }
    if (exitAsk) ConfirmSheet("CineLite beenden?", "Du kannst jederzeit dort weiterschauen, wo du aufgehört hast.", "Beenden", { exitAsk = false }, onExit)
}

/**
 * Every letter in every size of the start page, once and too faint to see. One that shows up for the first time is
 * drawn and sent to the graphics chip in that very frame, which takes a projector 10 to 30 ms. Here that happens while
 * nothing moves, one size after the other. Not on a worker: Compose sends all text through one shared canvas.
 */
@Composable
private fun WarmType() {
    val measurer = rememberTextMeasurer(0)
    val card = LocalUi.current.card
    var line by remember { mutableStateOf<TextLayoutResult?>(null) }
    LaunchedEffect(Unit) {
        delay(1_200)
        val styles = listOf(0, 20, 40).map { Txt.hero("x".repeat(it), false) } + Txt.Section + Txt.CardTitle + Txt.NavLabel + Txt.Meta.copy(color = Obsidian.Text) + Txt.Meta + Txt.Body
        (styles.map { it to LETTERS } + (Txt.rank(card) to "0123456789")).forEach { (s, letters) ->
            line = measurer.measure(letters, if (s.color.isSpecified) s else s.copy(color = Obsidian.Text), softWrap = false)
            delay(50)
        }
        line = null
    }
    Spacer(Modifier.fillMaxSize().drawBehind { line?.let { drawText(it, alpha = 0.01f) } })
}

private const val LETTERS = "ABCDEFGHIJ KLMNOPQRST UVWXYZÄÖÜ abcdefghij klmnopqrst uvwxyzäöüß 0123456789 .,:;-–!?&'’()/•·★…"

/**
 * UP from the top of any page lands on the current tab. DOWN goes row by row and then to [PageFocus.entry], the
 * first control of the page, wherever that lies on screen; LEFT and RIGHT stop at the ends.
 */
@Composable
private fun TvNav(core: CineCore, nav: Navigator, focus: TvFocus, onTab: (Screen) -> Unit) {
    val ui = LocalUi.current
    // The picture of a hub page has the tint of the bar painted in.
    Spacer(Modifier.fillMaxWidth().height(ui.top - 8.dp).frosted(if (focus.covered) 0f else 1f))
    Box(Modifier.padding(start = ui.side, end = ui.side, top = ui.top - if (nav.inParts) 92.dp else 56.dp).onFocusChanged { focus.navFocused = it.hasFocus }) {
        NavBar(
            core, nav, sides = true, onOpen = onTab,
            group = { row ->
                Modifier.focusRequester(if (row == "main") focus.main else focus.sub).focusProperties {
                    onEnter = { focus.item(row + "-" + (if (row == "main") nav.mainTab else nav.tab).id).requestFocus() }
                    onExit = { if (requestedFocusDirection == FocusDirection.Left || requestedFocusDirection == FocusDirection.Right) cancelFocusChange() }
                }.focusGroup()
            },
            item = { key ->
                val first = key.startsWith("main-")
                Modifier.focusRequester(focus.item(key)).focusProperties {
                    up = if (first) FocusRequester.Cancel else focus.main
                    down = if (first && nav.inParts) focus.sub else nav.page?.entry ?: FocusRequester.Default
                }
            }
        )
    }
}

/** Opens the TV player; kept here so every caller passes the same target. */
fun tvNavigator(open: (PlayTarget) -> Unit) = Navigator(onPlay = open)
