@file:OptIn(ExperimentalFoundationApi::class)

package de.cinelite.tv.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import de.cinelite.core.CineCore
import de.cinelite.core.HubId
import de.cinelite.core.HubState
import de.cinelite.core.Media
import de.cinelite.core.QuickFilter
import de.cinelite.core.label
import de.cinelite.core.minutesLeft
import de.cinelite.core.toMedia
import de.cinelite.ui.Backdrop
import de.cinelite.ui.BrandRow
import de.cinelite.ui.CenterMessage
import de.cinelite.ui.ContinueCard
import de.cinelite.ui.FirstControl
import de.cinelite.ui.FocusMemory
import de.cinelite.ui.FreshRow
import de.cinelite.ui.HubStudios
import de.cinelite.ui.InfoLine
import de.cinelite.ui.LocalQuality
import de.cinelite.ui.LocalUi
import de.cinelite.ui.MediaRowView
import de.cinelite.ui.MoodRow
import de.cinelite.ui.Navigator
import de.cinelite.ui.Pill
import de.cinelite.ui.PillKind
import de.cinelite.ui.PivotSpec
import de.cinelite.ui.QuickFilterRow
import de.cinelite.ui.Screen
import de.cinelite.ui.ShelfRow
import de.cinelite.ui.SkeletonRow
import de.cinelite.ui.SlideDots
import de.cinelite.ui.TitleArt
import de.cinelite.ui.Tokens
import de.cinelite.ui.Txt
import de.cinelite.ui.backdropRequest
import de.cinelite.ui.cardRequest
import de.cinelite.ui.onKey
import de.cinelite.ui.playLabel
import de.cinelite.ui.rememberHub
import de.cinelite.ui.rememberInfo
import de.cinelite.ui.rememberShelves
import de.cinelite.ui.requestFocusWhenReady
import de.cinelite.ui.resumeTarget
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private val Collapse = spring<Float>(dampingRatio = 1f, stiffness = 380f)
private const val BACKDROP_W = 1280
private const val BACKDROP_H = 720
/** Resting this long on something that OK would play gets the player ready. */
private const val INTENT_MS = 900L

/**
 * The title in the spotlight follows the focus, but only once it rests for a moment. Read it in the small
 * composables below only: a read in [HubContent] would rebuild the whole page on every key press.
 */
@Stable
private class Spotlight(hero: List<Media>) {
    /** A refresh changes the list, never the title someone is looking at. */
    var hero by mutableStateOf(hero)
    var focused by mutableStateOf(hero.first())
    var shown by mutableStateOf(hero.first())
    var inRows by mutableStateOf(false)
    /** OK on the focused card starts playback. */
    var playable by mutableStateOf(false)
    /** Counts the keys pressed on the buttons. */
    var keys by mutableIntStateOf(0)

    fun focus(m: Media, play: Boolean = false) { focused = m; playable = play }

    /** Place of the title on screen among the hero titles; a card that is none of them counts as the first. */
    val slide: Int get() = hero.indexOfFirst { it.key == shown.key }.coerceAtLeast(0)
    fun turn(by: Int) = focus(hero[(slide + by).mod(hero.size)])
}

/** Immersive hub page: the focused title fills the screen, the rows slide up over it. */
@Composable
fun TvHub(core: CineCore, id: HubId, nav: Navigator, focus: TvFocus) {
    val store = rememberHub(core, id)
    val state by store.state.collectAsState()
    val me by core.library.active.collectAsState()
    when {
        // Another profile starts at the top, not on the title someone else was looking at.
        state.hero.isNotEmpty() -> key(store, me) { HubContent(core, id, state, nav, focus) }
        state.error != null -> CenterMessage(state.error.orEmpty(), "Erneut versuchen") { store.refresh(force = true) }
        else -> Column(Modifier.fillMaxSize().padding(top = 300.dp)) { SkeletonRow() }
    }
}

@Composable
private fun HubContent(core: CineCore, id: HubId, state: HubState, nav: Navigator, focus: TvFocus) {
    val ui = LocalUi.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val home = id == HubId.HOME
    val progress by core.library.progress.collectAsState(core.library.progressNow())
    val fresh by core.episodes.fresh.collectAsState()
    var active by remember { mutableStateOf(emptySet<QuickFilter>()) }
    val shelves = rememberShelves(core, id, state, active)
    val restoring = remember { FocusMemory.tag != null }
    val spot = remember { Spotlight(state.hero).apply { inRows = restoring } }
    SideEffect { spot.hero = state.hero }
    val playFr = remember { FocusRequester() }
    // 0: hero buttons visible, 1: rows slid up. Read while drawing only.
    val collapse = remember { Animatable(if (restoring) 1f else 0f) }
    val quality = LocalQuality.current
    // The next rows are built while nothing moves; building them during the scroll is what made it stutter.
    val list = rememberLazyListState(remember(quality) { LazyLayoutCacheWindow(ahead = 260.dp * quality.ahead, behind = 260.dp) })
    val density = LocalDensity.current
    val pivot = remember(density) { PivotSpec(0f, 0f, with(density) { 34.dp.toPx() }) }

    FirstControl(playFr)
    SpotlightEffects(core, spot)
    LaunchedEffect(Unit) {
        if (FocusMemory.keepNavFocus) FocusMemory.keepNavFocus = false
        else if (!restoring) playFr.requestFocusWhenReady()
    }
    DisposableEffect(spot) {
        focus.covered = true
        focus.backStep = {
            if (!spot.inRows) false
            else { scope.launch { list.scrollToItem(0) }; runCatching { playFr.requestFocus() }; true }
        }
        onDispose { focus.covered = false; focus.backStep = null }
    }

    /** Posters of the row below are decoded before anyone gets there. */
    fun prefetch(row: Int) {
        val next = shelves.getOrNull(row + 1) ?: return
        next.items.take(7).forEach { m -> m.posterUrl?.let { SingletonImageLoader.get(ctx).enqueue(density.cardRequest(ctx, it, ui.card, ui.card * 1.5f)) } }
    }

    Box(Modifier.fillMaxSize()) {
        SpotBackdrop(spot)
        SpotInfo(core, spot, state)
        Box(
            Modifier.fillMaxWidth().padding(start = ui.side, end = ui.side, top = ui.top + 146.dp)
                .graphicsLayer { alpha = 1f - collapse.value; translationY = -collapse.value * 12.dp.toPx(); compositingStrategy = CompositingStrategy.ModulateAlpha }
                .onFocusChanged { if (it.hasFocus) { spot.inRows = false; scope.launch { collapse.animateTo(0f, Collapse) } } }
        ) {
            SpotButtons(core, spot, nav, playFr)
            Box(Modifier.align(Alignment.CenterEnd)) { SpotDots(spot) }
        }
        CompositionLocalProvider(LocalBringIntoViewSpec provides pivot) {
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize().padding(top = ui.top + 140.dp)
                    .graphicsLayer { translationY = (1f - collapse.value) * 58.dp.toPx() }
                    .focusProperties { onExit = { if (requestedFocusDirection == FocusDirection.Up) playFr.requestFocus() } }
                    .focusGroup()
                    .onFocusChanged { if (it.hasFocus) { spot.inRows = true; scope.launch { collapse.animateTo(1f, Collapse) } } },
                contentPadding = PaddingValues(bottom = 200.dp), verticalArrangement = Arrangement.spacedBy(Tokens.Space.s)
            ) {
                if (home) item("quick", "chips") { QuickFilterRow(active) { active = it } }
                if (home && progress.isNotEmpty()) item("continue", "wide") {
                    MediaRowView("Weiterschauen", "home|continue", progress, { it.mediaKey }) { _, p ->
                        Box(Modifier.onFocusChanged { if (it.hasFocus) spot.focus(p.toMedia(), play = true) }) {
                            ContinueCard(p, { nav.play(resumeTarget(core, p.toMedia())) }, null)
                        }
                    }
                }
                if (home && fresh.isNotEmpty()) item("fresh", "wide") { FreshRow(core, nav) { spot.focus(it) } }
                if (home) item("brands", "brands") { BrandRow(nav) }
                shelves.forEachIndexed { i, s ->
                    item("row:" + s.id, "row") { ShelfRow(id.name, s, nav) { m -> spot.focus(m); prefetch(i) } }
                    if (i == 0 && home) item("moods", "text") { MoodRow(nav) }
                    if (i == 0 && !home) item("studios", "text") { HubStudios(id, nav) }
                }
                item("end") { Spacer(Modifier.height(1.dp)) }
            }
        }
    }
}

/** Debounced spotlight, turning hero titles, and everything that is loaded on intent. Draws nothing. */
@Composable
private fun SpotlightEffects(core: CineCore, spot: Spotlight) {
    val ctx = LocalContext.current
    val rotate = LocalQuality.current.rotate
    val window = LocalWindowInfo.current
    LaunchedEffect(spot) {
        var ready = false
        snapshotFlow { Triple(spot.focused, spot.inRows, spot.playable) }.collectLatest { (m, rows, play) ->
            if (m != spot.shown) { delay(Tokens.Motion.SETTLE_MS); spot.shown = m }
            if (rows && !play) return@collectLatest
            delay(INTENT_MS)
            // The picture on screen had the line to itself until now; the one after it is next.
            if (!rows) spot.hero[(spot.slide + 1) % spot.hero.size].backdropHiUrl?.let { SingletonImageLoader.get(ctx).enqueue(backdropRequest(ctx, it, BACKDROP_W, BACKDROP_H, full = true)) }
            if (rows || !ready) { ready = true; core.router.warm(resumeTarget(core, m)) }
        }
    }
    // Nobody is browsing: let the hero titles take turns. Any key, a dialog or the player starts the wait anew.
    if (rotate) LaunchedEffect(spot) {
        snapshotFlow { listOf(spot.inRows, spot.shown, spot.keys, window.isWindowFocused) }.collectLatest {
            if (spot.inRows || !window.isWindowFocused) return@collectLatest
            delay(Tokens.Motion.HERO_MS)
            spot.turn(1)
        }
    }
}

@Composable
private fun SpotBackdrop(spot: Spotlight) = Backdrop(spot.shown.backdropHiUrl, Modifier.fillMaxSize(), BACKDROP_W, BACKDROP_H, full = true)

@Composable
private fun SpotDots(spot: Spotlight) = SlideDots(spot.hero.size, spot.slide)

@Composable
private fun SpotButtons(core: CineCore, spot: Spotlight, nav: Navigator, playFr: FocusRequester) {
    val progress by core.library.progress.collectAsState(core.library.progressNow())
    val watchlist by core.library.watchlist.collectAsState(core.library.watchlistNow())
    val m = spot.shown
    // Beyond the first and the last button lies the slide before and the one after.
    Row(Modifier.focusGroup().onPreviewKeyEvent { spot.keys++; false }, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Pill(
            playLabel(m, progress.any { it.mediaKey == m.key }), { nav.play(resumeTarget(core, m)) }, Icons.Filled.PlayArrow, PillKind.PRIMARY,
            Modifier.focusRequester(playFr).onKey(Key.DirectionLeft) { spot.turn(-1) }
        )
        Pill("Meine Liste", { core.library.toggleWatchlist(m) }, if (watchlist.any { it.key == m.key }) Icons.Filled.Check else Icons.Filled.Add)
        Pill("Details", { nav.push(Screen.Detail(m)) }, Icons.Filled.Info, modifier = Modifier.onKey(Key.DirectionRight) { spot.turn(1) })
    }
}

@Composable
private fun SpotInfo(core: CineCore, spot: Spotlight, state: HubState) {
    val ui = LocalUi.current
    val m = spot.shown
    val progress by core.library.progress.collectAsState(core.library.progressNow())
    // Only hero titles have their logo at hand; the name of a card has to be there at once.
    val known = remember(m.key) { state.info[m.key] }
    val info = rememberInfo(core, m, state.info[m.key])
    val fade = remember { Animatable(1f) }
    LaunchedEffect(m.key) { fade.snapTo(0f); fade.animateTo(1f, Tokens.Motion.fade) }
    Column(
        Modifier.padding(start = ui.side, top = ui.top - 8.dp).width(520.dp).height(140.dp)
            .graphicsLayer { alpha = fade.value; compositingStrategy = CompositingStrategy.ModulateAlpha },
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom)
    ) {
        if (known != null) TitleArt(m.title, known) else Text(m.title, style = Txt.hero(m.title, false), maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (m.overview.isNotBlank()) Text(m.overview, style = Txt.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
        InfoLine(m, info, progress.firstOrNull { it.mediaKey == m.key }?.let { p -> listOfNotNull(p.label().takeIf { p.type == "tv" }, p.minutesLeft()?.let { "noch $it Min." }).joinToString(", ") })
    }
}
