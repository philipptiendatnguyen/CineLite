package de.cinelite.tv.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import de.cinelite.tv.AppContainer
import de.cinelite.core.EpisodeDto
import de.cinelite.core.Media
import de.cinelite.core.SeasonInfo
import de.cinelite.core.WatchProgress
import de.cinelite.core.ratingText
import de.cinelite.core.runtimeText
import de.cinelite.core.toMedia
import de.cinelite.core.yearOf
import de.cinelite.tv.player.PlayerActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import de.cinelite.core.diagnostic

class DetailViewModel(private val c: AppContainer, val type: String, val id: Long) : ViewModel() {

    sealed interface State {
        data object Loading : State
        data class Error(val msg: String) : State
        @androidx.compose.runtime.Immutable
        data class Ready(
            val media: Media,
            val overview: String,
            val pills: List<String>,
            val seasons: List<SeasonInfo>,
            val animeEligible: Boolean
        ) : State
    }

    val key = "$type:$id"

    private val _state = MutableStateFlow<State>(State.Loading)
    val state: StateFlow<State> = _state.asStateFlow()
    private val _season = MutableStateFlow(1)
    val season: StateFlow<Int> = _season.asStateFlow()
    private val _episodes = MutableStateFlow<List<EpisodeDto>>(emptyList())
    val episodes: StateFlow<List<EpisodeDto>> = _episodes.asStateFlow()
    private val _episodesLoading = MutableStateFlow(false)
    val episodesLoading: StateFlow<Boolean> = _episodesLoading.asStateFlow()
    private val _episodesError = MutableStateFlow(false)
    val episodesError: StateFlow<Boolean> = _episodesError.asStateFlow()
    private val _progress = MutableStateFlow<WatchProgress?>(null)
    val progress: StateFlow<WatchProgress?> = _progress.asStateFlow()
    private val _anilistId = MutableStateFlow<Long?>(null)
    val anilistId: StateFlow<Long?> = _anilistId.asStateFlow()

    val watchlisted: StateFlow<Boolean> = c.library.inWatchlist(key)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private val seasonCache = mutableMapOf<Int, List<EpisodeDto>>()
    private var seasonJob: Job? = null

    init { load() }

    fun load() {
        viewModelScope.launch {
            _state.value = State.Loading
            _progress.value = runCatching { c.library.progressByKey(key) }.getOrNull()
            if (type == "movie") {
                c.repo.movie(id)
                    .onSuccess { d ->
                        val pills = buildList {
                            yearOf(d.releaseDate)?.let { add(it) }
                            d.runtime?.takeIf { it > 0 }?.let { add(runtimeText(it)) }
                            if (d.voteAverage > 0) add("★ " + ratingText(d.voteAverage))
                            addAll(d.genres.take(3).map { it.name })
                        }
                        _state.value = State.Ready(d.toMedia(), d.overview, pills, emptyList(), false)
                    }
                    .onFailure { _state.value = State.Error(it.diagnostic("DETAILS")) }
            } else {
                c.repo.tv(id)
                    .onSuccess { d ->
                        val pills = buildList {
                            yearOf(d.firstAirDate)?.let { add(it) }
                            if (d.numberOfSeasons > 0) add(if (d.numberOfSeasons == 1) "1 Staffel" else "${d.numberOfSeasons} Staffeln")
                            d.episodeRunTime.firstOrNull()?.let { add("~$it min/Episode") }
                            if (d.voteAverage > 0) add("★ " + ratingText(d.voteAverage))
                            addAll(d.genres.take(3).map { it.name })
                        }
                        val seasons = d.seasons.filter { it.seasonNumber > 0 }.distinctBy { it.seasonNumber }
                        val eligible = d.originalLanguage == "ja" && d.genres.any { it.id == 16 }
                        _state.value = State.Ready(d.toMedia(), d.overview, pills, seasons, eligible)
                        val want = _progress.value?.season
                        selectSeason(
                            seasons.firstOrNull { it.seasonNumber == want }?.seasonNumber
                                ?: seasons.firstOrNull()?.seasonNumber ?: 1
                        )
                        if (eligible) launch { _anilistId.value = c.aniList.findAnimeId(d.name) }
                    }
                    .onFailure { _state.value = State.Error(it.diagnostic("DETAILS")) }
            }
        }
    }

    fun refreshProgress() {
        viewModelScope.launch { _progress.value = runCatching { c.library.progressByKey(key) }.getOrNull() }
    }

    fun selectSeason(n: Int) {
        _season.value = n
        _episodesError.value = false
        seasonCache[n]?.let { _episodes.value = it; return }
        _episodes.value = emptyList()
        seasonJob?.cancel()
        seasonJob = viewModelScope.launch {
            _episodesLoading.value = true
            c.repo.season(id, n)
                .onSuccess {
                    seasonCache[n] = it.episodes
                    if (_season.value == n) _episodes.value = it.episodes
                }
                .onFailure { if (_season.value == n) { _episodes.value = emptyList(); _episodesError.value = true } }
            _episodesLoading.value = false
        }
    }

    fun toggleWatchlist() {
        val m = (_state.value as? State.Ready)?.media ?: return
        viewModelScope.launch {
            if (c.library.inWatchlistNow(key)) c.library.removeWatchlist(key) else c.library.upsertWatchlist(m)
        }
    }

    /**
     * [fromStart]: restart (movie from 0, series: the last-watched episode from 0).
     * [episode]: explicit episode of the currently selected season.
     */
    fun play(ctx: Context, fromStart: Boolean = false, episode: Int? = null, anime: Boolean = false) {
        viewModelScope.launch {
            val m = (_state.value as? State.Ready)?.media ?: return@launch
            val p = runCatching { c.library.progressByKey(key) }.getOrNull()
            val tv = type == "tv"
            val s = when {
                !tv -> 1
                episode != null -> _season.value
                else -> p?.season ?: _season.value
            }
            val e = episode ?: p?.episode ?: 1
            val sameAsProgress = p != null && (!tv || (p.season == s && p.episode == e))
            val start = if (fromStart || !sameAsProgress) 0L else p?.positionSeconds ?: 0L
            ctx.startActivity(
                PlayerActivity.newIntent(
                    ctx, type, id, m.title, m.posterPath, m.backdropPath,
                    season = s, episode = e, startSeconds = start,
                    anilistId = if (anime) _anilistId.value else null
                )
            )
        }
    }

    fun removeFromContinue() {
        viewModelScope.launch { c.library.deleteProgress(key); _progress.value = null }
    }

    companion object {
        fun factory(c: AppContainer, type: String, id: Long) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = DetailViewModel(c, type, id) as T
        }
    }
}
