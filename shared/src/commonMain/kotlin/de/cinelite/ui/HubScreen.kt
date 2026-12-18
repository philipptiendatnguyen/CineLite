package de.cinelite.ui

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import de.cinelite.core.BrowseFilter
import de.cinelite.core.CineCore
import de.cinelite.core.HubId
import de.cinelite.core.HubState
import de.cinelite.core.Media
import de.cinelite.core.Mood
import de.cinelite.core.PlayTarget
import de.cinelite.core.QuickFilter
import de.cinelite.core.Shelf
import de.cinelite.core.ShelfStyle
import de.cinelite.core.Studio
import de.cinelite.core.Studios
import de.cinelite.core.applyQuickFilters
import de.cinelite.core.ratingText
import de.cinelite.core.runtimeText
import de.cinelite.core.toMedia
import kotlinx.coroutines.delay

/** Year, length and rating of a title; the length arrives once the title has been in focus for a moment. */
@Composable
fun rememberFacts(core: CineCore, m: Media): List<String> {
    val length by produceState<String?>(if (m.runtime > 0) runtimeText(m.runtime) else null, m.key) {
        if (value != null) return@produceState
        delay(Tokens.Motion.SETTLE_MS)
        value = if (m.type == "movie") core.repo.movie(m.id).getOrNull()?.runtime?.takeIf { it > 0 }?.let(::runtimeText)
        else core.repo.tv(m.id).getOrNull()?.numberOfSeasons?.takeIf { it > 0 }?.let { if (it == 1) "1 Staffel" else "$it Staffeln" }
    }
    return listOfNotNull(m.year.ifEmpty { null }, length, if (m.rating > 0) ratingText(m.rating) else null)
}

/** Rows after the quick filters; "Unter 95 Min." also adds its own row, because lists carry no running time. */
@Composable
fun rememberShelves(core: CineCore, state: HubState, active: Set<QuickFilter>): List<Shelf> {
    val seen by core.library.seen.collectAsState(emptySet())
    val short by produceState(emptyList<Media>(), QuickFilter.SHORT in active) {
        if (QuickFilter.SHORT in active && value.isEmpty())
            value = (1..3).flatMap { core.repo.browse(BrowseFilter(maxRuntime = 95, minRating = 6.0), it).getOrNull()?.first.orEmpty() }.distinctBy { it.key }
    }
    return remember(state.shelves, active, seen, short) {
        val extra = if (QuickFilter.SHORT in active && short.isNotEmpty()) listOf(Shelf("short", "Unter 95 Minuten", short)) else emptyList()
        (extra + state.shelves).applyQuickFilters(active, seen, short.mapTo(HashSet()) { it.key })
    }
}

@Composable
fun QuickFilterRow(active: Set<QuickFilter>, onChange: (Set<QuickFilter>) -> Unit) =
    MediaRowView(if (LocalUi.current.tv) "Auswahl eingrenzen" else null, "quick", QuickFilter.entries, { it.name }, spacing = 10.dp) { _, f ->
        Choice(f.label, f in active) { onChange(if (f in active) active - f else active + f) }
    }

/** "Heute Abend": moods as plain type on the canvas, no icons. */
@Composable
fun MoodRow(nav: Navigator) = MediaRowView("Heute Abend", "moods", Mood.entries, { it.name }) { _, m ->
    TextTile(m.label, m.hint) { nav.push(Screen.Browse(m.label, m.filter)) }
}

@Composable
fun StudioRow(title: String, list: List<Studio>, type: String, nav: Navigator) = MediaRowView(title, "studios-$type", list, { it.id }) { _, s ->
    TextTile(s.name, null) { nav.push(Screen.Browse(s.name, s.filter(type))) }
}

@Composable
private fun TextTile(title: String, hint: String?, onClick: () -> Unit) {
    val compact = LocalUi.current.compact
    Tile(onClick, Modifier.width(if (compact) 168.dp else 208.dp).height(if (compact) 84.dp else 96.dp)) {
        Column(Modifier.align(Alignment.BottomStart).padding(14.dp)) {
            Text(title, style = Txt.Section, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (hint != null) Text(hint, style = Txt.Meta, color = Obsidian.Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun ShelfRow(page: String, shelf: Shelf, nav: Navigator, onFocused: ((Media) -> Unit)? = null) =
    MediaRowView(shelf.title, "$page|${shelf.id}", shelf.items, { it.key }) { i, m ->
        PosterCard(m, { nav.push(Screen.Detail(m)) }, rank = if (shelf.style == ShelfStyle.RANKED) i + 1 else null)
    }

/** Startseite, Filme, Serien and Anime on touch and desktop. */
@Composable
fun HubScreen(core: CineCore, id: HubId, nav: Navigator) {
    val ui = LocalUi.current
    val store = remember(id) { core.hub(id) }
    val state by store.state.collectAsState()
    LaunchedEffect(store) { store.refresh() }
    var active by remember { mutableStateOf(emptySet<QuickFilter>()) }
    val shelves = rememberShelves(core, state, active)
    val progress by core.library.progress.collectAsState(emptyList())
    val fresh by core.episodes.fresh.collectAsState()
    val wash = rememberWash(state.hero.firstOrNull()?.posterPath)

    if (state.shelves.isEmpty() && state.error != null) {
        CenterMessage(state.error.orEmpty(), "Erneut versuchen") { store.refresh(force = true) }
        return
    }
    LazyColumn(
        Modifier.fillMaxSize().ambient(wash), contentPadding = PaddingValues(bottom = ui.bottom),
        verticalArrangement = Arrangement.spacedBy(Tokens.Space.shelf)
    ) {
        item("hero", "hero") {
            if (state.hero.isNotEmpty()) Hero(core, state.hero, nav)
            else Spacer(Modifier.height(ui.top + if (ui.compact) 220.dp else 360.dp))
        }
        if (id == HubId.HOME) {
            item("quick", "chips") { QuickFilterRow(active) { active = it } }
            if (progress.isNotEmpty()) item("continue", "wide") {
                MediaRowView("Weiterschauen", "home|continue", progress, { it.mediaKey }) { _, p ->
                    ContinueCard(p, { nav.play(resumeTarget(core, p.toMedia())) }, { core.library.deleteProgress(p.mediaKey) })
                }
            }
            if (fresh.isNotEmpty()) item("fresh", "wide") { FreshRow(core, nav) }
        }
        if (state.shelves.isEmpty()) items(3, { "sk$it" }, { "skeleton" }) { SkeletonRow() }
        shelves.forEachIndexed { i, s ->
            item("row:" + s.id, "row") { ShelfRow(id.name, s, nav) }
            if (i == 0 && id == HubId.HOME) item("moods", "text") { MoodRow(nav) }
            if (i == 0 && id != HubId.HOME) item("studios", "text") { HubStudios(id, nav) }
        }
        if (shelves.isEmpty() && state.shelves.isNotEmpty()) item("none") {
            Text("Mit diesen Filtern bleibt nichts übrig.", style = Txt.Body, modifier = Modifier.padding(horizontal = ui.side))
        }
    }
}

@Composable
fun HubStudios(id: HubId, nav: Navigator) =
    if (id == HubId.ANIME) StudioRow("Studios", Studios.anime, "tv", nav)
    else StudioRow("Anbieter", Studios.streaming, if (id == HubId.SERIES) "tv" else "movie", nav)

@Composable
fun FreshRow(core: CineCore, nav: Navigator) {
    val fresh by core.episodes.fresh.collectAsState()
    MediaRowView("Neue Folgen", "home|fresh", fresh.values.toList(), { it.media.key }) { _, e ->
        WideCard(
            e.media.title, "S${e.season} E${e.episode}" + if (e.name.isNotBlank()) "  ·  ${e.name}" else "", e.media.backdropUrl, null,
            { nav.play(PlayTarget(e.media, e.season, e.episode)) }
        )
    }
}

@Composable
private fun Hero(core: CineCore, items: List<Media>, nav: Navigator) {
    val ui = LocalUi.current
    val pager = rememberPagerState { items.size }
    var index by remember(items) { mutableIntStateOf(0) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    LaunchedEffect(pager.currentPage) { if (ui.compact) index = pager.currentPage }
    LaunchedEffect(items, hovered, index) {
        if (hovered || items.size < 2) return@LaunchedEffect
        delay(Tokens.Motion.HERO_MS)
        val next = (index + 1) % items.size
        if (ui.compact) pager.animateScrollToPage(next) else index = next
    }
    BoxWithConstraints(Modifier.fillMaxWidth().hoverable(interaction)) {
        val h = if (ui.compact) (maxWidth * 1.2f).coerceAtMost(560.dp) else (maxWidth * 0.5f).coerceIn(440.dp, 720.dp)
        val px = with(LocalDensity.current) { maxWidth.roundToPx() }.coerceAtMost(1280)
        // The picture after this one is decoded ahead of time, so the crossfade never shows a gap.
        val ctx = LocalPlatformContext.current
        LaunchedEffect(index, px) {
            items.getOrNull((index + 1) % items.size)?.backdropHiUrl?.let { SingletonImageLoader.get(ctx).enqueue(ImageRequest.Builder(ctx).data(it).size(px, px * 9 / 16).build()) }
        }
        Box(Modifier.fillMaxWidth().height(h)) {
            if (ui.compact) HorizontalPager(pager, Modifier.fillMaxSize()) { p ->
                Img(items[p].backdropHiUrl, Modifier.fillMaxSize().backdropScrims(true), px, px * 9 / 16)
            } else Crossfade(items[index.coerceIn(items.indices)], animationSpec = Tokens.Motion.fade, label = "hero") { cur ->
                Img(cur.backdropHiUrl, Modifier.fillMaxSize().backdropScrims(false), px, px * 9 / 16, crossfade = 0)
            }
            val m = items[index.coerceIn(items.indices)]
            val inList by core.library.inWatchlist(m.key).collectAsState(false)
            Column(
                Modifier.align(Alignment.BottomStart).padding(start = ui.side, end = ui.side, bottom = 8.dp).widthIn(max = 600.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(m.title, style = if (ui.compact) Txt.HeroCompact else Txt.Hero, maxLines = 2, overflow = TextOverflow.Ellipsis)
                MetaLine(rememberFacts(core, m))
                if (!ui.compact && m.overview.isNotBlank()) Text(m.overview, style = Txt.Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Pill("Abspielen", { nav.play(resumeTarget(core, m)) }, Icons.Filled.PlayArrow, PillKind.PRIMARY)
                    Pill(if (ui.compact) null else "Watchlist", { core.library.toggleWatchlist(m) }, if (inList) Icons.Filled.Check else Icons.Filled.Add, label = "Watchlist")
                    Pill(if (ui.compact) null else "Details", { nav.push(Screen.Detail(m)) }, Icons.Filled.Info, label = "Details")
                }
            }
            if (items.size > 1 && !ui.compact) Row(Modifier.align(Alignment.BottomEnd).padding(end = ui.side, bottom = 20.dp)) {
                items.indices.forEach { i ->
                    Box(Modifier.size(26.dp, 24.dp).clickable { index = i }.drawBehind {
                        val line = 2.dp.toPx()
                        drawRect(if (i == index) Obsidian.Text else Obsidian.Border, androidx.compose.ui.geometry.Offset(3.dp.toPx(), (size.height - line) / 2), androidx.compose.ui.geometry.Size(size.width - 6.dp.toPx(), line))
                    })
                }
            }
        }
    }
}
