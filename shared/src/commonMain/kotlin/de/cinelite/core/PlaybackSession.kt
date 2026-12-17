package de.cinelite.core

import kotlin.concurrent.Volatile

/**
 * Platform-neutral playback bookkeeping shared by every player (TV activity, phone, iOS, desktop):
 * embed URL, resume persistence (throttled), finished-movie handling and "next episode" logic.
 * Thread-safe for single-writer bridge callbacks.
 */
class PlaybackSession(private val core: CineCore, initial: PlayTarget) {
    @Volatile var target: PlayTarget = initial
        private set
    @Volatile var season: Int = initial.season
        private set
    @Volatile var episode: Int = initial.episode
        private set
    @Volatile var position: Long = initial.startSeconds
        private set
    @Volatile var duration: Long = 0
        private set
    @Volatile private var lastWrite = 0L

    /** Episodes per season (tv) for "next episode"; filled by [loadEpisodeCounts]. */
    @Volatile private var seasonCounts: Map<Int, Int> = emptyMap()
    @Volatile private var animeCount: Int? = null

    val label: String
        get() = when {
            target.anilistId != null -> "Episode $episode"
            target.media.type == "tv" -> "Staffel $season · Episode $episode"
            else -> "Film"
        }

    /** Null when no embed provider is configured yet. */
    fun url(): String? {
        val base = core.embedBase() ?: return null
        return Embed.url(base, target.copy(season = season, episode = episode), core.embedOptions(target.startSeconds))
    }

    fun lockHost(): String? = core.embedBase()?.let { Embed.lockHost(it) }

    suspend fun loadEpisodeCounts() {
        val t = target
        when {
            t.anilistId != null -> animeCount = core.aniList.episodeCount(t.anilistId)
            t.media.type == "tv" -> core.repo.tv(t.media.id).getOrNull()?.let { d ->
                seasonCounts = d.seasons.filter { it.seasonNumber > 0 && it.episodeCount > 0 }
                    .associate { it.seasonNumber to it.episodeCount }
            }
        }
    }

    /** Next (season, episode) after the one playing, or null (movie / last episode / unknown). */
    fun nextEpisode(): Pair<Int, Int>? {
        val s = season
        val e = episode
        return when {
            target.anilistId != null -> animeCount?.takeIf { e < it }?.let { s to e + 1 }
            target.media.type != "tv" -> null
            else -> {
                val count = seasonCounts[s] ?: return null
                if (e < count) s to e + 1 else seasonCounts.keys.filter { it > s }.minOrNull()?.let { it to 1 }
            }
        }
    }

    /** Switches to the next episode (persisting the current one first); returns the new URL. */
    fun advance(): String? {
        val (s, e) = nextEpisode() ?: return null
        persist()
        season = s; episode = e
        position = 0; duration = 0
        target = target.copy(season = s, episode = e, startSeconds = 0)
        return url()
    }

    /** Feeds a bridge payload; returns the parsed update (for HUD sync) or null if irrelevant. */
    fun onBridgeMessage(payload: String): PlayerUpdate? {
        val u = PlayerEvents.parse(payload, target.media.id) ?: return null
        if (target.isEpisodic) {
            u.season?.let { season = it }
            u.episode?.let { episode = it }
        }
        position = u.currentTime.toLong()
        if (u.duration > 0) duration = u.duration.toLong()
        val now = nowMillis()
        if (position > 3 && (u.terminal || now - lastWrite > 5_000)) {
            lastWrite = now
            persist()
        }
        return u
    }

    /** Saves resume state; a movie past 95 % moves from "continue watching" to history. */
    fun persist() {
        val pos = position
        val dur = duration
        if (pos <= 3) return
        val m = target.media
        val tv = target.isEpisodic
        if (!tv && dur > 0 && pos >= dur * 95 / 100) {
            core.library.markFinished(m, null, null)
            return
        }
        core.library.saveProgress(m, if (tv) season else null, if (tv) episode else null, pos, dur)
    }
}
