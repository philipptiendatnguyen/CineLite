@file:OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)

package de.cinelite.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.cinelite.core.BrowseFilter
import de.cinelite.core.CineCore
import de.cinelite.core.Genres
import de.cinelite.core.HistoryEntry
import de.cinelite.core.Match
import de.cinelite.core.Media
import de.cinelite.core.SortBy
import de.cinelite.core.Studios
import de.cinelite.core.chronological
import de.cinelite.core.filmography
import de.cinelite.core.nowMillis
import de.cinelite.core.toMedia
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Poster wall shared by every list page; restores the opened poster on TV. */
@Composable
fun PosterGrid(tag: String, modifier: Modifier = Modifier, top: Dp = LocalUi.current.top, onNearEnd: (() -> Unit)? = null, content: LazyGridScope.() -> Unit) {
    val ui = LocalUi.current
    val state = rememberLazyGridState()
    val group = remember(tag) { FocusGroup(tag) }
    if (ui.tv) RestoreFocus(tag, group.requester)
    if (onNearEnd != null) {
        val near by rememberUpdatedState(onNearEnd)
        LaunchedEffect(state) {
            snapshotFlow {
                val i = state.layoutInfo
                i.totalItemsCount > 0 && (i.visibleItemsInfo.lastOrNull()?.index ?: 0) >= i.totalItemsCount - 14
            }.distinctUntilChanged().collect { if (it) near() }
        }
    }
    CompositionLocalProvider(LocalFocusGroup provides group, LocalBringIntoViewSpec provides if (ui.tv) CenterPivot else LocalBringIntoViewSpec.current) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(if (ui.compact) 104.dp else if (ui.tv) 118.dp else 150.dp), state = state,
            modifier = modifier.fillMaxSize().then(if (ui.tv) Modifier.focusRequester(group.requester).focusRestorer() else Modifier),
            contentPadding = PaddingValues(start = ui.side, end = ui.side, top = top, bottom = ui.bottom),
            horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp), content = content
        )
    }
}

private fun LazyGridScope.wide(key: String, content: @Composable () -> Unit) = item(key, { GridItemSpan(maxLineSpan) }, key) { content() }

private fun LazyGridScope.posters(list: List<Media>, nav: Navigator, prefix: String = "", note: (Media) -> String? = { null }) =
    items(list, { prefix + it.key }, contentType = { "poster" }) { m -> PosterCard(m, { nav.push(Screen.Detail(m)) }, width = null, note = note(m)) }

/** [editable]: the Kategorien tab with all filters; otherwise one fixed selection (studio, mood). */
@Composable
fun BrowseScreen(core: CineCore, screen: Screen, title: String, start: BrowseFilter, editable: Boolean, nav: Navigator) {
    val model = nav.model(screen) { BrowseModel(core, core.uiScope, start) }
    PosterGrid("grid|" + screen.id, onNearEnd = model::loadMore) {
        wide("title") { Text(title, style = Txt.Title) }
        wide("filters") { if (editable) FilterBar(model) else TypeAndSort(model) }
        posters(model.items, nav)
        when {
            model.loading -> wide("loading") { Loading() }
            model.error != null -> wide("error") { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { Text(model.error.orEmpty(), style = Txt.Body); Pill("Erneut versuchen", model::loadMore) } }
            model.items.isEmpty() -> wide("none") { Text("Dazu gibt es nichts. Nimm einen Filter weg.", style = Txt.Body) }
        }
    }
}

@Composable
private fun TypeAndSort(model: BrowseModel) {
    val f = model.filter
    ChipRow {
        // Networks exist for series only, so a studio page swaps to the matching film provider.
        val studio = (Studios.streaming + Studios.anime).firstOrNull { s -> (f.provider != null && s.provider == f.provider) || (f.network != null && s.network == f.network) || (f.company != null && s.company == f.company) }
        if (studio != null) listOf("movie" to "Filme", "tv" to "Serien").forEachIndexed { i, (t, l) ->
            Choice(l, f.type == t, if (i == 0) Modifier.firstFocus() else Modifier) { model.change(studio.filter(t).copy(sort = f.sort)) }
        }
        SortBy.entries.forEachIndexed { i, s -> Choice(s.label, f.sort == s, if (studio == null && i == 0) Modifier.firstFocus() else Modifier) { model.change(f.copy(sort = s)) } }
    }
}

@Composable
private fun FilterBar(model: BrowseModel) {
    val f = model.filter
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ChipRow {
            Choice("Filme", f.type == "movie", Modifier.firstFocus()) { model.change(BrowseFilter("movie", sort = f.sort, maxRuntime = f.maxRuntime)) }
            Choice("Serien", f.type == "tv") { model.change(BrowseFilter("tv", sort = f.sort)) }
            SortBy.entries.forEach { s -> Choice(s.label, f.sort == s) { model.change(f.copy(sort = s)) } }
        }
        ChipRow {
            Genres.of(f.type).forEach { (id, name) ->
                Choice(name, id in f.genres) { model.change(f.copy(genres = if (id in f.genres) f.genres - id else f.genres + id)) }
            }
        }
        ChipRow {
            Studios.streaming.forEach { s ->
                val want = s.filter(f.type)
                val on = if (f.type == "tv") f.network == want.network && want.network != null else f.provider == want.provider && want.provider != null
                Choice(s.name, on) { model.change(f.copy(provider = if (on) null else want.provider, network = if (on) null else want.network)) }
            }
            if (f.type == "movie") listOf(95, 120).forEach { m -> Choice("Unter $m Min.", f.maxRuntime == m) { model.change(f.copy(maxRuntime = if (f.maxRuntime == m) null else m)) } }
            Choice("Ab 7,5 Punkten", f.minRating != null) { model.change(f.copy(minRating = if (f.minRating == null) 7.5 else null)) }
        }
    }
}

@Composable
fun SearchScreen(core: CineCore, nav: Navigator, focus: FocusRequester) {
    val ui = LocalUi.current
    val model = nav.model(Screen.Search) { SearchModel(core, core.uiScope) }
    LaunchedEffect(model) { snapshotFlow { model.query }.debounce(300).distinctUntilChanged().collect { model.search(it) } }
    LaunchedEffect(Unit) { if (FocusMemory.tag != "grid|search" && !FocusMemory.keepNavFocus) focus.requestFocusWhenReady() }
    FirstControl(focus)
    val fm = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    // On TV the field is read-only until OK: a keyboard opened by focus alone catches UP and DOWN and is a trap.
    var typing by remember { mutableStateOf(!ui.tv) }
    Column(Modifier.fillMaxSize().padding(top = ui.top)) {
        OutlinedTextField(
            value = model.query, onValueChange = { model.query = it },
            placeholder = { Text("Titel suchen", style = Txt.Body, color = Obsidian.Dim) },
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = Obsidian.Sub) },
            trailingIcon = { if (model.query.isNotEmpty() && !ui.tv) Pill(null, { model.query = "" }, Icons.Filled.Close, label = "Leeren") },
            singleLine = true, readOnly = !typing, shape = PillShape, colors = fieldColors(), textStyle = Txt.Section,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); if (ui.tv) fm.moveFocus(FocusDirection.Down) else fm.clearFocus() }),
            modifier = Modifier.padding(horizontal = ui.side).fillMaxWidth().focusRequester(focus).remoteLeavesField()
                .onFocusChanged { if (ui.tv && !it.isFocused) typing = false }
                .onPreviewKeyEvent { e ->
                    val open = e.key == Key.DirectionCenter || e.key == Key.Enter && !typing
                    if (open && e.type == KeyEventType.KeyUp) { typing = true; keyboard?.show() }
                    open
                }
        )
        PosterGrid("grid|search", top = 20.dp) {
            when {
                model.loading && model.results.isEmpty() -> wide("l") { Loading() }
                model.error != null -> wide("e") { Text(model.error.orEmpty(), style = Txt.Body) }
                model.query.trim().length >= 2 && model.results.isEmpty() && !model.loading -> wide("n") { Text("Keine Treffer für „${model.query.trim()}“.", style = Txt.Body) }
            }
            posters(model.results, nav)
        }
    }
}

/** Own list, or everything that is on the lists of all chosen profiles; the history of the profile below. */
@Composable
fun WatchlistScreen(core: CineCore, nav: Navigator) {
    val list by core.library.watchlist.collectAsState(emptyList())
    val history by core.library.history.collectAsState(emptyList())
    val me by core.library.active.collectAsState()
    val doc by core.library.doc.collectAsState()
    val profiles by core.library.profiles.collectAsState(emptyList())
    var others by remember(me) { mutableStateOf(emptySet<String>()) }
    val shown = remember(list, others, doc) { if (others.isEmpty()) list else Match.overlap(listOf(list) + others.map { core.library.watchlistNow(it) }) }
    // A list behind a PIN stays out of the comparison.
    val choices = profiles.filter { it.id != me && !it.locked }
    PosterGrid("grid|watchlist") {
        wide("title") {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Watchlist", style = Txt.Title)
                ChipRow {
                    Pill("Zufallswahl", { nav.push(Screen.Roulette) }, Icons.Filled.Refresh, modifier = Modifier.firstFocus())
                    choices.forEach { p -> Choice("Auch bei ${p.name}", p.id in others) { others = if (p.id in others) others - p.id else others + p.id } }
                }
                if (others.isNotEmpty()) Text(if (others.size == 1) "Auf beiden Listen" else "Auf allen ${others.size + 1} Listen", style = Txt.Section)
            }
        }
        if (shown.isEmpty()) wide("empty") {
            Text(if (others.isEmpty()) "Noch leer. Mit „Meine Liste“ auf der Seite eines Titels landet er hier." else "Kein gemeinsamer Titel.", style = Txt.Body)
        }
        posters(shown, nav, "w:")
        if (history.isNotEmpty() && others.isEmpty()) {
            wide("hist") { SectionTitle("Zuletzt gesehen", Modifier.padding(top = 16.dp)) }
            items(history.take(60), { "h:" + it.media.key }, contentType = { "poster" }) { h -> PosterCard(h.media, { nav.push(Screen.Detail(h.media)) }, width = null, note = h.note()) }
        }
    }
}

private fun HistoryEntry.note() = (if (season != null) "S$season:E${episode ?: 1}  ·  " else "") + relativeTime(watchedAt)

fun relativeTime(at: Long): String {
    val d = (nowMillis() - at).coerceAtLeast(0) / 1000
    fun n(v: Long, one: String, many: String) = if (v == 1L) "vor 1 $one" else "vor $v $many"
    return when {
        d < 60 -> "gerade eben"
        d < 3600 -> "vor ${d / 60} Min."
        d < 86_400 -> "vor ${d / 3600} Std."
        d < 86_400 * 30 -> n(d / 86_400, "Tag", "Tagen")
        else -> n(d / (86_400 * 30), "Monat", "Monaten")
    }
}

@Composable
fun PersonScreen(core: CineCore, s: Screen.Person, nav: Navigator) {
    val model = nav.model(s) { PersonModel(core, core.uiScope, s.personId) }
    val p = model.person
    val ui = LocalUi.current
    val films = remember(p) { p?.filmography().orEmpty() }
    PosterGrid("grid|" + s.id) {
        wide("head") {
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                if (p?.photoUrl != null) Img(p.photoUrl, Modifier.width(if (ui.compact) 96.dp else 150.dp).aspectRatio(2f / 3f).clip(CardShape), 300, 450, description = p.name)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    Text(p?.name ?: s.name, style = Txt.Title)
                    val dept = when (p?.department) { "Acting" -> "Schauspiel"; "Directing" -> "Regie"; "Writing" -> "Drehbuch"; "Production" -> "Produktion"; else -> null }
                    MetaLine(listOfNotNull(dept, p?.birthday?.take(4)?.let { "geboren $it" }))
                    if (!p?.biography.isNullOrBlank()) Text(p.biography, style = Txt.Body, maxLines = if (ui.compact) 6 else 5, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 720.dp))
                }
            }
        }
        model.error?.let { e -> wide("error") { Text(e, style = Txt.Body) } }
        if (p == null && model.error == null) wide("loading") { Loading() }
        posters(films, nav)
    }
    if (ui.tv && films.isNotEmpty()) FirstGridFocus("grid|" + s.id)
}

/** A film series in release order, with what the profile has already seen. */
@Composable
fun FranchiseScreen(core: CineCore, s: Screen.Franchise, nav: Navigator) {
    val model = nav.model(s) { FranchiseModel(core, core.uiScope, s.collectionId) }
    val seen by core.library.seen.collectAsState(emptySet())
    val c = model.franchise
    val films = remember(c) { c?.chronological().orEmpty() }
    val done = films.count { it.key in seen }
    PosterGrid("grid|" + s.id) {
        wide("head") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(c?.name ?: s.name, style = Txt.Title)
                if (films.isNotEmpty()) MetaLine(listOf("${films.size} Filme", "$done gesehen"))
                if (!c?.overview.isNullOrBlank()) Text(c.overview, style = Txt.Body, modifier = Modifier.widthIn(max = 720.dp))
                films.firstOrNull { it.key !in seen && it.year.isNotEmpty() }?.let { next ->
                    Pill(if (done == 0) "Mit „${next.title}“ anfangen" else "Weiter mit „${next.title}“", { nav.play(resumeTarget(core, next)) }, Icons.Filled.PlayArrow, PillKind.PRIMARY, Modifier.firstFocus())
                }
            }
        }
        model.error?.let { e -> wide("error") { Text(e, style = Txt.Body) } }
        if (c == null && model.error == null) wide("loading") { Loading() }
        posters(films, nav) { m -> listOfNotNull(m.year.ifEmpty { "angekündigt" }, if (m.key in seen) "gesehen" else null).joinToString("  ·  ") }
    }
}

@Composable
private fun FirstGridFocus(tag: String) {
    val fm = LocalFocusManager.current
    LaunchedEffect(tag) { if (FocusMemory.tag == null) { withFrameNanos { }; fm.moveFocus(FocusDirection.Down) } }
}

/** Picks one title from one or more watchlists when nobody can decide. */
@Composable
fun RouletteScreen(core: CineCore, nav: Navigator) {
    val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    val me = core.library.activeProfileNow()
    val profiles by core.library.profiles.collectAsState(emptyList())
    var who by remember { mutableStateOf(setOf(me.id)) }
    var type by remember { mutableStateOf<String?>(null) }
    var minutes by remember { mutableStateOf<Int?>(null) }
    var genre by remember { mutableStateOf<Int?>(null) }
    val base = remember(who) { who.flatMap { core.library.watchlistNow(it) }.distinctBy { it.key } }
    // Saved entries carry no running time; it is looked up once when someone filters by it.
    val items by produceState(base, base, minutes != null) {
        value = base
        if (minutes != null) value = coroutineScope {
            base.map { m -> async { if (m.runtime > 0 || m.type != "movie") m else core.repo.movie(m.id).getOrNull()?.toMedia() ?: m } }.awaitAll()
        }
    }
    val pool = remember(items, type, minutes, genre) { Match.pool(items, type, minutes, genre) }
    val genres = remember(items) { (Genres.movie + Genres.tv).distinctBy { it.first }.filter { g -> items.any { g.first in it.genreIds } } }
    var shown by remember { mutableStateOf<Media?>(null) }
    var spinning by remember { mutableStateOf(false) }
    val scale = remember { androidx.compose.animation.core.Animatable(1f) }

    fun spin() {
        if (spinning || pool.isEmpty()) return
        spinning = true
        scope.launch {
            val result = pool.random()
            // Fast at first, then slower and slower, like a wheel running out.
            for (i in 0 until 18) { shown = pool[(i * 7 + result.id.toInt().mod(pool.size)) % pool.size]; delay(45L + i * i) }
            shown = result
            scale.snapTo(1.08f)
            spinning = false
            scale.animateTo(1f, Tokens.Motion.focus)
        }
    }

    val gap = Arrangement.spacedBy(8.dp)
    val filters: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Zufallswahl", style = Txt.Title)
            Text(if (pool.size == 1) "1 Titel im Topf" else "${pool.size} Titel im Topf", style = Txt.Body)
            FlowRow(horizontalArrangement = gap, verticalArrangement = gap) {
                profiles.filter { it.id == me.id || !it.locked }.forEach { p ->
                    Choice(p.name, p.id in who) { who = if (p.id in who) (who - p.id).ifEmpty { who } else who + p.id }
                }
            }
            FlowRow(horizontalArrangement = gap, verticalArrangement = gap) {
                listOf(null to "Alles", "movie" to "Filme", "tv" to "Serien").forEach { (t, l) -> Choice(l, type == t) { type = t } }
                listOf(95, 120, 150).forEach { m -> Choice("Unter $m Min.", minutes == m) { minutes = if (minutes == m) null else m } }
            }
            FlowRow(horizontalArrangement = gap, verticalArrangement = gap) { genres.take(10).forEach { (id, n) -> Choice(n, genre == id) { genre = if (genre == id) null else id } } }
            Pill(if (shown == null) "Ziehen" else "Nochmal ziehen", ::spin, Icons.Filled.Refresh, PillKind.PRIMARY, Modifier.firstFocus(), enabled = pool.isNotEmpty())
        }
    }
    val result: @Composable () -> Unit = {
        val m = shown
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.width(260.dp)) {
            val s = scale.value
            if (m != null) Img(m.posterUrl, Modifier.width(200.dp * s).aspectRatio(2f / 3f).clip(CardShape), 400, 600, crossfade = 0, description = m.title)
            else Text("Wähle aus, wer mitschaut, und zieh einen Titel.", style = Txt.Body, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 60.dp))
            if (m != null && !spinning) {
                Text(m.title, style = Txt.Section, textAlign = TextAlign.Center)
                Row(horizontalArrangement = gap) {
                    Pill("Abspielen", { nav.play(resumeTarget(core, m)) }, Icons.Filled.PlayArrow)
                    Pill("Details", { nav.push(Screen.Detail(m)) })
                }
            }
        }
    }
    ScrollPage { if (ui.compact) { filters(); result() } else Row(horizontalArrangement = Arrangement.spacedBy(48.dp)) { Box(Modifier.weight(1f)) { filters() }; result() } }
}
