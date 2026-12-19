@file:OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)

package de.cinelite.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager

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
import de.cinelite.ui.LocalNav
import de.cinelite.ui.LocalUi
import de.cinelite.ui.NavBar
import de.cinelite.ui.Navigator
import de.cinelite.ui.PageFocus
import de.cinelite.ui.Obsidian
import de.cinelite.ui.OverscanScreen

import de.cinelite.ui.PlatformHost
import de.cinelite.ui.Screen
import de.cinelite.ui.ScreenHost
import de.cinelite.ui.Tabs
import de.cinelite.ui.UiMetrics

private val NavHeight = 52.dp

/** Space the projector cuts off, plus type that reads from three metres. Shared by the app and the player. */
@Composable
fun TvFrame(o: Overscan, navShown: Boolean, content: @Composable () -> Unit) {
    val side = minOf(o.left, o.right)
    val density = LocalDensity.current
    val ui = remember(o, navShown) {
        UiMetrics(side.dp, o.top.dp + if (navShown) NavHeight + 8.dp else 12.dp, o.bottom.dp + 24.dp, 118.dp, compact = false, tv = true)
    }
    CompositionLocalProvider(LocalUi provides ui, LocalDensity provides remember(density) { Density(density.density, density.fontScale * 1.08f) }) {
        Box(Modifier.fillMaxSize().padding(start = (o.left - side).dp, end = (o.right - side).dp)) { content() }
    }
}

/** Root of the remote-control UI. The pages are the shared ones; home, navigation and player are built for TV. */
@Composable
fun TvApp(core: CineCore, host: PlatformHost, nav: Navigator, link: Pair<String, String>?, onExit: () -> Unit) {
    val cfg by core.settings.config.collectAsState()
    CineRoot(core, host, paint = false) {
        TvFrame(cfg.overscan, navShown = nav.stack.isEmpty()) {
            Gate(core, link) {
                if (!cfg.overscanDone) OverscanScreen(core) { core.settings.update { it.copy(overscanDone = true) } }
                else TvShell(core, nav, onExit)
            }
        }
    }
}

/** Focus handles of the navigation, plus the step BACK takes inside the current page before it leaves it. */
@Stable
class TvFocus {
    val nav = FocusRequester()
    val tabs: Map<String, FocusRequester> = (Tabs.map { it.screen } + Screen.Profiles).associate { it.id to FocusRequester() }
    var navFocused = false
    var backStep: (() -> Boolean)? = null
}

@Composable
private fun TvShell(core: CineCore, nav: Navigator, onExit: () -> Unit) {
    val focus = remember { TvFocus() }
    val searchFocus = remember { FocusRequester() }
    val fm = LocalFocusManager.current
    val margin = with(LocalDensity.current) { 96.dp.toPx() }
    var exitAsk by remember { mutableStateOf(false) }
    FollowParty(core, nav)
    CompositionLocalProvider(LocalNav provides nav, LocalBringIntoViewSpec provides remember(margin) { KeepVisibleSpec(margin) }) {
        Box(Modifier.fillMaxSize()) {
            ScreenHost(core, nav, searchFocus) { hub -> TvHub(core, hub, nav, focus) }
            if (nav.stack.isEmpty()) {
                if (nav.tab !is Screen.Hub) Box(Modifier.fillMaxWidth().height(110.dp).background(NavScrim))
                TvNav(nav, focus) { s -> if (s == nav.tab) fm.moveFocus(FocusDirection.Down) else if (s == Screen.Profiles) nav.push(s) else nav.selectTab(s) }
            }
        }
    }
    // One order for BACK everywhere: page step, close page, jump to the navigation, home, leave.
    BackHandler {
        when {
            nav.stack.isEmpty() && focus.backStep?.invoke() == true -> Unit
            nav.stack.isNotEmpty() -> nav.back()
            !focus.navFocused -> runCatching { focus.nav.requestFocus() }
            nav.tab != Screen.Home -> {
                FocusMemory.keepNavFocus = true
                nav.selectTab(Screen.Home)
                runCatching { focus.tabs.getValue(Screen.Home.id).requestFocus() }
            }
            else -> exitAsk = true
        }
    }
    if (exitAsk) ConfirmSheet("CineLite beenden?", "Du kannst jederzeit dort weiterschauen, wo du aufgehört hast.", "Beenden", { exitAsk = false }, onExit)
}

private val NavScrim = Brush.verticalGradient(listOf(Obsidian.Bg, Obsidian.Bg.copy(alpha = 0.85f), Color.Transparent))

/**
 * UP from the top of any page lands on the current tab. From every item DOWN goes to [PageFocus.entry], the
 * last or first control of the page, wherever that lies on screen; LEFT and RIGHT stop at the ends.
 */
@Composable
private fun TvNav(nav: Navigator, focus: TvFocus, onTab: (Screen) -> Unit) {
    val ui = LocalUi.current
    Box(Modifier.padding(start = ui.side, end = ui.side, top = ui.top - NavHeight - 4.dp)) {
        NavBar(
            nav, sides = true, onOpen = onTab,
            group = Modifier.focusRequester(focus.nav).onFocusChanged { focus.navFocused = it.hasFocus }
                .focusProperties {
                    onEnter = { focus.tabs[nav.tab.id]?.requestFocus() }
                    onExit = { if (requestedFocusDirection == FocusDirection.Left || requestedFocusDirection == FocusDirection.Right) cancelFocusChange() }
                }
                .focusGroup(),
            item = { s ->
                Modifier.focusRequester(focus.tabs.getValue(s.id)).focusProperties {
                    down = nav.page?.entry ?: FocusRequester.Default
                    up = FocusRequester.Cancel
                }
            }
        )
    }
}

/** Opens the TV player; kept here so every caller passes the same target. */
fun tvNavigator(open: (PlayTarget) -> Unit) = Navigator(onPlay = open)
