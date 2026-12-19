package de.cinelite.core

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

/** A streaming service or studio: [provider] filters films (watch region DE), [network]/[company] filter series. */
@Immutable
data class Studio(val id: String, val name: String, val provider: Int? = null, val network: Int? = null, val company: Int? = null) {
    fun filter(type: String): BrowseFilter = when {
        company != null -> BrowseFilter(type = type, company = company)
        type == "tv" && network != null -> BrowseFilter(type = "tv", network = network)
        else -> BrowseFilter(type = type, provider = provider)
    }
}

object Studios {
    val streaming = listOf(
        Studio("appletv", "Apple TV+", provider = 350, network = 2552),
        Studio("netflix", "Netflix", provider = 8, network = 213),
        Studio("disney", "Disney+", provider = 337, network = 2739),
        Studio("amazon", "Prime Video", provider = 9, network = 1024),
        Studio("hbo", "HBO", provider = 1899, network = 49)
    )
    val anime = listOf(
        Studio("ghibli", "Studio Ghibli", company = 10342), Studio("mappa", "MAPPA", company = 21444),
        Studio("ufotable", "ufotable", company = 5887), Studio("madhouse", "Madhouse", company = 3464),
        Studio("bones", "Bones", company = 2849), Studio("wit", "Wit Studio", company = 31058),
        Studio("kyoani", "Kyoto Animation", company = 5438), Studio("toei", "Toei Animation", company = 5542)
    )

    fun byId(id: String?): Studio? = (streaming + anime).firstOrNull { it.id == id }
}

enum class SortBy(val label: String, val param: String) {
    POPULAR("Beliebt", "popularity.desc"),
    RATING("Top bewertet", "vote_average.desc"),
    NEWEST("Neueste", "date.desc")
}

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
    val network: Int? = null,
    val company: Int? = null,
    val minRating: Double? = null
) {
    fun params(): List<Pair<String, String?>> = buildList {
        val date = if (type == "tv") "first_air_date" else "primary_release_date"
        add("sort_by" to if (sort == SortBy.NEWEST) "$date.desc" else sort.param)
        if (genres.isNotEmpty()) add("with_genres" to genres.joinToString(if (anyGenre) "|" else ","))
        if (maxRuntime != null) { add("with_runtime.lte" to "$maxRuntime"); add("with_runtime.gte" to "20") }
        language?.let { add("with_original_language" to it) }
        provider?.let { add("with_watch_providers" to "$it"); add("watch_region" to "DE") }
        network?.let { add("with_networks" to "$it") }
        company?.let { add("with_companies" to "$it") }
        minRating?.let { add("vote_average.gte" to "$it") }
        // Without a vote floor both lists fill up with titles only a handful of people rated.
        if (sort == SortBy.RATING || minRating != null) add("vote_count.gte" to "300")
        if (sort == SortBy.NEWEST) { add("$date.lte" to isoDate(nowMillis())); add("vote_count.gte" to "20") }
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
    val error: String? = null
)

enum class HubId(val title: String, val file: String) {
    HOME("Startseite", "hub-home.json"), MOVIES("Filme", "hub-movies.json"),
    SERIES("Serien", "hub-series.json"), ANIME("Anime", "hub-anime.json")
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
class HubStore(dir: String, private val repo: TmdbRepository, private val scope: CoroutineScope, val id: HubId) {
    private val file = JsonFile(dir, id.file)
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
            _state.value = _state.value.copy(loading = true, error = null)
            if (force) repo.clearCache()
            val (fresh, error) = load()
            _state.value = when {
                fresh.shelves.isNotEmpty() -> {
                    loadedAt = nowMillis()
                    runCatching { file.write(SyncJson.encodeToString(HubState.serializer(), fresh)) }
                    fresh
                }
                _state.value.shelves.isNotEmpty() -> _state.value.copy(loading = false)
                else -> HubState(error = error?.diagnostic("CATALOG") ?: "CATALOG · keine Einträge von TMDB erhalten.")
            }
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
                    browse("ghibli", "Studio Ghibli", BrowseFilter(company = 10342)),
                    browse("mappa", "MAPPA", BrowseFilter(type = "tv", company = 21444)),
                    browse("ufotable", "ufotable", BrowseFilter(type = "tv", company = 5887))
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

    private companion object { const val FRESH_MS = 10 * 60_000L }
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
