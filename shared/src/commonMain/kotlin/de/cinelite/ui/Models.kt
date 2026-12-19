package de.cinelite.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import de.cinelite.core.AniIds
import de.cinelite.core.BrowseFilter
import de.cinelite.core.CineCore
import de.cinelite.core.CollectionDto
import de.cinelite.core.EpisodeDto
import de.cinelite.core.HubId
import de.cinelite.core.Media
import de.cinelite.core.PersonDto
import de.cinelite.core.PersonRef
import de.cinelite.core.PlayTarget
import de.cinelite.core.SeasonInfo
import de.cinelite.core.diagnostic
import de.cinelite.core.ratingText
import de.cinelite.core.runtimeText
import de.cinelite.core.toMedia
import de.cinelite.core.toMediaList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

sealed interface Screen {
    /** Stable name; scroll positions and page models are kept under it. */
    val id: String

    data class Hub(val hub: HubId) : Screen { override val id get() = "hub-" + hub.name }
    data object Categories : Screen { override val id = "categories" }
    data object Watchlist : Screen { override val id = "watchlist" }
    data object Search : Screen { override val id = "search" }
    data object Settings : Screen { override val id = "settings" }
    data class SettingsPage(val page: SettingsId) : Screen { override val id get() = "set-" + page.name }
    data class Browse(val title: String, val filter: BrowseFilter) : Screen { override val id get() = "browse-$title" }
    data class Detail(val media: Media) : Screen { override val id get() = "d:" + media.key }
    data class Person(val personId: Long, val name: String) : Screen { override val id get() = "person-$personId" }
    data class Franchise(val collectionId: Long, val name: String) : Screen { override val id get() = "col-$collectionId" }
    data object Roulette : Screen { override val id = "roulette" }
    data object Party : Screen { override val id = "party" }
    data object Profiles : Screen { override val id = "profiles" }
    data class Letterboxd(val files: Map<String, String>) : Screen { override val id get() = "letterboxd" }
    data class Player(val target: PlayTarget) : Screen { override val id get() = "player" }

    companion object { val Home: Screen = Hub(HubId.HOME) }
}

class Tab(val screen: Screen, val label: String)

val Tabs = listOf(
    Tab(Screen.Home, "Startseite"), Tab(Screen.Hub(HubId.MOVIES), "Filme"), Tab(Screen.Hub(HubId.SERIES), "Serien"),
    Tab(Screen.Hub(HubId.ANIME), "Anime"), Tab(Screen.Categories, "Kategorien"), Tab(Screen.Watchlist, "Watchlist"),
    Tab(Screen.Search, "Suche"), Tab(Screen.Settings, "Einstellungen")
)

/** Tab root + pushed screens. Page models live here, so going back shows the page as it was left. */
class Navigator(private val onPlay: ((PlayTarget) -> Unit)? = null) {
    var tab by mutableStateOf(Screen.Home)
        private set
    val stack = mutableStateListOf<Screen>()
    val current: Screen get() = stack.lastOrNull() ?: tab
    val canGoBack: Boolean get() = stack.isNotEmpty() || tab != Screen.Home
    private val models = HashMap<String, Any>()
    /** TV: how the top bar gets into the page on screen. */
    var page: PageFocus? = null
    /** TV: the row that was focused when a page was left, so BACK lands on the same card. */
    private val focusTags = HashMap<String, String?>()
    /** Set by the shell: forgets the saved scroll state of a closed page. */
    var onClosed: (String) -> Unit = {}

    fun selectTab(s: Screen) { while (stack.isNotEmpty()) pop(); FocusMemory.tag = null; tab = s }
    fun push(s: Screen) {
        if (current == s) return
        focusTags[current.id] = FocusMemory.tag
        FocusMemory.tag = null
        FocusMemory.keepNavFocus = false
        stack.add(s)
    }
    fun replace(s: Screen) { if (stack.isNotEmpty()) pop(); push(s) }

    /** TV opens its own player activity, everything else a page. */
    fun play(t: PlayTarget) {
        if (onPlay != null) onPlay.invoke(t) else if (current is Screen.Player) replace(Screen.Player(t)) else push(Screen.Player(t))
    }

    private fun pop() {
        val s = stack.removeAt(stack.lastIndex)
        if (stack.none { it.id == s.id }) { models.remove(s.id); onClosed(s.id) }
        FocusMemory.tag = focusTags.remove(current.id)
    }

    fun back(): Boolean = when {
        stack.isNotEmpty() -> { pop(); true }
        tab != Screen.Home -> { tab = Screen.Home; true }
        else -> false
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> model(s: Screen, make: () -> T): T = models.getOrPut(s.id, make) as T
}

val LocalNav = staticCompositionLocalOf<Navigator> { error("Navigator not provided") }

/** A poster grid that pages through one TMDB filter. */
class BrowseModel(private val core: CineCore, private val scope: CoroutineScope, start: BrowseFilter) {
    var filter by mutableStateOf(start)
        private set
    var items by mutableStateOf<List<Media>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var page = 0
    private var total = 1
    private var job: Job? = null

    init { loadMore() }

    fun change(f: BrowseFilter) {
        if (f == filter) return
        job?.cancel()
        filter = f; page = 0; total = 1; loading = false
        items = emptyList()
        loadMore()
    }

    fun loadMore() {
        if (loading || page >= total) return
        loading = true; error = null
        job = scope.launch {
            core.repo.browse(filter, page + 1).onSuccess { (list, pages) ->
                page++
                total = pages.coerceAtMost(500)
                items = (items + list.filter { it.posterPath != null }).distinctBy { it.key }
            }.onFailure { error = it.diagnostic("CATALOG") }
            loading = false
        }
    }
}

class SearchModel(private val core: CineCore, private val scope: CoroutineScope) {
    var query by mutableStateOf("")
    var results by mutableStateOf<List<Media>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null

    fun search(q: String) {
        job?.cancel()
        val t = q.trim()
        if (t.length < 2) { results = emptyList(); error = null; loading = false; return }
        job = scope.launch {
            loading = true
            core.repo.search(t)
                .onSuccess { results = it; error = null }
                .onFailure { error = it.diagnostic("SEARCH") }
            loading = false
        }
    }
}

class PersonModel(core: CineCore, scope: CoroutineScope, id: Long) {
    var person by mutableStateOf<PersonDto?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    init { scope.launch { core.repo.person(id).onSuccess { person = it }.onFailure { error = it.diagnostic("DETAILS") } } }
}

class FranchiseModel(core: CineCore, scope: CoroutineScope, id: Long) {
    var franchise by mutableStateOf<CollectionDto?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    init { scope.launch { core.repo.collection(id).onSuccess { franchise = it }.onFailure { error = it.diagnostic("DETAILS") } } }
}

class DetailModel(private val core: CineCore, private val scope: CoroutineScope, initial: Media) {
    var media by mutableStateOf(initial)
        private set
    var meta by mutableStateOf<List<String>>(emptyList())
        private set
    var genres by mutableStateOf("")
        private set
    var seasons by mutableStateOf<List<SeasonInfo>>(emptyList())
        private set
    var season by mutableStateOf(1)
        private set
    var episodes by mutableStateOf<List<EpisodeDto>>(emptyList())
        private set
    var episodesLoading by mutableStateOf(false)
        private set
    var loading by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var makers by mutableStateOf<List<PersonRef>>(emptyList())
        private set
    var cast by mutableStateOf<List<PersonRef>>(emptyList())
        private set
    var similar by mutableStateOf<List<Media>>(emptyList())
        private set
    var franchise by mutableStateOf<CollectionDto?>(null)
        private set
    var trailer by mutableStateOf<String?>(null)
        private set
    /** AniList entry of the selected season; null for everything that is not anime. */
    var anime by mutableStateOf<AniIds?>(null)
        private set
    var animeMode by mutableStateOf(false)
    private var seasonJob: Job? = null

    init { load() }

    fun load() {
        loading = true; error = null
        // Everything Play will need runs alongside the page itself: sources, player, and the list of episodes.
        val resume = resumeTarget(core, media)
        core.router.warm(resume)
        if (media.type == "tv") scope.launch { core.repo.season(media.id, resume.season) }
        scope.launch {
            val m = media
            if (m.type == "movie") core.repo.movie(m.id).onSuccess { d ->
                media = d.toMedia()
                genres = d.genres.take(3).joinToString(", ") { it.name }
                meta = facts(d.runtime?.takeIf { it > 0 }?.let(::runtimeText), d.voteAverage)
                makers = d.credits.crew.filter { it.job == "Director" }.map { it.copy(job = "Regie") }.take(2)
                cast = d.credits.cast.distinctBy { it.id }.take(18)
                similar = d.recommendations.results.toMediaList("movie").take(20)
                trailer = d.videos.trailerUrl
                d.collection?.let { c -> franchise = core.repo.collection(c.id).getOrNull()?.takeIf { it.parts.size > 1 } }
            }.onFailure { error = it.diagnostic("DETAILS") }
            else core.repo.tv(m.id).onSuccess { d ->
                media = d.toMedia()
                genres = d.genres.take(3).joinToString(", ") { it.name }
                seasons = d.seasons.filter { it.seasonNumber > 0 && it.episodeCount > 0 }
                meta = facts(d.numberOfSeasons.takeIf { it > 0 }?.let { if (it == 1) "1 Staffel" else "$it Staffeln" }, d.voteAverage)
                makers = d.createdBy.map { it.copy(job = "Idee") }.take(2)
                cast = d.credits.cast.distinctBy { it.id }.take(18)
                similar = d.recommendations.results.toMediaList("tv").take(20)
                trailer = d.videos.trailerUrl
                val resume = core.library.progressByKey(media.key)?.season
                selectSeason(resume?.takeIf { s -> seasons.any { it.seasonNumber == s } } ?: seasons.firstOrNull()?.seasonNumber ?: 1)
            }.onFailure { error = it.diagnostic("DETAILS") }
            loading = false
        }
    }

    private fun facts(length: String?, rating: Double) = listOfNotNull(media.year.ifEmpty { null }, length, if (rating > 0) ratingText(rating) else null)

    fun selectSeason(n: Int) {
        season = n
        seasonJob?.cancel()
        episodesLoading = true
        seasonJob = scope.launch {
            val r = core.repo.season(media.id, n)
            episodes = r.getOrNull()?.episodes.orEmpty()
            r.exceptionOrNull()?.let { error = it.diagnostic("DETAILS") }
            episodesLoading = false
            if (media.isAnimeCandidate) anime = core.idMap.resolve(media.id, n, media.title)
        }
    }

    /** Corrects a wrong AniList match by hand; null goes back to the automatic one. */
    fun assignAnime(id: Long?) {
        core.idMap.setOverride(media.id, season, id)
        selectSeason(season)
    }

    /** Resume target (or a fresh start when [fromStart]). */
    fun target(fromStart: Boolean = false, season: Int? = null, episode: Int? = null): PlayTarget {
        val t = resumeTarget(core, media)
        val s = season ?: t.season
        val e = episode ?: t.episode
        val same = media.type != "tv" || (s == t.season && e == t.episode)
        val id = if (animeMode) anime?.anilist else null
        return PlayTarget(media, s, e, if (fromStart || !same) 0 else t.startSeconds, id)
    }
}

/** Continues a title where it was left, or starts it from the beginning. */
fun resumeTarget(core: CineCore, m: Media): PlayTarget {
    val p = core.library.progressByKey(m.key)
    return PlayTarget(m, p?.season ?: 1, p?.episode ?: 1, p?.positionSeconds ?: 0L)
}
