package de.cinelite.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.cinelite.core.CineCore
import de.cinelite.core.Media
import de.cinelite.core.ratingText
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(core: CineCore, model: HomeModel, nav: Navigator, compact: Boolean, onPlay: (Media) -> Unit) {
    LaunchedEffect(Unit) { model.load() }
    val progress by core.library.progress.collectAsState(emptyList())
    val watchlist by core.library.watchlist.collectAsState(emptyList())
    val side = if (compact) 16.dp else 48.dp
    val pad = PaddingValues(horizontal = side)
    val cardW = if (compact) 116.dp else 140.dp

    if (model.error != null && model.rows.isEmpty() && !model.loading) {
        CenterMessage(model.error!!, "Erneut versuchen") { model.load(force = true) }
        return
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item(key = "hero", contentType = "hero") {
            if (model.hero.isNotEmpty()) Hero(core, model.hero, compact, nav, onPlay)
            else Box(Modifier.fillMaxWidth().height(if (compact) 280.dp else 440.dp))
        }
        if (progress.isNotEmpty()) item(key = "continue", contentType = "row") {
            MediaRowView("Weiterschauen", progress, key = { it.mediaKey }, contentPadding = pad) { p ->
                ContinueCard(p, onClick = { onPlay(Media(p.tmdbId, p.type, p.title, p.posterPath, p.backdropPath)) },
                    onRemove = { core.library.deleteProgress(p.mediaKey) }, width = if (compact) 220.dp else 260.dp)
            }
            Spacer(Modifier.height(24.dp))
        }
        if (watchlist.isNotEmpty()) item(key = "watchlist", contentType = "row") {
            MediaRowView("Meine Merkliste", watchlist, key = { it.key }, contentPadding = pad) { m ->
                PosterCard(m, onClick = { nav.push(Screen.Detail(m)) }, width = cardW)
            }
            Spacer(Modifier.height(24.dp))
        }
        if (model.rows.isEmpty() && model.loading) {
            items(3, key = { "sk$it" }, contentType = { "skeleton" }) {
                SkeletonRow(pad, cardW)
                Spacer(Modifier.height(24.dp))
            }
        }
        items(model.rows, key = { "row:" + it.title }, contentType = { "row" }) { row ->
            MediaRowView(row.title, row.items, key = { it.key }, contentPadding = pad) { m ->
                PosterCard(m, onClick = { nav.push(Screen.Detail(m)) }, width = cardW)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Hero(core: CineCore, items: List<Media>, compact: Boolean, nav: Navigator, onPlay: (Media) -> Unit) {
    var index by remember { mutableIntStateOf(0) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    LaunchedEffect(items, hovered) {
        if (hovered || items.size < 2) return@LaunchedEffect
        while (true) {
            delay(8_000)
            index = (index + 1) % items.size
        }
    }
    val m = items[index.coerceIn(0, items.lastIndex)]
    val inList by core.library.inWatchlist(m.key).collectAsState(false)
    BoxWithConstraints(Modifier.fillMaxWidth().hoverable(interaction)) {
        val h = if (compact) (maxWidth * 1.15f).coerceAtMost(520.dp) else (maxWidth * 0.42f).coerceIn(420.dp, 640.dp)
        val density = LocalDensity.current
        val wPx = with(density) { maxWidth.roundToPx() }.coerceAtMost(1280)
        Box(Modifier.fillMaxWidth().height(h)) {
            Crossfade(m, animationSpec = tween(400), label = "hero") { cur ->
                Img(cur.backdropHiUrl, Modifier.fillMaxSize().backdropScrims(), wPx, wPx * 9 / 16, crossfade = 0)
            }
            Column(
                Modifier.align(Alignment.BottomStart)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(start = if (compact) 16.dp else 48.dp, end = 16.dp, bottom = if (compact) 20.dp else 40.dp)
                    .widthIn(max = 620.dp)
            ) {
                Text(m.title, style = if (compact) Txt.HeroCompact else Txt.Hero, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (m.year.isNotEmpty()) Badge(m.year)
                    if (m.rating > 0) Badge("★ " + ratingText(m.rating))
                    Badge(if (m.type == "tv") "Serie" else "Film")
                }
                if (m.overview.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(m.overview, style = Txt.Body, maxLines = if (compact) 2 else 3, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Pill("Abspielen", { onPlay(m) }, Icons.Filled.PlayArrow, PillKind.PRIMARY)
                    Pill(if (compact) null else "Details", { nav.push(Screen.Detail(m)) }, Icons.Filled.Info)
                    Pill(null, { core.library.toggleWatchlist(m) }, if (inList) Icons.Filled.Check else Icons.Filled.Add)
                }
                if (items.size > 1) {
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items.indices.forEach { i ->
                            Box(
                                Modifier.size(if (i == index) 18.dp else 6.dp, 6.dp).clip(CircleShape)
                                    .then(Modifier.glass(CircleShape, if (i == index) LocalAccent.current else Color.White.copy(alpha = 0.3f)))
                            )
                        }
                    }
                }
            }
        }
    }
}
