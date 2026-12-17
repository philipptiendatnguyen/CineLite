@file:OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class, ExperimentalAnimationApi::class)

package de.cinelite.tv.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.cinelite.core.Media
import de.cinelite.core.label
import de.cinelite.core.remainingText
import de.cinelite.core.toMedia
import kotlinx.coroutines.launch

private const val HeroTag = "home|hero"
private const val ContinueTag = "home|continue"
private val CollapseSpring = spring<Float>(dampingRatio = 1f, stiffness = 380f)

/** Left + bottom cinematic scrims, drawn only over the rects where they are visible (less overdraw). */
fun Modifier.heroScrims(): Modifier = this.drawWithCache {
    val leftSize = Size(size.width * 0.72f, size.height)
    val bottomTop = size.height * 0.30f
    val bottomSize = Size(size.width, size.height - bottomTop)
    val topSize = Size(size.width, 120.dp.toPx())
    // Explicit pixel ranges: each gradient must fade out exactly at the edge of its own rect.
    val left = Brush.horizontalGradient(
        0f to Palette.Bg.copy(alpha = 0.97f), 0.5f to Palette.Bg.copy(alpha = 0.74f), 1f to Color.Transparent,
        startX = 0f, endX = leftSize.width
    )
    val bottom = Brush.verticalGradient(
        0f to Color.Transparent, 0.45f to Palette.Bg.copy(alpha = 0.82f), 1f to Palette.Bg,
        startY = bottomTop, endY = size.height
    )
    val top = Brush.verticalGradient(
        listOf(Palette.Bg.copy(alpha = 0.7f), Color.Transparent), startY = 0f, endY = topSize.height
    )
    onDrawBehind {
        drawRect(top, size = topSize)
        drawRect(left, size = leftSize)
        drawRect(bottom, topLeft = Offset(0f, bottomTop), size = bottomSize)
    }
}

@Composable
fun HomeScreen(vm: MainViewModel, onOpen: (Media) -> Unit) {
    val s by vm.home.collectAsStateWithLifecycle()
    when {
        s.loading -> HomeSkeleton()
        s.error != null -> CenterError(s.error.orEmpty(), vm::refresh)
        else -> HomeContent(vm, s, onOpen)
    }
}

@Composable
private fun HomeContent(vm: MainViewModel, s: MainViewModel.HomeState, onOpen: (Media) -> Unit) {
    val ctx = LocalContext.current
    val progress by vm.progress.collectAsStateWithLifecycle()
    val watchlist by vm.watchlist.collectAsStateWithLifecycle()
    val spot by vm.spot.collectAsStateWithLifecycle()
    val hero = s.hero
    val heroProgress = remember(hero, progress) { hero?.let { h -> progress.firstOrNull { it.mediaKey == h.key } } }
    val scope = rememberCoroutineScope()
    val restoringRow = remember { FocusMemory.tag?.let { it.startsWith("home|") && it != HeroTag } == true }
    // 0 = hero buttons visible, 1 = rows mode (buttons faded, shelves slid up). Read only in graphicsLayer.
    val collapse = remember { Animatable(if (restoringRow || hero == null) 1f else 0f) }
    val listState = rememberLazyListState()
    val playFr = remember { FocusRequester() }
    val detailsFr = remember { FocusRequester() }
    var rowsFocused by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val rowsPivot = remember(density) { PivotSpec(0f, 0f, with(density) { 38.dp.toPx() }) }

    LaunchedEffect(hero) { if (hero != null && vm.spot.value == null) vm.preview(Spot(hero, heroProgress), immediate = true) }
    LaunchedEffect(Unit) {
        val tag = FocusMemory.tag
        when {
            FocusMemory.keepNavFocus -> FocusMemory.keepNavFocus = false
            tag == HeroTag -> { FocusMemory.tag = null; detailsFr.requestFocusWhenReady() }
            restoringRow -> Unit // the row restores its exact card (RestoreFocus)
            hero != null -> playFr.requestFocusWhenReady()
        }
    }

    Box(Modifier.fillMaxSize()) {
        BackdropCrossfade(spot?.media?.backdropHiUrl, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().heroScrims())

        Box(
            Modifier.padding(start = Safe.H, top = 92.dp).width(580.dp).height(176.dp)
        ) { SpotInfo(spot) }

        if (hero != null) {
            Row(
                Modifier.padding(start = Safe.H, top = 282.dp)
                    .graphicsLayer {
                        val c = collapse.value
                        alpha = 1f - c
                        translationY = -c * 12.dp.toPx()
                    }
                    .onFocusChanged {
                        if (it.hasFocus) {
                            rowsFocused = false
                            scope.launch { collapse.animateTo(0f, CollapseSpring) }
                            vm.preview(Spot(hero, heroProgress), immediate = true)
                        }
                    }
                    .focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                TvPill(
                    if (heroProgress != null) "Fortsetzen" else "Abspielen", { vm.play(ctx, hero) },
                    Modifier.focusRequester(playFr), icon = Icons.Filled.PlayArrow, style = PillStyle.Primary
                )
                TvPill(
                    "Details", { FocusMemory.tag = HeroTag; onOpen(hero) },
                    Modifier.focusRequester(detailsFr), icon = Icons.Filled.Info
                )
                val wl = watchlist.any { it.key == hero.key }
                TvPill(
                    if (wl) "Auf Merkliste" else "Merkliste", { vm.toggleWatchlist(hero) },
                    icon = if (wl) Icons.Filled.Check else Icons.Filled.Add
                )
            }
        }

        CompositionLocalProvider(LocalBringIntoViewSpec provides rowsPivot) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(top = 268.dp)
                    .graphicsLayer { translationY = (1f - collapse.value) * 72.dp.toPx() }
                    .focusProperties {
                        // Leaving the shelves upwards always lands on the hero Play button (no dead zone).
                        exit = { dir -> if (dir == FocusDirection.Up && hero != null) playFr else FocusRequester.Default }
                    }
                    .onFocusChanged {
                        rowsFocused = it.hasFocus
                        if (it.hasFocus) {
                            scope.launch { collapse.animateTo(1f, CollapseSpring) }
                        }
                    },
                contentPadding = PaddingValues(bottom = 140.dp)
            ) {
                if (progress.isNotEmpty()) {
                    item(key = "continue", contentType = "continue") {
                        val group = remember { FocusRequester() }
                        RestoreFocus(ContinueTag, group)
                        TvRow(
                            "Weiterschauen", progress, key = { it.mediaKey }, contentType = { "continue" }, group = group,
                            modifier = Modifier.padding(bottom = 10.dp)
                        ) { p ->
                            ContinueCard(p, onClick = { vm.playProgress(ctx, p) }, onFocused = { vm.preview(Spot(p.toMedia(), p)) })
                        }
                    }
                }
                items(s.rows, key = { it.title }, contentType = { "row" }) { row ->
                    val tag = "home|row|${row.title}"
                    val group = remember { FocusRequester() }
                    RestoreFocus(tag, group)
                    TvRow(row.title, row.items, key = { it.key }, contentType = { "poster" }, group = group) { m ->
                        PosterCard(
                            m,
                            onClick = { group.rememberCard(tag); onOpen(m) },
                            onFocused = { vm.preview(Spot(m, progress.firstOrNull { it.mediaKey == m.key })) }
                        )
                    }
                }
            }
        }
    }

    // BACK inside the shelves: jump back to the top (hero Play) before the nav / exit chain.
    BackIntercept(rowsFocused && hero != null) {
        scope.launch { listState.scrollToItem(0) }
        runCatching { playFr.requestFocus() }
    }
}

/** Title, badges (Year · Rating · Runtime · Type) and overview of the spotlight, 250 ms crossfade. */
@Composable
private fun SpotInfo(spot: Spot?) {
    updateTransition(spot, label = "spot").Crossfade(
        modifier = Modifier.fillMaxSize(),
        animationSpec = tween(250),
        contentKey = { it?.media?.key }
    ) { sp ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) {
            if (sp != null) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(sp.media.title, style = Type.Hero, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (sp.media.year.isNotEmpty()) Badge(sp.media.year)
                        if (sp.media.rating > 0) RatingBadge(sp.media.rating)
                        if (!sp.runtime.isNullOrBlank()) Badge(sp.runtime)
                        Badge(if (sp.media.type == "movie") "Film" else "Serie")
                        sp.progress?.let { p ->
                            Badge(if (p.type == "tv") p.label() + " · " + p.remainingText() else p.remainingText())
                        }
                    }
                    if (sp.media.overview.isNotBlank()) {
                        Text(sp.media.overview, style = Type.Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeSkeleton() {
    val pulse = rememberPulse()
    Column(Modifier.fillMaxSize().padding(top = 150.dp)) {
        Column(Modifier.padding(start = Safe.H), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.width(380.dp).height(34.dp).skeleton(pulse))
            Box(Modifier.width(260.dp).height(22.dp).skeleton(pulse))
            Box(Modifier.width(520.dp).height(16.dp).skeleton(pulse))
            Box(Modifier.width(300.dp).height(42.dp).skeleton(pulse, PillShape))
        }
        Spacer(Modifier.height(40.dp))
        SkeletonRow()
    }
}
