package de.cinelite.core

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@Immutable
data class NewEpisode(val media: Media, val season: Int, val episode: Int, val name: String)

/** Finds episodes that aired recently for the shows this profile follows. */
class EpisodeTracker(private val core: CineCore) {
    private val _fresh = MutableStateFlow<Map<String, NewEpisode>>(emptyMap())
    /** mediaKey -> newest unwatched episode; drives the "Neue Folge verfügbar" badge. */
    val fresh: StateFlow<Map<String, NewEpisode>> = _fresh.asStateFlow()
    private var lastCheck = 0L

    private fun followed(): List<Media> {
        val l = core.library
        return (l.progressNow().map { it.toMedia() } + l.watchlistNow() + l.historyNow().map { it.media })
            .filter { it.type == "tv" }.distinctBy { it.key }.take(40)
    }

    /** Another profile follows other shows. */
    fun clear() { _fresh.value = emptyMap(); lastCheck = 0 }

    /** Returns only episodes that were not announced before, so nobody is notified twice. */
    suspend fun check(force: Boolean = false): List<NewEpisode> {
        val now = nowMillis()
        if (!force && now - lastCheck < 6 * 3600_000L || core.tmdbKey() == null) return emptyList()
        lastCheck = now
        val me = core.library.active.value
        val seen = core.library.seenNow()
        val found = followed().mapNotNull { m ->
            val d = core.repo.tv(m.id).getOrNull() ?: return@mapNotNull null
            pick(m, d.lastEpisode, seen, core.library.progressByKey(m.key), now)
        }
        if (core.library.active.value != me) return emptyList()
        _fresh.value = found.associateBy { it.media.key }
        val known = core.settings.value.notified
        val news = found.filter { known[it.media.key] != "${it.season}:${it.episode}" }
        if (news.isNotEmpty()) core.settings.update { c -> c.copy(notified = c.notified + news.associate { it.media.key to "${it.season}:${it.episode}" }) }
        return news
    }

    companion object {
        private const val WINDOW_DAYS = 21

        fun pick(m: Media, last: EpisodeDto?, seen: Set<String>, progress: WatchProgress?, now: Long): NewEpisode? {
            val e = last ?: return null
            val aired = e.airDate?.takeIf { it.isNotBlank() } ?: return null
            if (aired > isoDate(now) || aired < isoDate(now - WINDOW_DAYS * 86_400_000L)) return null
            if (seenKey(m, e.seasonNumber, e.episodeNumber) in seen) return null
            val started = progress != null && progress.positionSeconds > 60 && progress.season == e.seasonNumber && progress.episode == e.episodeNumber
            return if (started) null else NewEpisode(m, e.seasonNumber, e.episodeNumber, e.name)
        }
    }
}
