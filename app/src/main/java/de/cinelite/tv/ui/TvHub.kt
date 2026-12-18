@file:OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)

package de.cinelite.tv.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import de.cinelite.core.CineCore
import de.cinelite.core.HubId
import de.cinelite.core.HubState
import de.cinelite.core.Media
import de.cinelite.core.QuickFilter
import de.cinelite.core.Shelf
import de.cinelite.core.ShelfStyle
import de.cinelite.core.WatchProgress
import de.cinelite.core.label
import de.cinelite.core.remainingText
import de.cinelite.core.toMedia
import de.cinelite.ui.CenterMessage
import de.cinelite.ui.ContinueCard
import de.cinelite.ui.FocusMemory
import de.cinelite.ui.FreshRow
import de.cinelite.ui.HubStudios
import de.cinelite.ui.Img
import de.cinelite.ui.LocalUi
import de.cinelite.ui.MediaRowView
import de.cinelite.ui.MetaLine
import de.cinelite.ui.MoodRow
import de.cinelite.ui.Navigator
import de.cinelite.ui.Pill
import de.cinelite.ui.PillKind
import de.cinelite.ui.PivotSpec
import de.cinelite.ui.PosterCard
import de.cinelite.ui.QuickFilterRow
import de.cinelite.ui.Screen
import de.cinelite.ui.SkeletonRow
import de.cinelite.ui.Tokens
import de.cinelite.ui.Txt
import de.cinelite.ui.backdropScrims
import de.cinelite.ui.rememberFacts
import de.cinelite.ui.rememberShelves
import de.cinelite.ui.requestFocusWhenReady
import de.cinelite.ui.resumeTarget
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val Collapse = spring<Float>(dampingRatio = 1f, stiffness = 380f)

/** The title in the spotlight follows the focus, but only once it rests for a moment. */
@Stable
private class Spotlight(first: Media?) {
    var focused by mutableStateOf(first)
    var shown by mutableStateOf(first)
}

/** Immersive hub page: the focused title fills the screen, the rows slide up over it. */
@Composable
fun TvHub(core: CineCore, id: HubId, nav: Navigator, focus: TvFocus) {
    val store = remember(id) { core.hub(id) }
    val state by store.state.collectAsState()
    LaunchedEffect(store) { store.refresh() }
    when {
        state.hero.isNotEmpty() -> HubContent(core, id, state, nav, focus)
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
    val watchlist by core.library.watchlist.collectAsState(core.library.watchlistNow())
    val fresh by core.episodes.fresh.collectAsState()
    var active by remember { mutableStateOf(emptySet<QuickFilter>()) }
    val shelves = rememberShelves(core, state, active)
    val hero = state.hero.first()
    val spot = remember { Spotlight(hero) }
    val playFr = remember { FocusRequester() }
    val restoring = remember { FocusMemory.tag != null }
    // 0: hero buttons visible, 1: rows slid up. Read while drawing only.
    val collapse = remember { Animatable(if (restoring) 1f else 0f) }
    val list = rememberLazyListState()
    var inRows by remember { mutableStateOf(restoring) }
    val density = LocalDensity.current
    val pivot = remember(density) { PivotSpec(0f, 0f, with(density) { 42.dp.toPx() }) }

    LaunchedEffect(spot.focused) {
        if (spot.focused != spot.shown) { delay(Tokens.Motion.SETTLE_MS); spot.shown = spot.focused }
    }
    // Nobody is browsing: let the hero titles take turns.
    LaunchedEffect(inRows, spot.shown) {
        if (inRows) return@LaunchedEffect
        delay(Tokens.Motion.HERO_MS)
        val i = state.hero.indexOfFirst { it.key == spot.shown?.key }
        spot.focused = state.hero[(i + 1).mod(state.hero.size)]
    }
    LaunchedEffect(Unit) {
        if (FocusMemory.keepNavFocus) FocusMemory.keepNavFocus = false
        else if (!restoring) playFr.requestFocusWhenReady()
    }
    DisposableEffect(Unit) {
        focus.backStep = {
            if (!inRows) false
            else { scope.launch { list.scrollToItem(0) }; runCatching { playFr.requestFocus() }; true }
        }
        onDispose { focus.backStep = null }
    }

    /** Posters of the row below are decoded before anyone gets there. */
    fun prefetch(row: Int) {
        val next = shelves.getOrNull(row + 1) ?: return
        val w = with(density) { ui.card.roundToPx() }
        next.items.take(7).forEach { m -> m.posterUrl?.let { SingletonImageLoader.get(ctx).enqueue(ImageRequest.Builder(ctx).data(it).size(w, w * 3 / 2).build()) } }
    }

    Box(Modifier.fillMaxSize()) {
        Crossfade(spot.shown?.backdropHiUrl, animationSpec = Tokens.Motion.fade, label = "backdrop") { url ->
            Img(url, Modifier.fillMaxSize().backdropScrims(false), 1280, 720, crossfade = 0)
        }
        Box(Modifier.padding(start = ui.side, top = ui.top - 10.dp).width(560.dp).height(178.dp), contentAlignment = Alignment.BottomStart) {
            spot.shown?.let { m -> SpotInfo(core, m, progress.firstOrNull { it.mediaKey == m.key }) }
        }
        Row(
            Modifier.padding(start = ui.side, top = ui.top + 190.dp)
                .graphicsLayer { alpha = 1f - collapse.value; translationY = -collapse.value * 12.dp.toPx() }
                .onFocusChanged { if (it.hasFocus) { inRows = false; scope.launch { collapse.animateTo(0f, Collapse) } } }
                .focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            val m = spot.shown ?: hero
            val started = progress.any { it.mediaKey == m.key }
            val saved = watchlist.any { it.key == m.key }
            Pill(if (started) "Fortsetzen" else "Abspielen", { nav.play(resumeTarget(core, m)) }, Icons.Filled.PlayArrow, PillKind.PRIMARY, Modifier.focusRequester(playFr))
            Pill("Watchlist", { core.library.toggleWatchlist(m) }, if (saved) Icons.Filled.Check else Icons.Filled.Add)
            Pill("Details", { nav.push(Screen.Detail(m)) }, Icons.Filled.Info)
        }
        CompositionLocalProvider(LocalBringIntoViewSpec provides pivot) {
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxSize().padding(top = ui.top + 192.dp)
                    .graphicsLayer { translationY = (1f - collapse.value) * 70.dp.toPx() }
                    .focusProperties { exit = { dir -> if (dir == FocusDirection.Up) playFr else FocusRequester.Default } }
                    .onFocusChanged { if (it.hasFocus) { inRows = true; scope.launch { collapse.animateTo(1f, Collapse) } } },
                contentPadding = PaddingValues(bottom = 160.dp), verticalArrangement = Arrangement.spacedBy(Tokens.Space.m)
            ) {
                if (home && progress.isNotEmpty()) item("continue", "wide") {
                    MediaRowView("Weiterschauen", "home|continue", progress, { it.mediaKey }) { _, p ->
                        Box(Modifier.onFocusChanged { if (it.hasFocus) spot.focused = p.toMedia() }) {
                            ContinueCard(p, { nav.play(resumeTarget(core, p.toMedia())) }, null)
                        }
                    }
                }
                if (home && fresh.isNotEmpty()) item("fresh", "wide") { FreshRow(core, nav) }
                shelves.forEachIndexed { i, s ->
                    item("row:" + s.id, "row") { HubRow(id, s, nav) { m -> spot.focused = m; prefetch(i) } }
                    if (i == 0 && home) { item("quick", "chips") { QuickFilterRow(active) { active = it } }; item("moods", "text") { MoodRow(nav) } }
                    if (i == 0 && !home) item("studios", "text") { HubStudios(id, nav) }
                }
                if (shelves.isEmpty() && home) item("quick", "chips") { QuickFilterRow(active) { active = it } }
                item("end") { Spacer(Modifier.height(1.dp)) }
            }
        }
    }
}

@Composable
private fun HubRow(id: HubId, shelf: Shelf, nav: Navigator, onFocused: (Media) -> Unit) =
    MediaRowView(shelf.title, "${id.name}|${shelf.id}", shelf.items, { it.key }) { i, m ->
        PosterCard(
            m, { nav.push(Screen.Detail(m)) }, Modifier.onFocusChanged { if (it.hasFocus) onFocused(m) },
            rank = if (shelf.style == ShelfStyle.RANKED) i + 1 else null
        )
    }

@Composable
private fun SpotInfo(core: CineCore, m: Media, progress: WatchProgress?) {
    Crossfade(m, animationSpec = tween(200), label = "spot") { cur ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) {
            Column(verticalArrangement = Arrangement.spacedBy(Tokens.Space.s)) {
                Text(cur.title, style = Txt.Hero, maxLines = 2, overflow = TextOverflow.Ellipsis)
                MetaLine(rememberFacts(core, cur) + listOfNotNull(progress?.let { (if (it.type == "tv") it.label() + ", " else "") + it.remainingText() }))
                if (cur.overview.isNotBlank()) Text(cur.overview, style = Txt.Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
