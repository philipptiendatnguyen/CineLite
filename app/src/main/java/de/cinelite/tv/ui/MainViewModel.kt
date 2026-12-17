package de.cinelite.tv.ui

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import de.cinelite.tv.AppContainer
import de.cinelite.core.Media
import de.cinelite.core.WatchProgress
import de.cinelite.core.runtimeText
import de.cinelite.core.toMedia
import de.cinelite.tv.player.PlayerActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import android.util.Log
import de.cinelite.core.diagnostic
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import de.cinelite.core.TmdbRepository

/** Hero spotlight content. [runtime]: null = not fetched yet, "" = fetched, nothing to show. */
@Immutable
data class Spot(val media: Media, val progress: WatchProgress? = null, val runtime: String? = null)

class MainViewModel(private val c: AppContainer) : ViewModel() {

    @Immutable
    data class MediaRow(val title: String, val items: List<Media>)
    @Immutable
    data class HomeState(
        val loading: Boolean = true,
        val error: String? = null,
        val hero: Media? = null,
        val rows: List<MediaRow> = emptyList()
    )
    @Immutable
    data class CatalogState(
        val items: List<Media> = emptyList(),
        val page: Int = 0,
        val totalPages: Int = 1,
        val loading: Boolean = false,
        val error: String? = null
    ) { val endReached: Boolean get() = items.isNotEmpty() && page >= totalPages }

    private val _home = MutableStateFlow(HomeState())
    val home: StateFlow<HomeState> = _home.asStateFlow()

    private val _movies = MutableStateFlow(CatalogState())
    val movies: StateFlow<CatalogState> = _movies.asStateFlow()
    private val _series = MutableStateFlow(CatalogState())
    val series: StateFlow<CatalogState> = _series.asStateFlow()
    private val _anime = MutableStateFlow(CatalogState())
    val anime: StateFlow<CatalogState> = _anime.asStateFlow()

    // Debounced focus preview: every poster focus lands in spotTarget; the hero updates 220 ms after
    // the D-Pad settles (collectLatest cancels stale detail fetches while the user keeps moving).
    private val spotTarget = MutableStateFlow<Spot?>(null)
    private val _spot = MutableStateFlow<Spot?>(null)
    val spot: StateFlow<Spot?> = _spot.asStateFlow()

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()
    private val _results = MutableStateFlow<List<Media>?>(null)
    val results: StateFlow<List<Media>?> = _results.asStateFlow()
    private val _searching = MutableStateFlow(false)
    val searching: StateFlow<Boolean> = _searching.asStateFlow()
    /** Search failure (network/HTTP/JSON) instead of a silent "no results". */
    private val _searchError = MutableStateFlow<String?>(null)
    val searchError: StateFlow<String?> = _searchError.asStateFlow()
    private var searchJob: Job? = null
    private var homeJob: Job? = null

    // WhileSubscribed + collectAsStateWithLifecycle: Room observers stop 5 s after ON_STOP.
    val watchlist: StateFlow<List<Media>> = c.library.watchlist
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val progress: StateFlow<List<WatchProgress>> = c.library.progress
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        // Keystore-backed key lookup stays off the main thread (no blocked first frame).
        viewModelScope.launch {
            val hasKey = withContext(Dispatchers.IO) { c.keys.get() != null }
            if (hasKey) refresh() else _home.value = HomeState(loading = false)
        }
        viewModelScope.launch {
            spotTarget.collectLatest { s ->
                if (s == null) return@collectLatest
                val cur = _spot.value
                if (cur == null || cur.media.key != s.media.key) {
                    delay(220)
                    _spot.value = s
                } else if (cur.progress != s.progress) {
                    _spot.value = cur.copy(progress = s.progress)
                }
                if (_spot.value?.runtime == null) enrich(s)?.let { e ->
                    if (_spot.value?.media?.key == e.media.key) _spot.value = e.copy(progress = _spot.value?.progress)
                }
            }
        }
    }

    /** Focus preview for the hero. [immediate]: no debounce (hero buttons, first composition). */
    fun preview(s: Spot, immediate: Boolean = false) {
        if (immediate && _spot.value?.media?.key != s.media.key) _spot.value = s
        spotTarget.value = s
    }

    /** Adds runtime / season count (and overview + year for continue-watching items) from cached details. */
    private suspend fun enrich(s: Spot): Spot? {
        val m = s.media
        val thin = m.overview.isBlank() || m.year.isEmpty()
        return if (m.type == "movie") {
            c.repo.movie(m.id).getOrNull()?.let { d ->
                s.copy(
                    media = if (thin) d.toMedia() else m,
                    runtime = d.runtime?.takeIf { it > 0 }?.let(::runtimeText) ?: ""
                )
            }
        } else {
            c.repo.tv(m.id).getOrNull()?.let { d ->
                s.copy(
                    media = if (thin) d.toMedia() else m,
                    runtime = when {
                        d.numberOfSeasons > 1 -> "${d.numberOfSeasons} Staffeln"
                        d.numberOfSeasons == 1 -> "1 Staffel"
                        else -> d.episodeRunTime.firstOrNull()?.let { "~$it min" } ?: ""
                    }
                )
            }
        }
    }

    /** New TMDB credential: drop every cached list and reload from scratch. */
    fun onKeyChanged() {
        _movies.value = CatalogState()
        _series.value = CatalogState()
        _anime.value = CatalogState()
        spotTarget.value = null
        _spot.value = null
        searchJob?.cancel()
        _query.value = ""
        _results.value = null
        _searching.value = false
        refresh()
    }

    fun refresh() {
        homeJob?.cancel()
        homeJob = viewModelScope.launch {
            // Rows already on screen stay visible while refreshing (no skeleton flash).
            _home.value = _home.value.copy(loading = _home.value.rows.isEmpty(), error = null)
            // Stale-while-revalidate: paint the last cached catalog (disk, no network) right away.
            val staleJob = if (_home.value.rows.isEmpty()) launch {
                val cached = buildRows(c.repo.stale)
                if (cached.rows.isNotEmpty() && _home.value.rows.isEmpty()) _home.value = cached.state
            } else null
            val rows = buildRows(c.repo).also { staleJob?.cancel() }.let { built ->
                _home.value = when {
                    built.rows.isNotEmpty() -> built.state
                    _home.value.rows.isNotEmpty() -> _home.value.copy(loading = false)
                    else -> HomeState(loading = false, error = built.error?.diagnostic("CATALOG") ?: "CATALOG · keine Einträge von TMDB erhalten.")
                }
                built.rows
            }
            if (rows.isNotEmpty()) {
                if (_movies.value.items.isEmpty()) loadMovies(false)
                if (_series.value.items.isEmpty()) loadSeries(false)
            }
        }
    }

    private class Built(val rows: List<MediaRow>, val state: HomeState, val error: Throwable?)

    /** All home rows fetched in parallel from [repo] (network+cache or cache-only). */
    private suspend fun buildRows(repo: TmdbRepository): Built {
        val rows = coroutineScope {
                val trends = async { repo.trending() }
                val pm = async { repo.popularMovies(1) }
                val ps = async { repo.popularSeries(1) }
                val action = async { repo.discover("28|878") }
                val comedy = async { repo.discover("35") }
                val anim = async { repo.discover("16") }
                val t = trends.await()
                val built = buildList {
                    t.getOrNull()?.takeIf { it.isNotEmpty() }?.let { add(MediaRow("Aktuelle Trends", it)) }
                    pm.await().getOrNull()?.first?.takeIf { it.isNotEmpty() }?.let { add(MediaRow("Beliebte Filme", it)) }
                    ps.await().getOrNull()?.first?.takeIf { it.isNotEmpty() }?.let { add(MediaRow("Top Serien", it)) }
                    action.await().getOrNull()?.takeIf { it.isNotEmpty() }?.let { add(MediaRow("Action & Sci-Fi", it)) }
                    comedy.await().getOrNull()?.takeIf { it.isNotEmpty() }?.let { add(MediaRow("Komödien", it)) }
                    anim.await().getOrNull()?.takeIf { it.isNotEmpty() }?.let { add(MediaRow("Animation", it)) }
                }
                // First failure is kept (logged + shown when nothing could be loaded) instead of being dropped.
                val error = listOf(t, pm.await(), ps.await(), action.await(), comedy.await(), anim.await())
                    .firstNotNullOfOrNull { it.exceptionOrNull() }
                error?.let { Log.w("CineLite", it.diagnostic("CATALOG")) }
                Built(built, HomeState(loading = false, hero = t.getOrNull()?.firstOrNull { it.backdropUrl != null }, rows = built), error)
            }
        return rows
    }

    fun loadMovies(more: Boolean) = loadCatalog(_movies, more) { p -> c.repo.popularMovies(p) }
    fun loadSeries(more: Boolean) = loadCatalog(_series, more) { p -> c.repo.popularSeries(p) }
    fun loadAnime(more: Boolean) = loadCatalog(_anime, more) { p -> c.repo.anime(p) }

    private fun loadCatalog(
        flow: MutableStateFlow<CatalogState>,
        more: Boolean,
        fetch: suspend (Int) -> Result<Pair<List<Media>, Int>>
    ) {
        val s = flow.value
        if (s.loading || (more && s.endReached)) return
        flow.value = s.copy(loading = true, error = null)
        viewModelScope.launch {
            val page = if (more) s.page + 1 else 1
            fetch(page)
                .onSuccess { (list, total) ->
                    flow.value = CatalogState(
                        items = if (more) (s.items + list).distinctBy { it.key } else list,
                        page = page, totalPages = total, loading = false
                    )
                }
                .onFailure {
                    Log.w("CineLite", it.diagnostic("CATALOG"))
                    flow.value = s.copy(loading = false, error = if (s.items.isEmpty() || !more) it.diagnostic("CATALOG") else null)
                }
        }
    }

    fun onQuery(q: String) {
        _query.value = q
        searchJob?.cancel()
        if (q.trim().length < 2) { _results.value = null; _searching.value = false; return }
        searchJob = viewModelScope.launch {
            _searching.value = true
            _searchError.value = null
            delay(300)
            c.repo.search(q.trim())
                .onSuccess { _results.value = it }
                .onFailure { _results.value = emptyList(); _searchError.value = it.diagnostic("SEARCH") }
            _searching.value = false
        }
    }

    fun toggleWatchlist(m: Media) {
        viewModelScope.launch {
            if (c.library.inWatchlistNow(m.key)) c.library.removeWatchlist(m.key) else c.library.upsertWatchlist(m)
        }
    }

    fun play(ctx: Context, m: Media) {
        viewModelScope.launch {
            val p = c.library.progressByKey(m.key)
            ctx.startActivity(
                PlayerActivity.newIntent(
                    ctx, m.type, m.id, m.title, m.posterPath, m.backdropPath,
                    season = p?.season ?: 1, episode = p?.episode ?: 1,
                    startSeconds = p?.positionSeconds ?: 0L, anilistId = null
                )
            )
        }
    }

    fun playProgress(ctx: Context, p: WatchProgress) {
        ctx.startActivity(
            PlayerActivity.newIntent(
                ctx, p.type, p.tmdbId, p.title, p.posterPath, p.backdropPath,
                season = p.season ?: 1, episode = p.episode ?: 1,
                startSeconds = p.positionSeconds, anilistId = null
            )
        )
    }

    companion object {
        fun factory(c: AppContainer) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = MainViewModel(c) as T
        }
    }
}
