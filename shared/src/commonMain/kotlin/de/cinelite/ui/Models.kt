package de.cinelite.ui

import de.cinelite.core.diagnostic
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.cinelite.core.CineCore
import de.cinelite.core.EpisodeDto
import de.cinelite.core.Media
import de.cinelite.core.PlayTarget
import de.cinelite.core.SeasonInfo
import de.cinelite.core.ratingText
import de.cinelite.core.runtimeText
import de.cinelite.core.toMedia
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

sealed interface Screen {
    data object Home : Screen
    data object Movies : Screen
    data object Series : Screen
    data object Anime : Screen
    data object Watchlist : Screen
    data object Search : Screen
    data object Settings : Screen
    data class Detail(val media: Media) : Screen
    data class Player(val target: PlayTarget) : Screen
}

val TabScreens = listOf(Screen.Home, Screen.Movies, Screen.Series, Screen.Anime, Screen.Watchlist, Screen.Search, Screen.Settings)

fun Screen.tabLabel(): String = when (this) {
    Screen.Home -> "Start"
    Screen.Movies -> "Filme"
    Screen.Series -> "Serien"
    Screen.Anime -> "Anime"
    Screen.Watchlist -> "Merkliste"
    Screen.Search -> "Suche"
    Screen.Settings -> "Einstellungen"
    else -> ""
}

/** Tab root + pushed screens (detail, player). */
class Navigator {
    var tab by mutableStateOf<Screen>(Screen.Home)
        private set
    val stack = mutableStateListOf<Screen>()
    val current: Screen get() = stack.lastOrNull() ?: tab
    val canGoBack: Boolean get() = stack.isNotEmpty() || tab != Screen.Home

    fun selectTab(s: Screen) { stack.clear(); tab = s }
    fun push(s: Screen) { if (stack.lastOrNull() != s) stack.add(s) }
    fun back(): Boolean = when {
        stack.isNotEmpty() -> { stack.removeAt(stack.lastIndex); true }
        tab != Screen.Home -> { tab = Screen.Home; true }
        else -> false
    }
}

@Immutable
data class MediaRow(val title: String, val items: List<Media>)

class HomeModel(private val core: CineCore, private val scope: CoroutineScope) {
    var rows by mutableStateOf<List<MediaRow>>(emptyList()); private set
    var hero by mutableStateOf<List<Media>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    private var job: Job? = null

    fun load(force: Boolean = false) {
        if (!force && (rows.isNotEmpty() || job?.isActive == true)) return
        job?.cancel()
        job = scope.launch {
            loading = true; error = null
            if (force) core.repo.clearCache()
            val trends = async { core.repo.trending() }
            val pm = async { core.repo.popularMovies(1) }
            val ps = async { core.repo.popularSeries(1) }
            val an = async { core.repo.anime(1) }
            val action = async { core.repo.discover("28|878") }
            val comedy = async { core.repo.discover("35") }
            val t = trends.await()
            val list = buildList {
                t.getOrNull()?.let { add(MediaRow("Aktuelle Trends", it)) }
                pm.await().getOrNull()?.let { add(MediaRow("Beliebte Filme", it.first)) }
                ps.await().getOrNull()?.let { add(MediaRow("Beliebte Serien", it.first)) }
                an.await().getOrNull()?.let { add(MediaRow("Anime", it.first)) }
                action.await().getOrNull()?.let { add(MediaRow("Action & Sci-Fi", it)) }
                comedy.await().getOrNull()?.let { add(MediaRow("Komödien", it)) }
            }.filter { it.items.isNotEmpty() }
            rows = list
            hero = t.getOrNull().orEmpty().filter { it.backdropPath != null }.take(6)
            error = if (list.isEmpty()) t.exceptionOrNull()?.diagnostic("CATALOG") ?: "CATALOG · keine Einträge von TMDB erhalten." else null
            loading = false
        }
    }
}

enum class CatalogKind(val title: String) { MOVIES("Filme"), SERIES("Serien"), ANIME("Anime") }

class CatalogModel(private val core: CineCore, private val scope: CoroutineScope, val kind: CatalogKind) {
    val items = mutableStateListOf<Media>()
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    private var page = 0
    private var total = 1
    private val seen = HashSet<String>()

    val canLoadMore: Boolean get() = page < total && !loading

    fun loadMore() {
        if (loading || page >= total) return
        loading = true; error = null
        scope.launch {
            val next = page + 1
            val r = when (kind) {
                CatalogKind.MOVIES -> core.repo.popularMovies(next)
                CatalogKind.SERIES -> core.repo.popularSeries(next)
                CatalogKind.ANIME -> core.repo.anime(next)
            }
            r.onSuccess { (list, pages) ->
                page = next
                total = pages.coerceAtMost(500)
                items.addAll(list.filter { seen.add(it.key) })
            }.onFailure { error = it.message ?: "Laden fehlgeschlagen." }
            loading = false
        }
    }

    fun ensureLoaded() { if (items.isEmpty()) loadMore() }
}

class SearchModel(private val core: CineCore, private val scope: CoroutineScope) {
    var query by mutableStateOf("")
    var results by mutableStateOf<List<Media>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    private var job: Job? = null

    fun search(q: String) {
        job?.cancel()
        val t = q.trim()
        if (t.length < 2) { results = emptyList(); error = null; loading = false; return }
        job = scope.launch {
            loading = true
            core.repo.search(t)
                .onSuccess { results = it; error = null }
                .onFailure { error = it.message ?: "Suche fehlgeschlagen." }
            loading = false
        }
    }
}

class DetailModel(private val core: CineCore, private val scope: CoroutineScope, initial: Media) {
    var media by mutableStateOf(initial); private set
    var meta by mutableStateOf<List<String>>(emptyList()); private set
    var seasons by mutableStateOf<List<SeasonInfo>>(emptyList()); private set
    var season by mutableStateOf(1); private set
    var episodes by mutableStateOf<List<EpisodeDto>>(emptyList()); private set
    var episodesLoading by mutableStateOf(false); private set
    var loading by mutableStateOf(true); private set
    var error by mutableStateOf<String?>(null); private set
    var anilistId by mutableStateOf<Long?>(null); private set
    var animeMode by mutableStateOf(false)
    private var seasonJob: Job? = null

    fun load() {
        loading = true; error = null
        scope.launch {
            val m = media
            if (m.type == "movie") {
                core.repo.movie(m.id).onSuccess { d ->
                    media = d.toMedia()
                    meta = buildList {
                        if (media.year.isNotEmpty()) add(media.year)
                        d.runtime?.takeIf { it > 0 }?.let { add(runtimeText(it)) }
                        if (d.voteAverage > 0) add("★ " + ratingText(d.voteAverage))
                        d.genres.take(2).forEach { add(it.name) }
                    }
                }.onFailure { error = it.message }
            } else {
                core.repo.tv(m.id).onSuccess { d ->
                    media = d.toMedia()
                    seasons = d.seasons.filter { it.seasonNumber > 0 && it.episodeCount > 0 }
                    meta = buildList {
                        if (media.year.isNotEmpty()) add(media.year)
                        if (d.numberOfSeasons > 0) add(if (d.numberOfSeasons == 1) "1 Staffel" else "${d.numberOfSeasons} Staffeln")
                        if (d.voteAverage > 0) add("★ " + ratingText(d.voteAverage))
                        d.genres.take(2).forEach { add(it.name) }
                    }
                    val resume = core.library.progressByKey(media.key)?.season
                    selectSeason(resume?.takeIf { s -> seasons.any { it.seasonNumber == s } } ?: seasons.firstOrNull()?.seasonNumber ?: 1)
                    if (media.isAnimeCandidate) launch { anilistId = core.aniList.findAnimeId(d.name) }
                }.onFailure { error = it.message }
            }
            loading = false
        }
    }

    fun selectSeason(n: Int) {
        season = n
        seasonJob?.cancel()
        episodesLoading = true
        seasonJob = scope.launch {
            val r = core.repo.season(media.id, n)
            episodes = r.getOrNull()?.episodes.orEmpty()
            r.exceptionOrNull()?.let { error = it.diagnostic("DETAILS") }
            episodesLoading = false
        }
    }

    /** Resume target (or a fresh start when [fromStart]). */
    fun target(fromStart: Boolean = false, season: Int? = null, episode: Int? = null): PlayTarget {
        val p = core.library.progressByKey(media.key)
        val s = season ?: p?.season ?: 1
        val e = episode ?: p?.episode ?: 1
        val same = p != null && (media.type != "tv" || (p.season == s && p.episode == e))
        val start = if (fromStart || !same) 0L else p?.positionSeconds ?: 0L
        val anime = if (animeMode) anilistId else null
        return PlayTarget(media, if (anime != null) 1 else s, e, start, anime)
    }
}

/** Resume a "continue watching" entry directly. */
fun resumeTarget(core: CineCore, m: Media): PlayTarget {
    val p = core.library.progressByKey(m.key)
    return PlayTarget(m, p?.season ?: 1, p?.episode ?: 1, p?.positionSeconds ?: 0L)
}
