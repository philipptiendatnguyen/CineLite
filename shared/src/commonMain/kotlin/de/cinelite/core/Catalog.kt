package de.cinelite.core

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** TMDB genre ids; films and series use different sets. */
object Genres {
    val movie = listOf(
        28 to "Action", 12 to "Abenteuer", 16 to "Animation", 35 to "Komödie", 80 to "Krimi", 99 to "Dokumentation",
        18 to "Drama", 10751 to "Familie", 14 to "Fantasy", 36 to "Historie", 27 to "Horror", 10402 to "Musik",
        9648 to "Mystery", 10749 to "Romanze", 878 to "Science-Fiction", 53 to "Thriller", 10752 to "Krieg", 37 to "Western"
    )
    val tv = listOf(
        10759 to "Action & Abenteuer", 16 to "Animation", 35 to "Komödie", 80 to "Krimi", 99 to "Dokumentation", 18 to "Drama",
        10751 to "Familie", 10762 to "Kinder", 9648 to "Mystery", 10765 to "Sci-Fi & Fantasy", 10768 to "Krieg & Politik", 37 to "Western"
    )

    fun of(type: String) = if (type == "tv") tv else movie
}

/** A streaming service or studio: [network] filters series, [company] both, [provider] films (watch region DE). "|" means "or". */
@Immutable
data class Studio(val id: String, val name: String, val provider: Int? = null, val network: String? = null, val company: String? = null) {
    fun filter(type: String): BrowseFilter = when {
        type == "tv" && network != null -> BrowseFilter(type = "tv", network = network)
        company != null -> BrowseFilter(type = type, company = company)
        else -> BrowseFilter(type = type, provider = provider)
    }

    fun made(f: BrowseFilter): Boolean = filter(f.type).let { it.canTrend == false && it.network == f.network && it.company == f.company && it.provider == f.provider }
}

/** Ids as listed in TMDB's public exports. */
object Studios {
    val streaming = listOf(
        Studio("appletv", "Apple TV+", provider = 350, network = "2552"),
        Studio("netflix", "Netflix", provider = 8, network = "213"),
        Studio("disney", "Disney+", provider = 337, network = "2739"),
        Studio("amazon", "Prime Video", provider = 9, network = "1024"),
        Studio("hbo", "HBO", provider = 1899, network = "49")
    )
    /** The tile row of the start page. */
    val brands = listOf(
        Studio("b-disney", "Disney", company = "2|6125", network = "2739"), Studio("b-pixar", "Pixar", company = "3"),
        Studio("b-marvel", "Marvel", company = "420"), Studio("b-lucas", "Lucasfilm", company = "1"),
        Studio("b-hbo", "HBO", company = "3268|7429", network = "49"), Studio("b-a24", "A24", company = "41077"), streaming[0], Studio(ANIME, "Anime")
    )
    /** Leads to the page of that name instead of a filter. */
    const val ANIME = "b-anime"
    val anime = listOf(
        Studio("ghibli", "Studio Ghibli", company = "10342"), Studio("mappa", "MAPPA", company = "21444"),
        Studio("ufotable", "ufotable", company = "5887"), Studio("madhouse", "Madhouse", company = "3464"),
        Studio("bones", "Bones", company = "2849"), Studio("wit", "Wit Studio", company = "31058"),
        Studio("kyoani", "Kyoto Animation", company = "5438"), Studio("toei", "Toei Animation", company = "5542")
    )

    /** Whose page [f] is; the brand of a series page is not told by its network alone, so [name] decides first. */
    fun of(name: String, f: BrowseFilter): Studio? = (brands + streaming + anime).filter { it.made(f) }.let { l -> l.firstOrNull { it.name == name } ?: l.firstOrNull() }
}

enum class SortBy(val label: String, val param: String) {
    TRENDING("Im Trend", "popularity.desc"),
    POPULAR("Beliebt", "popularity.desc"),
    RATING("Bewertung", "vote_average.desc"),
    NEWEST("Neueste", "date.desc")
}

/** Original languages worth a filter of their own. */
val Languages = listOf(
    "de" to "Deutsch", "en" to "Englisch", "fr" to "Französisch", "es" to "Spanisch", "it" to "Italienisch",
    "ja" to "Japanisch", "ko" to "Koreanisch", "da" to "Dänisch", "sv" to "Schwedisch"
)

/** Everything a category grid can be narrowed by; [params] is the matching TMDB discover query. */
@Immutable
@Serializable
data class BrowseFilter(
    val type: String = "movie",
    val genres: List<Int> = emptyList(),
    /** true: any of [genres]; false: all of them. */
    val anyGenre: Boolean = false,
    val maxRuntime: Int? = null,
    val sort: SortBy = SortBy.POPULAR,
    val language: String? = null,
    val provider: Int? = null,
    val network: String? = null,
    val company: String? = null,
    val minRating: Double? = null,
    /** First year of the decade. */
    val decade: Int? = null
) {
    /** The trend list can only be narrowed by what its entries carry themselves. */
    val canTrend: Boolean get() = provider == null && network == null && company == null && maxRuntime == null

    fun matches(m: Media): Boolean =
        (genres.isEmpty() || if (anyGenre) genres.any { it in m.genreIds } else m.genreIds.containsAll(genres)) &&
            (language == null || m.originalLanguage == language) && (minRating == null || m.rating >= minRating) &&
            (decade == null || m.year.toIntOrNull()?.let { it in decade..decade + 9 } == true)

    fun params(): List<Pair<String, String?>> = buildList {
        val date = if (type == "tv") "first_air_date" else "primary_release_date"
        val today = isoDate(nowMillis())
        if (decade != null) add("$date.gte" to "$decade-01-01")
        listOfNotNull(decade?.let { "${it + 9}-12-31" }, today.takeIf { sort == SortBy.NEWEST }).minOrNull()?.let { add("$date.lte" to it) }
        add("sort_by" to if (sort == SortBy.NEWEST) "$date.desc" else sort.param)
        if (genres.isNotEmpty()) add("with_genres" to genres.joinToString(if (anyGenre) "|" else ","))
        if (maxRuntime != null) { add("with_runtime.lte" to "$maxRuntime"); add("with_runtime.gte" to "20") }
        language?.let { add("with_original_language" to it) }
        provider?.let { add("with_watch_providers" to "$it"); add("watch_region" to "DE") }
        network?.let { add("with_networks" to it) }
        company?.let { add("with_companies" to it) }
        minRating?.let { add("vote_average.gte" to "$it") }
        // Without a vote floor both lists fill up with titles only a handful of people rated.
        if (sort == SortBy.RATING || minRating != null) add("vote_count.gte" to "300")
        else if (sort == SortBy.NEWEST) add("vote_count.gte" to "20")
    }
}

/** "Heute Abend": a mood becomes a discover filter. */
enum class Mood(val label: String, val hint: String, val filter: BrowseFilter) {
    LIGHT("Leicht und lustig", "Komödien unter zwei Stunden", BrowseFilter(genres = listOf(35), maxRuntime = 120, minRating = 6.3)),
    TENSE("Spannend", "Thriller und Krimis", BrowseFilter(genres = listOf(53, 80), anyGenre = true, minRating = 6.8)),
    EPIC("Großes Kino", "Abenteuer und Science-Fiction", BrowseFilter(genres = listOf(12, 878), anyGenre = true, minRating = 7.0)),
    COZY("Gemütlich", "Familie und Animation", BrowseFilter(genres = listOf(10751, 16), anyGenre = true, minRating = 6.8)),
    ROMANTIC("Romantisch", "Liebesfilme", BrowseFilter(genres = listOf(10749), minRating = 6.8)),
    DARK("Düster", "Horror und Mystery", BrowseFilter(genres = listOf(27, 9648), anyGenre = true, minRating = 6.3)),
    THOUGHTFUL("Nachdenklich", "Dramen, die bleiben", BrowseFilter(genres = listOf(18), minRating = 7.6)),
    SHORT("Kurz", "Unter 95 Minuten", BrowseFilter(maxRuntime = 95, minRating = 6.5))
}

/** Home chips that narrow the rows on screen. */
enum class QuickFilter(val label: String) { SHORT("Unter 95 Min."), UNSEEN("Noch ungesehen"), TOP("Top bewertet") }

enum class ShelfStyle { NORMAL, RANKED }

@Immutable
@Serializable
data class Shelf(
    val id: String, val title: String, val items: List<Media>, val style: ShelfStyle = ShelfStyle.NORMAL,
    /** The same selection as an endless page ("Alle ansehen"); null for fixed lists such as the top ten. */
    val all: BrowseFilter? = null
)

@Immutable
@Serializable
data class HubState(
    val hero: List<Media> = emptyList(),
    val shelves: List<Shelf> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    /** Media key -> logo, age rating and news of the [hero] titles, so the first frame has them. */
    val info: Map<String, TitleInfo> = emptyMap()
)

enum class HubId(val file: String) {
    HOME("hub-home.json"), MOVIES("hub-movies.json"), SERIES("hub-series.json"), ORIGINALS("hub-originals.json"), ANIME("hub-anime.json")
}

/** Keeps only titles that pass every chip; empty rows disappear. */
fun List<Shelf>.applyQuickFilters(active: Set<QuickFilter>, seen: Set<String>, short: Set<String>): List<Shelf> {
    if (active.isEmpty()) return this
    return map { s ->
        s.copy(style = ShelfStyle.NORMAL, items = s.items.filter { m ->
            (QuickFilter.UNSEEN !in active || (m.key !in seen && seen.none { it.startsWith(m.key + ":") })) &&
                (QuickFilter.TOP !in active || m.rating >= 7.5) &&
                (QuickFilter.SHORT !in active || m.key in short || m.runtime in 1..95)
        })
    }.filter { it.items.isNotEmpty() }
}

/**
 * Rows of one hub page. The last result is kept as one small JSON file, so the next start paints real
 * content at once and the network refresh runs behind it.
 */
class HubStore(dir: String, private val repo: TmdbRepository, private val scope: CoroutineScope, val id: HubId, lang: Lang = Lang.DE) {
    private val file = JsonFile(dir, if (lang == Lang.DE) id.file else lang.name.lowercase() + "-" + id.file)
    private val _state = MutableStateFlow(
        file.read()?.let { runCatching { SyncJson.decodeFromString(HubState.serializer(), it) }.getOrNull() }?.copy(loading = false, error = null) ?: HubState()
    )
    val state: StateFlow<HubState> = _state.asStateFlow()
    private var job: Job? = null
    private var loadedAt = 0L

    fun refresh(force: Boolean = false) {
        if (job?.isActive == true && !force) return
        if (!force && _state.value.shelves.isNotEmpty() && nowMillis() - loadedAt < FRESH_MS) return
        job?.cancel()
        job = scope.launch {
            // Saved rows are on screen already: the start of the app belongs to them, the network comes after it.
            if (!force && loadedAt == 0L && _state.value.shelves.isNotEmpty()) delay(QUIET_MS)
            _state.value = _state.value.copy(loading = true, error = null)
            if (force) repo.clearCache()
            val (fresh, error) = load()
            if (fresh.shelves.isEmpty()) {
                _state.value = if (_state.value.shelves.isNotEmpty()) _state.value.copy(loading = false)
                else HubState(error = error?.diagnostic("CATALOG") ?: "CATALOG · keine Einträge von TMDB erhalten.")
                return@launch
            }
            loadedAt = nowMillis()
            val known = _state.value.info
            _state.value = fresh.copy(info = known.filterKeys { k -> fresh.hero.any { it.key == k } })
            val info = fresh.hero.map { m -> async { repo.info(m).getOrNull()?.let { m.key to it } } }.awaitAll().filterNotNull().toMap()
            _state.value = fresh.copy(info = info)
            runCatching { file.write(SyncJson.encodeToString(HubState.serializer(), _state.value)) }
        }
    }

    private suspend fun load(): Pair<HubState, Throwable?> = coroutineScope {
        class Pending(val id: String, val title: String, val style: ShelfStyle, val all: BrowseFilter?, val job: Deferred<Result<List<Media>>>)
        fun row(id: String, title: String, style: ShelfStyle = ShelfStyle.NORMAL, all: BrowseFilter? = null, block: suspend () -> Result<List<Media>>) =
            Pending(id, title, style, all, async { block() })
        fun browse(id: String, title: String, f: BrowseFilter) = row(id, title, all = f) { repo.browse(f).map { it.first } }

        val jobs = when (this@HubStore.id) {
            HubId.HOME -> listOf(
                row("trending", "Aktuelle Trends") { repo.trending() },
                row("top-movies", "Top 10 Filme heute", ShelfStyle.RANKED) { repo.trendingDay("movie") },
                row("top-series", "Top 10 Serien heute", ShelfStyle.RANKED) { repo.trendingDay("tv") },
                row("popular-movies", "Beliebte Filme", all = BrowseFilter()) { repo.popularMovies(1).map { it.first } },
                browse("action", "Action und Science-Fiction", BrowseFilter(genres = listOf(28, 878), anyGenre = true)),
                browse("comedy", "Komödien", BrowseFilter(genres = listOf(35))),
                row("anime", "Anime", all = BrowseFilter(type = "tv", genres = listOf(16), language = "ja")) { repo.anime(1).map { it.first } },
                row("acclaimed", "Von der Kritik gefeiert", all = BrowseFilter(sort = SortBy.RATING)) { repo.topRated("movie") }
            )
            // Series the services made or commissioned themselves: TMDB lists them under the network.
            HubId.ORIGINALS -> Studios.streaming.mapNotNull { it.network }.joinToString("|").let { all ->
                listOf(
                    browse("new", "Neue Originals", BrowseFilter(type = "tv", network = all, sort = SortBy.NEWEST)),
                    browse("best", "Bestbewertete Originals", BrowseFilter(type = "tv", network = all, sort = SortBy.RATING))
                ) + (Studios.streaming + Studio("hulu", "Hulu", network = "453") + Studio("paramount", "Paramount+", network = "4330")).map { browse(it.id, it.name, it.filter("tv")) }
            }
            HubId.MOVIES -> listOf(
                row("top-movies", "Top 10 Filme heute", ShelfStyle.RANKED) { repo.trendingDay("movie") },
                row("popular-movies", "Beliebt", all = BrowseFilter()) { repo.popularMovies(1).map { it.first } },
                browse("thriller", "Thriller", BrowseFilter(genres = listOf(53))),
                browse("scifi", "Science-Fiction", BrowseFilter(genres = listOf(878))),
                browse("drama", "Drama", BrowseFilter(genres = listOf(18))),
                browse("comedy", "Komödie", BrowseFilter(genres = listOf(35))),
                browse("family", "Familie", BrowseFilter(genres = listOf(10751))),
                browse("horror", "Horror", BrowseFilter(genres = listOf(27))),
                browse("docs", "Dokumentation", BrowseFilter(genres = listOf(99))),
                row("top-rated", "Bestbewertet", all = BrowseFilter(sort = SortBy.RATING)) { repo.topRated("movie") }
            )
            HubId.SERIES -> listOf(
                row("top-series", "Top 10 Serien heute", ShelfStyle.RANKED) { repo.trendingDay("tv") },
                row("popular-series", "Beliebt", all = BrowseFilter(type = "tv")) { repo.popularSeries(1).map { it.first } },
                browse("drama", "Drama", BrowseFilter(type = "tv", genres = listOf(18))),
                browse("crime", "Krimi", BrowseFilter(type = "tv", genres = listOf(80))),
                browse("scifi", "Sci-Fi und Fantasy", BrowseFilter(type = "tv", genres = listOf(10765))),
                browse("comedy", "Komödie", BrowseFilter(type = "tv", genres = listOf(35))),
                browse("appletv", "Apple TV+", Studios.streaming[0].filter("tv")),
                browse("netflix", "Netflix", Studios.streaming[1].filter("tv")),
                browse("hbo", "HBO", Studios.streaming[4].filter("tv")),
                row("top-rated", "Bestbewertet", all = BrowseFilter(type = "tv", sort = SortBy.RATING)) { repo.topRated("tv") }
            )
            HubId.ANIME -> {
                val base = BrowseFilter(type = "tv", genres = listOf(16), language = "ja")
                listOf(
                    row("popular", "Beliebt", all = base) { repo.anime(1).map { it.first } },
                    browse("rated", "Bestbewertet", base.copy(sort = SortBy.RATING)),
                    browse("new", "Neu gestartet", base.copy(sort = SortBy.NEWEST)),
                    browse("films", "Anime-Filme", base.copy(type = "movie")),
                    browse("action", "Action", base.copy(genres = listOf(16, 10759))),
                    browse("comedy", "Komödie", base.copy(genres = listOf(16, 35))),
                    browse("ghibli", "Studio Ghibli", BrowseFilter(company = "10342")),
                    browse("mappa", "MAPPA", BrowseFilter(type = "tv", company = "21444")),
                    browse("ufotable", "ufotable", BrowseFilter(type = "tv", company = "5887"))
                )
            }
        }
        val done = jobs.map { it to it.job.await() }
        val shelves = done.mapNotNull { (p, r) ->
            val list = r.getOrNull().orEmpty().filter { it.posterPath != null }
            if (list.isEmpty()) null else Shelf(p.id, p.title, (if (p.style == ShelfStyle.RANKED) list.take(10) else list).map { it.copy(overview = it.overview.take(280)) }, p.style, p.all)
        }
        val hero = shelves.firstOrNull()?.items.orEmpty().filter { it.backdropPath != null && it.overview.isNotBlank() }.take(6)
        HubState(hero, shelves) to done.firstNotNullOfOrNull { it.second.exceptionOrNull() }
    }

    companion object {
        private const val FRESH_MS = 10 * 60_000L
        /** Peace for the first seconds of a start with a saved page. */
        const val QUIET_MS = 1_500L
    }
}

/**
 * "Für dich": rows made from what a profile watched and saved. Worked out on the device from TMDB's recommendations,
 * kept in one file per profile and renewed once a day or after something new was watched.
 */
class ForYou(private val dir: String, private val library: LibraryStore, private val repo: TmdbRepository, private val scope: CoroutineScope, private val lang: () -> Lang) {
    @Serializable
    private data class Saved(val at: Long = 0, val seeds: List<String> = emptyList(), val shelves: List<Shelf> = emptyList())

    /** Profile and language, and their rows. */
    private val rows = MutableStateFlow("" to emptyList<Shelf>())
    /** Rows of the active profile; empty until there is something to go by. */
    val shelves: Flow<List<Shelf>> = combine(rows, library.active) { _, _ -> now() }.distinctUntilChanged()
    fun now(): List<Shelf> = rows.value.let { (of, list) -> if (of.startsWith(library.active.value + "-")) list else emptyList() }
    private var job: Job? = null

    fun refresh() {
        job?.cancel()
        job = scope.launch {
            val name = library.active.value + "-" + lang().name
            val file = JsonFile(dir, "foryou-$name.json")
            val saved = file.read()?.let { runCatching { SyncJson.decodeFromString(Saved.serializer(), it) }.getOrNull() } ?: Saved()
            if (rows.value.first != name) rows.value = name to saved.shelves
            val watched = library.historyNow().map { it.media }.distinctBy { it.key }.take(3)
            val listed = library.watchlistNow().filter { l -> watched.none { it.key == l.key } }.take(2)
            val seeds = (watched + listed).map { it.key }
            if (seeds.isEmpty() || seeds == saved.seeds && nowMillis() - saved.at < DAY_MS) return@launch
            delay(HubStore.QUIET_MS)
            val related = (watched + listed).map { m -> async { related(m) } }.awaitAll()
            // Without a connection the old rows stay.
            if (related.all { it.isEmpty() }) return@launch
            val known = library.seenNow() + library.historyNow().map { it.media.key } + library.watchlistNow().map { it.key }
            val fresh = pick(watched.zip(related), related.drop(watched.size), known)
            rows.value = name to fresh
            runCatching { file.write(SyncJson.encodeToString(Saved.serializer(), Saved(nowMillis(), seeds, fresh))) }
        }
    }

    private suspend fun related(m: Media): List<Media> {
        val best = (if (m.type == "movie") repo.movie(m.id).map { it.recommendations } else repo.tv(m.id).map { it.recommendations }).getOrNull()?.results?.toMediaList(m.type).orEmpty()
        return if (best.size >= FULL) best else best + repo.similar(m).getOrNull().orEmpty()
    }

    companion object {
        private const val DAY_MS = 86_400_000L
        private const val FULL = 12
        /** A shorter row looks like a mistake. */
        private const val LEAST = 5

        /** One row per watched title, one for the whole list; nothing [known] and nothing twice. */
        internal fun pick(watched: List<Pair<Media, List<Media>>>, listed: List<List<Media>>, known: Set<String>): List<Shelf> {
            val used = known.toHashSet()
            fun take(from: List<Media>) = from.filter { it.posterPath != null && it.key !in used }.distinctBy { it.key }.take(20)
                .takeIf { it.size >= LEAST }?.map { m -> used += m.key; m.copy(overview = m.overview.take(280)) }
            val because = watched.mapNotNull { (m, from) -> take(from)?.let { Shelf("because-" + m.key, "Weil du „${m.title}“ gesehen hast", it) } }
            val mixed = (0 until (listed.maxOfOrNull { it.size } ?: 0)).flatMap { i -> listed.mapNotNull { it.getOrNull(i) } }
            return because + listOfNotNull(take(mixed)?.let { Shelf("list", "Passend zu deiner Liste", it) })
        }
    }
}

/** `yyyy-MM-dd` (UTC) for an epoch time; avoids a date library for one format. */
fun isoDate(millis: Long): String {
    var z = millis.floorDiv(86_400_000L) + 719_468
    val era = z.floorDiv(146_097L)
    z -= era * 146_097
    val yoe = (z - z / 1460 + z / 36_524 - z / 146_096) / 365
    val doy = z - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val d = doy - (153 * mp + 2) / 5 + 1
    val m = if (mp < 10) mp + 3 else mp - 9
    val y = yoe + era * 400 + if (m <= 2) 1 else 0
    return "$y-${m.toString().padStart(2, '0')}-${d.toString().padStart(2, '0')}"
}
