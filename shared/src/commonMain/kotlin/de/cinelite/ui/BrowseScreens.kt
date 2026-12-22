@file:OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)

package de.cinelite.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.cinelite.core.BrowseFilter
import de.cinelite.core.CineCore
import de.cinelite.core.Genres
import de.cinelite.core.HistoryEntry
import de.cinelite.core.Languages
import de.cinelite.core.ListFilter
import de.cinelite.core.ListSort
import de.cinelite.core.Match
import de.cinelite.core.Media
import de.cinelite.core.SortBy
import de.cinelite.core.Studios
import de.cinelite.core.arranged
import de.cinelite.core.chronological
import de.cinelite.core.departmentText
import de.cinelite.core.filmography
import de.cinelite.core.isoDate
import de.cinelite.core.nextUnseen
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
                // The count, so that every page that arrives asks anew: it may still not fill the screen.
                if ((i.visibleItemsInfo.lastOrNull()?.index ?: 0) >= i.totalItemsCount - 14) i.totalItemsCount else 0
            }.distinctUntilChanged().collect { if (it > 0) near() }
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

/** A full-width line. Its controls are no cards: whoever left the page from here starts at the top again. */
private fun LazyGridScope.wide(key: String, content: @Composable () -> Unit) =
    item(key, { GridItemSpan(maxLineSpan) }, key) { CompositionLocalProvider(LocalFocusGroup provides null) { content() } }

private fun LazyGridScope.posters(list: List<Media>, nav: Navigator, prefix: String = "", seen: Set<String> = emptySet(), next: String? = null, note: (Media) -> String? = { null }, onOpen: () -> Unit = {}) =
    items(list, { prefix + it.key }, contentType = { "poster" }) { m -> PosterCard(m, { onOpen(); nav.push(Screen.Detail(m)) }, width = null, note = note(m), seen = m.key in seen, next = m.key == next) }

/** [start] null: the Kategorien tab with all filters, as they were left; otherwise one fixed selection (studio, mood). */
@Composable
fun BrowseScreen(core: CineCore, screen: Screen, title: String, start: BrowseFilter?, nav: Navigator) {
    val model = nav.model(screen) {
        val c = core.settings.value
        BrowseModel(core, core.uiScope, start ?: c.filters[c.browseType] ?: BrowseFilter(c.browseType), keep = start == null)
    }
    PosterGrid("grid|" + screen.id, onNearEnd = model::loadMore) {
        wide("title") { Text(title, style = Txt.Title) }
        wide("filters") { if (start == null) FilterBar(model) else TypeAndSort(title, model) }
        posters(model.items, nav)
        when {
            model.loading -> wide("loading") { Loading() }
            model.error != null -> wide("error") { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { Text(model.error.orEmpty(), style = Txt.Body); Pill("Erneut versuchen", model::loadMore) } }
            model.items.isEmpty() -> wide("none") { Text("Dazu gibt es nichts. Nimm einen Filter weg.", style = Txt.Body) }
        }
    }
}

@Composable
private fun TypeAndSort(title: String, model: BrowseModel) {
    val f = model.filter
    ChipRow {
        // Networks exist for series only, so the page of a service swaps to the matching film provider.
        val studio = Studios.of(title, f)
        if (studio != null) listOf("movie" to "Filme", "tv" to "Serien").forEachIndexed { i, (t, l) ->
            Choice(l, f.type == t, if (i == 0) Modifier.firstFocus() else Modifier) { model.change(studio.filter(t).copy(sort = f.sort)) }
        }
        SortChips(model, if (studio == null) Modifier.firstFocus() else Modifier)
    }
}

@Composable
private fun SortChips(model: BrowseModel, first: Modifier = Modifier) {
    val f = model.filter
    SortBy.entries.filter { it != SortBy.TRENDING || f.canTrend }.forEachIndexed { i, s -> Choice(s.label, f.sort == s, if (i == 0) first else Modifier) { model.change(f.copy(sort = s)) } }
}

@Composable
private fun FilterBar(model: BrowseModel) {
    val f = model.filter
    val over = LocalOverlays.current
    val decades = remember { (isoDate(nowMillis()).take(3).toInt() downTo 195).map { it * 10 to "${it * 10}er" } }
    // One group: DOWN goes through both rows before it leaves for the posters.
    Column(Modifier.focusGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ChipRow {
            Choice("Filme", f.type == "movie", Modifier.firstFocus()) { model.open("movie") }
            Choice("Serien", f.type == "tv") { model.open("tv") }
            SortChips(model)
        }
        ChipRow {
            Facet("Genre", Genres.of(f.type), f.genres, many = true) { id -> model.change(f.copy(genres = if (id in f.genres) f.genres - id else f.genres + id)) }
            Facet("Jahrzehnt", decades, listOfNotNull(f.decade)) { model.change(f.copy(decade = it.takeIf { d -> d != f.decade })) }
            Facet("Sprache", Languages, listOfNotNull(f.language)) { model.change(f.copy(language = it.takeIf { l -> l != f.language })) }
            Facet("Bewertung", listOf(6.0 to "ab 6", 7.0 to "ab 7", 8.0 to "ab 8"), listOfNotNull(f.minRating)) { model.change(f.copy(minRating = it.takeIf { r -> r != f.minRating })) }
            val makers = Studios.streaming.map { it.filter(f.type).run { provider to network } to it.name }
            Facet("Anbieter", makers, listOf(f.provider to f.network).filter { it.first != null || it.second != null }) { (p, n) ->
                val off = f.provider == p && f.network == n
                model.change(f.copy(provider = p.takeIf { !off }, network = n.takeIf { !off }))
            }
            if (f.type == "movie") Facet("Länge", listOf(95 to "unter 95 Min.", 120 to "unter 2 Std."), listOfNotNull(f.maxRuntime)) { model.change(f.copy(maxRuntime = it.takeIf { m -> m != f.maxRuntime })) }
            if (f != BrowseFilter(f.type, sort = f.sort)) Pill("Zurücksetzen", { model.change(BrowseFilter(f.type, sort = f.sort)); over.settle() }, Icons.Filled.Close)
        }
    }
}

/** One filter: says what is chosen and opens a panel with the options. [many]: several at once, else a choice closes it. */
@Composable
private fun <T> Facet(name: String, options: List<Pair<T, String>>, chosen: List<T>, many: Boolean = false, onToggle: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val now = options.filter { it.first in chosen }.joinToString(", ") { it.second }
    Choice(if (now.isEmpty()) "$name  ▾" else "$name: $now", now.isNotEmpty()) { open = true }
    if (open) Sheet({ open = false }, 560.dp) {
        Text(name, style = Txt.Section)
        val gap = Arrangement.spacedBy(8.dp)
        val first = remember { options.indexOfFirst { it.first in chosen }.coerceAtLeast(0) }
        FlowRow(horizontalArrangement = gap, verticalArrangement = gap) {
            options.forEachIndexed { i, (v, label) ->
                Choice(label, v in chosen, if (i == first) Modifier.focusRequester(rememberAutoFocus(LocalUi.current.tv)) else Modifier) { onToggle(v); if (!many) open = false }
            }
        }
        if (many) Pill("Fertig", { open = false }, kind = PillKind.PRIMARY)
    }
}

@Composable
fun SearchScreen(core: CineCore, nav: Navigator, focus: FocusRequester) {
    val ui = LocalUi.current
    val model = nav.model(Screen.Search) { SearchModel(core, core.uiScope) }
    val listen = LocalHost.current.listen
    val cfg by core.settings.config.collectAsState()
    val page = LocalPageFocus.current
    LaunchedEffect(model) { snapshotFlow { model.query }.debounce(250).distinctUntilChanged().collect { model.search(it) } }
    LaunchedEffect(Unit) { if (FocusMemory.tag != "grid|search" && !FocusMemory.keepNavFocus) focus.requestFocusWhenReady() }
    FirstControl(focus)
    val fm = LocalFocusManager.current
    // The first chip below the field, or the chosen one. The nearest to its middle would be the last: "forget all searches".
    val chip = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // On TV the field is read-only until OK: a keyboard opened by focus alone catches UP and DOWN and is a trap.
    var typing by remember { mutableStateOf(!ui.tv) }
    Column(Modifier.fillMaxSize().padding(top = ui.top)) {
        Row(Modifier.padding(horizontal = ui.side), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { OutlinedTextField(
            value = model.query, onValueChange = { model.query = it },
            placeholder = { Text("Filme, Serien und Personen", style = Txt.Body, color = Obsidian.Dim) },
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = Obsidian.Sub) },
            trailingIcon = { if (model.query.isNotEmpty() && !ui.tv) Pill(null, { model.query = "" }, Icons.Filled.Close, label = "Leeren") },
            singleLine = true, readOnly = !typing, shape = PillShape, colors = fieldColors(), textStyle = Txt.Section,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); if (!ui.tv) fm.clearFocus() else if (!chip.requestFocus()) fm.moveFocus(FocusDirection.Down) }),
            modifier = Modifier.weight(1f).focusRequester(focus).remoteLeavesField(chip)
                .onFocusChanged { if (it.isFocused) page?.group = null else if (ui.tv) typing = false }
                .onPreviewKeyEvent { e ->
                    val open = e.key == Key.DirectionCenter || e.key == Key.Enter && !typing
                    if (open && e.type == KeyEventType.KeyUp) { typing = true; keyboard?.show() }
                    open
                }
        )
            if (listen != null) Pill(null, { listen { model.query = it } }, Glyphs.Mic, label = "Sprachsuche")
        }
        val hits = model.hits
        val asked = model.query.trim().length >= 2
        val recent = cfg.searches[cfg.activeProfile].orEmpty()
        val over = LocalOverlays.current
        val shown = remember(hits, model.kind) { hits.titles.filter { it.type == model.kind } }
        PosterGrid("grid|search", top = 16.dp) {
            if (!asked) {
                if (recent.isNotEmpty()) wide("recent") {
                    ChipRow {
                        recent.forEachIndexed { i, q -> Choice(q, false, if (i == 0) Modifier.focusRequester(chip) else Modifier) { model.query = q } }
                        Pill(null, { core.settings.update { it.copy(searches = it.searches - it.activeProfile) }; over.settle() }, Icons.Filled.Close, label = "Verlauf leeren")
                    }
                }
                if (model.trending.isNotEmpty()) wide("trend") { SectionTitle("Gerade beliebt") }
                posters(model.trending, nav)
                return@PosterGrid
            }
            if (hits.titles.isNotEmpty() || hits.people.isNotEmpty()) wide("kinds") {
                ChipRow {
                    listOf("movie" to "Filme", "tv" to "Serien", "person" to "Personen").forEach { (k, l) ->
                        val n = if (k == "person") hits.people.size else hits.titles.count { it.type == k }
                        Choice("$l  $n", model.kind == k, if (model.kind == k) Modifier.focusRequester(chip) else Modifier, Role.Tab) { model.kind = k }
                    }
                }
            }
            when {
                model.loading && hits.titles.isEmpty() && hits.people.isEmpty() -> wide("l") { Loading() }
                model.error != null -> wide("e") { Text(model.error.orEmpty(), style = Txt.Body) }
                model.loading -> Unit
                (if (model.kind == "person") hits.people.size else shown.size) == 0 -> wide("n") { Text("Keine Treffer für „${model.query.trim()}“.", style = Txt.Body) }
            }
            if (model.kind == "person") items(hits.people, { "p:" + it.id }, contentType = { "person" }) { p -> PersonCard(p) { model.keep(); over.person = p } }
            else posters(shown, nav, onOpen = model::keep)
        }
    }
}

/** Own list, or everything that is on the lists of all chosen profiles; the history of the profile below. */
@Composable
fun WatchlistScreen(core: CineCore, nav: Navigator) {
    val list by core.library.watchlist.collectAsState(core.library.watchlistNow())
    val history by core.library.history.collectAsState(core.library.historyNow())
    val me by core.library.active.collectAsState()
    val doc by core.library.doc.collectAsState()
    val profiles by core.library.profiles.collectAsState(emptyList())
    val seen by core.library.seen.collectAsState(core.library.seenNow())
    val progress by core.library.progress.collectAsState(core.library.progressNow())
    var others by remember(me) { mutableStateOf(emptySet<String>()) }
    var filter by rememberSaveable { mutableStateOf(ListFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(ListSort.ADDED) }
    val done by produceState(emptySet<String>(), list, seen, filter == ListFilter.DONE) { if (filter == ListFilter.DONE) value = core.repo.finished(list, seen) }
    val shown = remember(list, others, doc, filter, sort, seen, progress, done) {
        (if (others.isEmpty()) list else Match.overlap(listOf(list) + others.map { core.library.watchlistNow(it) })).arranged(filter, sort, seen, progress.mapTo(HashSet()) { it.mediaKey }, done)
    }
    // A list behind a PIN stays out of the comparison.
    val choices = profiles.filter { it.id != me && !it.locked }
    PosterGrid("grid|watchlist") {
        wide("title") {
            Column(Modifier.focusGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Meine Liste", style = Txt.Title)
                ChipRow { ListFilter.entries.forEachIndexed { i, f -> Choice(f.label, filter == f, if (i == 0) Modifier.firstFocus() else Modifier) { filter = f } } }
                ChipRow {
                    ListSort.entries.forEach { s -> Choice(s.label, sort == s) { sort = s } }
                    choices.forEach { p -> Choice("Auch bei ${p.name}", p.id in others) { others = if (p.id in others) others - p.id else others + p.id } }
                    Pill("Zufallswahl", { nav.push(Screen.Roulette) }, Icons.Filled.Refresh)
                }
                if (others.isNotEmpty()) Text(if (others.size == 1) "Auf beiden Listen" else "Auf allen ${others.size + 1} Listen", style = Txt.Section)
            }
        }
        if (shown.isEmpty()) wide("empty") {
            Text(if (others.isNotEmpty()) "Kein gemeinsamer Titel." else if (list.isEmpty()) "Noch leer. Mit „Meine Liste“ auf der Seite eines Titels landet er hier." else "Mit diesem Filter bleibt nichts übrig.", style = Txt.Body)
        }
        posters(shown, nav, "w:", seen)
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
                val w = if (ui.compact) 96.dp else 150.dp
                if (p?.photoUrl != null) Img(p.photoUrl, Modifier.width(w).aspectRatio(2f / 3f), w, w * 1.5f, description = p.name)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    Text(p?.name ?: s.name, style = Txt.Title)
                    MetaLine(listOfNotNull(departmentText(p?.department), p?.birthday?.take(4)?.let { "geboren $it" }))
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
    val next = films.nextUnseen(seen)
    PosterGrid("grid|" + s.id) {
        wide("head") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(c?.name ?: s.name, style = Txt.Title)
                if (films.isNotEmpty()) MetaLine(listOf("${films.size} Filme", "$done gesehen"))
                if (!c?.overview.isNullOrBlank()) Text(c.overview, style = Txt.Body, modifier = Modifier.widthIn(max = 720.dp))
                if (next != null) Pill(if (done == 0) "Mit „${next.title}“ anfangen" else "Weiter mit „${next.title}“", { nav.play(resumeTarget(core, next)) }, Icons.Filled.PlayArrow, PillKind.PRIMARY, Modifier.firstFocus())
            }
        }
        model.error?.let { e -> wide("error") { Text(e, style = Txt.Body) } }
        if (c == null && model.error == null) wide("loading") { Loading() }
        posters(films, nav, "", seen, next?.key, { it.year.ifEmpty { "angekündigt" } })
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
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp), modifier = if (ui.compact) Modifier.fillMaxWidth() else Modifier.width(260.dp)) {
            val s = scale.value
            if (m != null) Img(m.posterUrl, Modifier.width(200.dp * s).aspectRatio(2f / 3f), 200.dp, 300.dp, crossfade = 0, description = m.title)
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
