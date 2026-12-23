package de.cinelite.core

import kotlin.concurrent.Volatile
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Platform-neutral playback bookkeeping shared by every player (TV activity, phone, iOS, desktop):
 * source routing and failover, resume persistence (throttled), watched marks, skip times and
 * "next episode" logic. Thread-safe for single-writer bridge callbacks.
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
    @Volatile var route: Route? = null
        private set(r) { if (r?.url != field?.url) since = TimeSource.Monotonic.markNow(); field = r; event = RUNS }
    /** Last change of source or episode. A web page that was there before reports what was left, not what comes. */
    @Volatile private var since: TimeMark = TimeSource.Monotonic.markNow()
    /** The last word on whether the film runs; it holds for all messages that only tell the position. */
    @Volatile private var event = RUNS
    @Volatile private var lastWrite = 0L
    @Volatile private var segments: List<SkipSegment> = emptyList()
    /** Episode already counted as watched: its closing credits must not overwrite the resume entry again. */
    @Volatile private var finished: Pair<Int, Int>? = null
    /** Episode whose fixed jump was used: offering it again would skip into the story. */
    @Volatile private var jumped: Pair<Int, Int>? = null
    /** When and where the episode before was left: native players tell no age, they are known by their position until the next one has taken over. */
    @Volatile private var left: Pair<Long, Long>? = null
    private val failed = HashSet<String>()
    /** Source the viewer chose, and the one already noted as playing this title. */
    @Volatile private var picked: String? = null
    @Volatile private var noted: String? = null

    /** The series for "next episode"; filled by [loadMeta]. */
    @Volatile private var show: TvDetailDto? = null
    @Volatile private var animeCount: Int? = null
    @Volatile private var anime = initial.anilistId != null

    val label: String get() = if (target.isEpisodic) name(season, episode) else "Film"

    /** The same for the episode that comes next, null when there is none. */
    val nextLabel: String? get() = nextEpisode()?.let { (s, e) -> name(s, e) }

    private fun name(s: Int, e: Int) = if (target.anilistId != null) "Episode $e" else "Staffel $s · Episode $e"

    private fun here() = target.copy(season = season, episode = episode)

    /** Picks a source for the current title/episode. Null when no source is configured or none works. */
    suspend fun open(): Route? = core.router.pick(here(), failed).also { route = it }

    /** The route that needs no check, so playback starts without any delay. */
    fun openNow(): Route? = core.router.immediate(here(), failed)?.also { route = it }

    val canFailover: Boolean get() = core.router.enabled().any { it.id !in failed && it.id != route?.source?.id }

    /** Gives up on the current source and continues on the next one at the same position. */
    suspend fun failover(reason: String): Route? {
        route?.source?.id?.let { failed += it; core.router.markDown(it, reason, here()) }
        target = target.copy(startSeconds = position)
        return openNow() ?: open()
    }

    /** Goes on with the source [id] at the same position, even if it failed before. Null: it does not have the title, nothing changes. */
    suspend fun switchTo(id: String): Route? {
        persist()
        return core.router.use(id, here().copy(startSeconds = position))?.also {
            failed -= id
            picked = id
            target = target.copy(startSeconds = position)
            route = it
        }
    }

    fun lockHost(): String? = route?.takeIf { !it.native }?.source?.url?.let { Embed.lockHost(it) }

    suspend fun loadMeta() {
        val t = target
        when {
            t.anilistId != null -> animeCount = core.aniList.episodeCount(t.anilistId)
            t.media.type == "tv" -> core.repo.tv(t.media.id).getOrNull()?.let { d ->
                show = d
                anime = d.toMedia().isAnimeCandidate
            }
        }
        loadSkipTimes()
    }

    private suspend fun loadSkipTimes() {
        segments = emptyList()
        val t = target
        if (t.media.type != "tv" || !core.settings.value.skipIntro) return
        val s = season
        val e = episode
        // Community times exist for anime only; everything else uses the manual jump.
        if (!anime) return
        val mal = core.idMap.resolve(t.media.id, s, t.media.title)?.mal ?: return
        val found = SkipTimes.fetch(core.http, mal, e)
        if (season == s && episode == e) segments = found
    }

    /** Skip and "next episode" offers for the current position. */
    fun offer(ended: Boolean): Offer = PlaybackAssist.offer(
        position, duration, target.isEpisodic, nextEpisode() != null, segments,
        core.settings.value.let { if (it.skipIntro && jumped != season to episode) it.manualSkipSeconds else 0 }, ended
    )

    /** Call when the skip offer was taken. */
    fun onSkipped() { if (segments.none { it.intro }) jumped = season to episode }

    /** Next (season, episode) after the one playing, or null (movie / last episode / unknown). */
    fun nextEpisode(): Pair<Int, Int>? {
        val s = season
        val e = episode
        return when {
            target.anilistId != null -> animeCount?.takeIf { e < it }?.let { s to e + 1 }
            else -> show?.after(s, e)
        }
    }

    /** Switches to the next episode (persisting the current one first); the caller then opens it. */
    fun advance(): Boolean {
        val (s, e) = nextEpisode() ?: return false
        persist()
        jump(s, e, 0)
        return true
    }

    /** Follows a watch party or a manual choice to another episode. */
    fun jump(s: Int, e: Int, start: Long) {
        val other = s != season || e != episode
        if (other) since = TimeSource.Monotonic.markNow()
        // In its first seconds an episode cannot be told from the next one, and there it does no harm.
        left = if (other && position > 30) nowMillis() to position else null
        season = s; episode = e
        position = start; duration = 0
        segments = emptyList()
        target = target.copy(season = s, episode = e, startSeconds = start)
    }

    suspend fun onEpisodeChanged() = loadSkipTimes()

    /** Feeds a bridge payload; returns the update, always with a state (for HUD sync), or null if irrelevant. */
    fun onBridgeMessage(payload: String): PlayerUpdate? {
        val u = PlayerEvents.parse(payload, target.media.id) ?: return null
        val old = if (u.age != null) u.age > since.elapsedNow().inWholeMilliseconds
            else left?.let { (at, pos) -> u.currentTime.toLong() in pos - 2..pos + 2 + (nowMillis() - at) / 1000 } == true
        if (old) return null
        left = null
        val before = season to episode
        if (target.isEpisodic) {
            u.season?.let { season = it }
            u.episode?.let { episode = it }
        }
        if (u.paused != null) event = u.event else if (before != season to episode) event = RUNS
        position = u.currentTime.toLong()
        if (u.duration > 0) duration = u.duration.toLong()
        if (position > 3) route?.source?.id?.takeIf { it != noted }?.let { noted = it; core.rememberSource(target.media.key, it, it == picked) }
        val now = nowMillis()
        if (u.ended) finish()
        else if (position > 3 && (u.terminal || now - lastWrite > 5_000)) {
            lastWrite = now
            persist()
        }
        return u.copy(event = event)
    }

    private fun finish() {
        val now = season to episode
        if (finished == now) return
        finished = now
        val tv = target.isEpisodic
        core.library.markFinished(target.media, if (tv) season else null, if (tv) episode else null, if (tv) nextEpisode() else null)
    }

    /** Saves the resume position; from [WATCHED] on the title or episode counts as watched. */
    fun persist() {
        val pos = position
        val dur = duration
        if (pos <= 3) return
        val tv = target.isEpisodic
        if (dur > 0 && pos >= dur * WATCHED) { finish(); return }
        if (finished == season to episode) {
            // Only a real rewind turns a finished episode back into one that is being watched.
            if (dur <= 0 || pos >= dur * 0.8) return
            finished = null
        }
        core.library.saveProgress(target.media, if (tv) season else null, if (tv) episode else null, pos, dur)
    }

    companion object {
        const val WATCHED = 0.9
        private const val RUNS = "playing"
    }
}
