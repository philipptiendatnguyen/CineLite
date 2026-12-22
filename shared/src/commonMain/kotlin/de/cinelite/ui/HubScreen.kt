package de.cinelite.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import de.cinelite.core.BrowseFilter
import de.cinelite.core.CineCore
import de.cinelite.core.HubId
import de.cinelite.core.HubState
import de.cinelite.core.HubStore
import de.cinelite.core.Media
import de.cinelite.core.Mood
import de.cinelite.core.PlayTarget
import de.cinelite.core.QuickFilter
import de.cinelite.core.Shelf
import de.cinelite.core.ShelfStyle
import de.cinelite.core.Studio
import de.cinelite.core.Studios
import de.cinelite.core.TitleInfo
import de.cinelite.core.applyQuickFilters
import de.cinelite.core.ratingText
import de.cinelite.core.toMedia
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What only the detail call knows: length, age rating, news. It comes once the title has been in focus for a moment. */
@Composable
fun rememberInfo(core: CineCore, m: Media, known: TitleInfo? = null): TitleInfo? {
    var info by remember(m.key) { mutableStateOf(known) }
    LaunchedEffect(m.key, known) {
        if (known != null) { info = known; return@LaunchedEffect }
        delay(Tokens.Motion.SETTLE_MS)
        info = core.repo.info(m).getOrNull()
    }
    return info
}

/** News, age rating, stars and "2024 • 2 h 10 min • Drama". Only what TMDB really has. */
@Composable
fun InfoLine(m: Media, info: TitleInfo?, extra: String? = null, modifier: Modifier = Modifier) =
    Row(modifier.heightIn(min = 20.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        val news = remember(info) { info?.badge() }
        if (news != null) Text(news.label, style = Txt.Meta, color = Obsidian.Bg, maxLines = 1, modifier = Modifier.background(LocalAccent.current, TagShape).padding(horizontal = 7.dp, vertical = 2.dp))
        if (!info?.cert.isNullOrEmpty()) Text(info!!.cert, style = Txt.Meta, color = Obsidian.Text, maxLines = 1, modifier = Modifier.border(1.dp, Obsidian.Dim, TagShape).padding(horizontal = 6.dp, vertical = 1.dp))
        if (m.rating > 0) Text("★ " + ratingText(m.rating), style = Txt.Meta, color = Obsidian.Text, maxLines = 1)
        Text(listOf(m.year, info?.length, info?.genre, extra).filterNot { it.isNullOrEmpty() }.joinToString("  •  "), style = Txt.Meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }

private val TagShape = RoundedCornerShape(4.dp)

/** A logo gets this long; then the name is set in type and stays. */
private const val LOGO_WAIT_MS = 500L

/** The title treatment from TMDB, or the name in the display face. [info] null: not known yet. */
@Composable
fun TitleArt(title: String, info: TitleInfo?, modifier: Modifier = Modifier) {
    val ui = LocalUi.current
    val ctx = LocalPlatformContext.current
    // What stood here first stays: words must not turn into a picture while someone reads them.
    var words by remember(title) { mutableStateOf(info != null && info.logo == null) }
    var art by remember(title) { mutableStateOf(false) }
    val painter = info?.logo?.takeIf { !words }?.let { url -> rememberAsyncImagePainter(remember(url) { logoRequest(ctx, url) }) }
    val state = painter?.state?.collectAsState()?.value
    LaunchedEffect(title, state) { if (state is AsyncImagePainter.State.Success && !words) art = true else if (state is AsyncImagePainter.State.Error) words = true }
    LaunchedEffect(title, info) {
        if (info == null || info.logo != null) delay(LOGO_WAIT_MS)
        if (!art) words = true
    }
    if (art && painter != null) Image(painter, title, modifier.height(if (ui.compact) 72.dp else if (ui.tv) 84.dp else 110.dp).widthIn(max = if (ui.compact) 260.dp else if (ui.tv) 320.dp else 420.dp), Alignment.BottomStart, ContentScale.Fit)
    else if (words) Text(title, style = Txt.hero(title, ui.compact), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = modifier)
}

@Composable
fun rememberHub(core: CineCore, id: HubId): HubStore {
    val cfg by core.settings.config.collectAsState()
    val store = remember(id, cfg.lang) { core.hub(id) }
    LaunchedEffect(store) { store.refresh() }
    return store
}

/**
 * Rows after the quick filters. On the start page the ones made for this profile come first; "Unter 95 Min." adds a
 * row of its own, because lists carry no running time.
 */
@Composable
fun rememberShelves(core: CineCore, id: HubId, state: HubState, active: Set<QuickFilter>): List<Shelf> {
    val seen by core.library.seen.collectAsState(emptySet())
    val own by if (id == HubId.HOME) core.forYou.shelves.collectAsState(core.forYou.now()) else remember { mutableStateOf(emptyList()) }
    val short by produceState(emptyList<Media>(), QuickFilter.SHORT in active) {
        if (QuickFilter.SHORT in active && value.isEmpty())
            value = (1..3).flatMap { core.repo.browse(BrowseFilter(maxRuntime = 95, minRating = 6.0), it).getOrNull()?.first.orEmpty() }.distinctBy { it.key }
    }
    if (id == HubId.HOME) LaunchedEffect(Unit) { core.forYou.refresh() }
    return remember(state.shelves, own, active, seen, short) {
        val extra = if (QuickFilter.SHORT in active && short.isNotEmpty()) listOf(Shelf("short", "Unter 95 Minuten", short)) else emptyList()
        (extra + own + state.shelves).applyQuickFilters(active, seen, short.mapTo(HashSet()) { it.key })
    }
}

@Composable
fun QuickFilterRow(active: Set<QuickFilter>, onChange: (Set<QuickFilter>) -> Unit) =
    MediaRowView(null, "quick", QuickFilter.entries, { it.name }, spacing = 8.dp) { _, f ->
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
    Tile(onClick, Modifier.width(if (LocalUi.current.compact) 168.dp else 206.dp).height(72.dp)) {
        Column(Modifier.align(Alignment.CenterStart).padding(horizontal = 14.dp)) {
            Text(title, style = Txt.CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (hint != null) Text(hint, style = Txt.Meta, color = Obsidian.Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Studios and services as tiles with a plain sign of our own (no copied logos); behind each lie its films and series. */
@Composable
fun BrandRow(nav: Navigator) = MediaRowView("Studios und Marken", "brands", Studios.brands, { it.id }) { _, s ->
    val open = { if (s.id == Studios.ANIME) nav.selectTab(Screen.Hub(HubId.ANIME)) else nav.push(Screen.Browse(s.name, s.filter("movie"))) }
    Tile(open, Modifier.size(if (LocalUi.current.compact) 132.dp else 150.dp, 84.dp)) {
        Column(Modifier.align(Alignment.Center), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
            Icon(Glyphs.brand(s.id), null, tint = LocalAccent.current, modifier = Modifier.size(26.dp))
            Text(s.name, style = Txt.CardTitle, maxLines = 1)
        }
    }
}

@Composable
fun ShelfRow(page: String, shelf: Shelf, nav: Navigator, onFocused: ((Media) -> Unit)? = null) =
    MediaRowView(shelf.title, "$page|${shelf.id}", shelf.items, { it.key }, onAll = shelf.all?.let { f -> { nav.push(Screen.Browse(shelf.title, f)) } }) { i, m ->
        PosterCard(
            m, { nav.push(Screen.Detail(m)) }, if (onFocused != null) Modifier.onFocusChanged { if (it.hasFocus) onFocused(m) } else Modifier,
            rank = if (shelf.style == ShelfStyle.RANKED) i + 1 else null
        )
    }

/** "Film abspielen" where it starts, "Fortsetzen" where it goes on. */
fun playLabel(m: Media, started: Boolean) = if (started) "Fortsetzen" else if (m.type == "movie") "Film abspielen" else "Serie abspielen"

/** Startseite, Filme, Serien, Originals and Anime on touch and desktop. */
@Composable
fun HubScreen(core: CineCore, id: HubId, nav: Navigator) {
    val ui = LocalUi.current
    val store = rememberHub(core, id)
    val state by store.state.collectAsState()
    var active by remember { mutableStateOf(emptySet<QuickFilter>()) }
    val shelves = rememberShelves(core, id, state, active)
    val progress by core.library.progress.collectAsState(core.library.progressNow())
    val fresh by core.episodes.fresh.collectAsState()

    if (state.shelves.isEmpty() && state.error != null) {
        CenterMessage(state.error.orEmpty(), "Erneut versuchen") { store.refresh(force = true) }
        return
    }
    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = ui.bottom),
        verticalArrangement = Arrangement.spacedBy(Tokens.Space.shelf)
    ) {
        item("hero", "hero") {
            if (state.hero.isNotEmpty()) Hero(core, state, nav)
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
            item("brands", "brands") { BrandRow(nav) }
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
    else StudioRow("Anbieter", Studios.streaming, if (id == HubId.MOVIES) "movie" else "tv", nav)

@Composable
fun FreshRow(core: CineCore, nav: Navigator, onFocused: (Media) -> Unit = {}) {
    val fresh by core.episodes.fresh.collectAsState()
    MediaRowView("Neue Folgen", "home|fresh", fresh.values.toList(), { it.media.key }) { _, e ->
        Box(Modifier.onFocusChanged { if (it.hasFocus) onFocused(e.media) }) {
            WideCard(e.media, e.media.title, e.name, null, { nav.play(PlayTarget(e.media, e.season, e.episode)) }, badge = "S${e.season}:E${e.episode}")
        }
    }
}

/** Half as high as the page is wide; on a phone held sideways never higher than the screen, or the buttons would lie below it. */
@Composable
internal fun pictureHeight(width: Dp, max: Dp): Dp = (width * 0.5f).coerceIn(440.dp, max).coerceAtMost(with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } - 24.dp)

/** Where the turning hero stands. Arrows and dots only tell; on touch and desktop the edges and the dots also work. */
@Composable
fun SlideDots(count: Int, index: Int, arrows: Boolean = LocalUi.current.tv, onPick: ((Int) -> Unit)? = null) {
    if (count < 2) return
    val accent = LocalAccent.current
    Row(if (onPick == null) Modifier.clearAndSetSemantics { } else Modifier, verticalAlignment = Alignment.CenterVertically) {
        if (arrows) Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null, tint = Obsidian.Sub, modifier = Modifier.size(18.dp))
        repeat(count) { i ->
            Box(
                Modifier.size(if (onPick == null) 14.dp else 24.dp).then(if (onPick == null) Modifier else Modifier.quietClick("Titel ${i + 1}") { onPick(i) })
                    .drawBehind { drawCircle(if (i == index) accent else Color(0x59FFFFFF), if (i == index) 4.dp.toPx() else 3.dp.toPx(), Offset(size.width / 2, size.height / 2)) }
            )
        }
        if (arrows) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Obsidian.Sub, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun Hero(core: CineCore, state: HubState, nav: Navigator) {
    val ui = LocalUi.current
    val items = state.hero
    val pager = rememberPagerState { items.size }
    val scope = rememberCoroutineScope()
    var index by remember(items) { mutableIntStateOf(if (ui.compact) pager.currentPage else 0) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val awake = LocalWindowInfo.current.isWindowFocused
    val rotate = LocalQuality.current.rotate
    LaunchedEffect(pager.currentPage) { if (ui.compact) index = pager.currentPage }
    // Turns by itself only while nobody touches it and the app is in front.
    LaunchedEffect(items, hovered, index, awake, rotate, pager.isScrollInProgress) {
        if (hovered || !awake || !rotate || items.size < 2 || pager.isScrollInProgress) return@LaunchedEffect
        delay(Tokens.Motion.HERO_MS)
        val next = (index + 1) % items.size
        // Not in this effect: the scroll starts it anew and would end itself.
        if (ui.compact) scope.launch { pager.animateScrollToPage(next) } else index = next
    }
    BoxWithConstraints(Modifier.fillMaxWidth().hoverable(interaction)) {
        val h = if (ui.compact) (maxWidth * 1.2f).coerceAtMost(560.dp) else pictureHeight(maxWidth, 720.dp)
        val px = with(LocalDensity.current) { maxWidth.roundToPx() }.coerceAtMost(1280)
        val py = (px * (h / maxWidth)).toInt()
        // The picture on screen comes first; the one after it is prepared once that has had its time.
        val ctx = LocalPlatformContext.current
        LaunchedEffect(index, px) {
            delay(NEXT_SLIDE_MS)
            items.getOrNull((index + 1) % items.size)?.backdropHiUrl?.let { SingletonImageLoader.get(ctx).enqueue(backdropRequest(ctx, it, px, py, ui.compact)) }
        }
        Box(Modifier.fillMaxWidth().height(h)) {
            val at = index.coerceIn(items.indices)
            val m = items[at]
            if (ui.compact) HorizontalPager(pager, Modifier.fillMaxSize()) { p -> Backdrop(items[p].backdropHiUrl, Modifier.fillMaxSize(), px, py, compact = true) }
            else Backdrop(m.backdropHiUrl, Modifier.fillMaxSize(), px, py)
            val inList by core.library.inWatchlist(m.key).collectAsState(core.library.inWatchlistNow(m.key))
            Column(
                Modifier.align(Alignment.BottomStart).padding(start = ui.side, end = ui.side, bottom = 8.dp).widthIn(max = 600.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TitleArt(m.title, state.info[m.key])
                if (!ui.compact && m.overview.isNotBlank()) Text(m.overview, style = Txt.Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                InfoLine(m, rememberInfo(core, m, state.info[m.key]))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Pill(playLabel(m, core.library.progressByKey(m.key) != null), { nav.play(resumeTarget(core, m)) }, Icons.Filled.PlayArrow, PillKind.PRIMARY)
                    Pill(if (ui.compact) null else "Meine Liste", { core.library.toggleWatchlist(m) }, if (inList) Icons.Filled.Check else Icons.Filled.Add, label = "Meine Liste")
                    Pill(if (ui.compact) null else "Details", { nav.push(Screen.Detail(m)) }, Icons.Filled.Info, label = "Details")
                }
                if (ui.compact) Box(Modifier.align(Alignment.CenterHorizontally)) { SlideDots(items.size, at) }
            }
            if (!ui.compact) Box(Modifier.align(Alignment.BottomEnd).padding(end = ui.side, bottom = 16.dp)) { SlideDots(items.size, at) { index = it } }
            if (hovered && !ui.compact && items.size > 1) {
                RowArrow(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Voriger Titel", Alignment.CenterStart) { index = (at - 1).mod(items.size) }
                RowArrow(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Nächster Titel", Alignment.CenterEnd) { index = (at + 1) % items.size }
            }
        }
    }
}

private const val NEXT_SLIDE_MS = 1_200L
