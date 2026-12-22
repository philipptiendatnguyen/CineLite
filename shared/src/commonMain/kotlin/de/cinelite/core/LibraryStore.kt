package de.cinelite.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Something the user did on this device that linked services (Trakt, AniList) should hear about. */
sealed interface LibraryEvent {
    val profile: String
    data class Watchlist(override val profile: String, val media: Media, val added: Boolean) : LibraryEvent
    data class Seen(override val profile: String, val media: Media, val season: Int?, val episode: Int?) : LibraryEvent
}

/**
 * Offline-first library (profiles, watchlists, history, resume progress, synced prefs) persisted as one
 * [SyncDoc] JSON file. All mutations are lock-free state updates; disk writes are coalesced.
 * Every list below belongs to the [active] profile.
 */
class LibraryStore(dir: String, private val scope: CoroutineScope, startProfile: String = Profiles.MAIN) {
    private val file = JsonFile(dir, "library.json")
    private val _doc = MutableStateFlow(load())
    val doc: StateFlow<SyncDoc> = _doc.asStateFlow()

    private val _active = MutableStateFlow(startProfile)
    val active: StateFlow<String> = _active.asStateFlow()

    val snapshots = SnapshotStore("$dir/snapshots")

    private val _localEdits = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Emits after every local (user/player) edit; drives the debounced auto-sync. */
    val localEdits: SharedFlow<Unit> = _localEdits.asSharedFlow()

    // Grows as needed; a whole season marked at once must fit.
    private val _events = MutableSharedFlow<LibraryEvent>(extraBufferCapacity = 2_000, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<LibraryEvent> = _events.asSharedFlow()

    private val dirty = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            for (u in dirty) {
                delay(400)
                flush()
                snapshots.take(_doc.value, SnapshotStore.AUTO)
            }
        }
    }

    private fun load(): SyncDoc {
        val text = file.read() ?: return SyncDoc()
        return runCatching { SyncMerge.decode(text) }.getOrElse { file.quarantine(); SyncDoc() }
    }

    fun flush() {
        runCatching { file.write(SyncMerge.encode(_doc.value)) }
    }

    private fun edit(block: (SyncDoc) -> SyncDoc) {
        _doc.update { d -> block(d).let { it.copy(updatedAt = maxOf(it.updatedAt, SyncMerge.latest(it))) } }
        dirty.trySend(Unit)
        _localEdits.tryEmit(Unit)
    }

    /** Applies a remote/merged document (LWW again, so concurrent local edits are never lost). */
    fun mergeIn(other: SyncDoc) {
        _doc.update { SyncMerge.merge(it, other) }
        dirty.trySend(Unit)
    }

    /** Monotonic stamp: two edits in the same millisecond still order correctly. */
    private var lastStamp = 0L
    private fun stamp(): Long {
        val n = nowMillis()
        lastStamp = if (n > lastStamp) n else lastStamp + 1
        return lastStamp
    }

    fun restore(snap: SyncDoc) {
        snapshots.take(_doc.value, SnapshotStore.RESTORE)
        edit { SyncMerge.restore(it, snap, stamp()) }
    }

    // ---- Profiles -----------------------------------------------------------------------------

    private class Sections(
        val watchlist: Map<String, WatchlistEntry>,
        val history: Map<String, HistoryEntry>,
        val progress: Map<String, ProgressEntry>
    )

    private fun SyncDoc.of(pid: String) =
        if (pid == Profiles.MAIN) Sections(watchlist, history, progress) else Sections(pWatchlist, pHistory, pProgress)

    private fun slot(pid: String, key: String) = if (pid == Profiles.MAIN) key else "$pid/$key"

    private fun SyncDoc.putWatchlist(pid: String, key: String, e: WatchlistEntry) =
        if (pid == Profiles.MAIN) copy(watchlist = watchlist + (key to e)) else copy(pWatchlist = pWatchlist + (slot(pid, key) to e))

    private fun SyncDoc.putHistory(pid: String, key: String, e: HistoryEntry) =
        if (pid == Profiles.MAIN) copy(history = history + (key to e)) else copy(pHistory = pHistory + (slot(pid, key) to e))

    private fun SyncDoc.putProgress(pid: String, key: String, e: ProgressEntry) =
        if (pid == Profiles.MAIN) copy(progress = progress + (key to e)) else copy(pProgress = pProgress + (slot(pid, key) to e))

    private fun <T : Stamped> Map<String, T>.live(pid: String): List<T> =
        entries.filter { (k, v) -> !v.deleted && (pid == Profiles.MAIN || k.startsWith("$pid/")) }.map { it.value }

    private fun <T> scoped(pick: (SyncDoc, String) -> T): Flow<T> = combine(doc, _active, pick).distinctUntilChanged()

    val profiles: Flow<List<Profile>> = doc.map { Profiles.list(it) }.distinctUntilChanged()
    val activeProfile: Flow<Profile> = scoped { d, p -> activeOf(d, p) }
    fun activeProfileNow(): Profile = activeOf(_doc.value, _active.value)

    private fun activeOf(d: SyncDoc, pid: String): Profile = Profiles.list(d).let { l -> l.firstOrNull { it.id == pid } ?: l.first() }

    fun selectProfile(id: String) { _active.value = id }

    /** [pin]: null keeps the current PIN, "" removes it, anything else sets it. */
    fun saveProfile(id: String, name: String, avatar: Int, accent: String?, pin: String?) {
        val t = stamp()
        edit { d ->
            val old = d.profiles[id]?.pin
            val hash = when { pin == null -> old; pin.isEmpty() -> null; else -> Profiles.hashPin(id, pin) }
            d.copy(profiles = d.profiles + (id to ProfileEntry(name.trim(), avatar, accent, hash, t)))
        }
    }

    /** Removes the profile and everything on its shelves (a snapshot is taken first). */
    fun deleteProfile(id: String) {
        if (id == Profiles.MAIN) return
        snapshots.take(_doc.value, SnapshotStore.DELETE)
        val t = stamp()
        val mine: (Map.Entry<String, Stamped>) -> Boolean = { it.key.startsWith("$id/") && !it.value.deleted }
        edit { d ->
            val p = Profiles.list(d).firstOrNull { it.id == id }
            d.copy(
                profiles = d.profiles + (id to ProfileEntry(p?.name.orEmpty(), p?.avatar ?: 0, updatedAt = t, deleted = true)),
                pWatchlist = d.pWatchlist + d.pWatchlist.filter(mine).mapValues { it.value.copy(updatedAt = t, deleted = true) },
                pHistory = d.pHistory + d.pHistory.filter(mine).mapValues { it.value.copy(updatedAt = t, deleted = true) },
                pProgress = d.pProgress + d.pProgress.filter(mine).mapValues { it.value.copy(updatedAt = t, deleted = true) },
                seen = d.seen + d.seen.filter(mine).mapValues { it.value.copy(updatedAt = t, deleted = true) },
                ratings = d.ratings + d.ratings.filter(mine).mapValues { it.value.copy(updatedAt = t, deleted = true) }
            )
        }
        if (_active.value == id) _active.value = Profiles.MAIN
    }

    // ---- Watchlist ----------------------------------------------------------------------------

    private fun watchlistOf(d: SyncDoc, pid: String): List<Media> =
        d.of(pid).watchlist.live(pid).sortedByDescending { it.addedAt }.map { it.media }

    val watchlist: Flow<List<Media>> = scoped(::watchlistOf)
    fun watchlistNow(pid: String = _active.value): List<Media> = watchlistOf(_doc.value, pid)

    fun inWatchlist(key: String): Flow<Boolean> = scoped { d, p -> d.of(p).watchlist[slot(p, key)]?.deleted == false }
    fun inWatchlistNow(key: String): Boolean = _active.value.let { p -> _doc.value.of(p).watchlist[slot(p, key)]?.deleted == false }

    fun upsertWatchlist(m: Media, pid: String = _active.value) {
        val t = stamp()
        edit { it.putWatchlist(pid, m.key, WatchlistEntry(m.slim(), t, t)) }
        _events.tryEmit(LibraryEvent.Watchlist(pid, m, true))
    }

    fun removeWatchlist(key: String) {
        val pid = _active.value
        val cur = _doc.value.of(pid).watchlist[slot(pid, key)] ?: return
        val t = stamp()
        edit { it.putWatchlist(pid, key, cur.copy(updatedAt = t, deleted = true)) }
        _events.tryEmit(LibraryEvent.Watchlist(pid, cur.media, false))
    }

    fun watchlistEntry(key: String): WatchlistEntry? = _active.value.let { p -> _doc.value.of(p).watchlist[slot(p, key)]?.takeIf { !it.deleted } }

    /** Takes a removal back: the title returns to its old place in the list. */
    fun restoreWatchlist(old: WatchlistEntry) {
        val pid = _active.value
        edit { it.putWatchlist(pid, old.media.key, old.copy(updatedAt = stamp(), deleted = false)) }
        _events.tryEmit(LibraryEvent.Watchlist(pid, old.media, true))
    }

    /** Returns the new state (true = now in the watchlist). */
    fun toggleWatchlist(m: Media): Boolean =
        if (inWatchlistNow(m.key)) { removeWatchlist(m.key); false } else { upsertWatchlist(m); true }

    // ---- Resume progress + history ------------------------------------------------------------

    private fun progressOf(d: SyncDoc, pid: String): List<WatchProgress> =
        d.of(pid).progress.live(pid).sortedByDescending { it.updatedAt }.map { it.toUi() }

    val progress: Flow<List<WatchProgress>> = scoped(::progressOf)
    fun progressNow(): List<WatchProgress> = progressOf(_doc.value, _active.value)

    private fun historyOf(d: SyncDoc, pid: String): List<HistoryEntry> = d.of(pid).history.live(pid).sortedByDescending { it.watchedAt }

    val history: Flow<List<HistoryEntry>> = scoped(::historyOf)
    fun historyNow(): List<HistoryEntry> = historyOf(_doc.value, _active.value)

    fun progressByKey(key: String): WatchProgress? =
        _active.value.let { p -> _doc.value.of(p).progress[slot(p, key)]?.takeIf { !it.deleted }?.toUi() }

    fun saveProgress(media: Media, season: Int?, episode: Int?, position: Long, duration: Long) {
        val pid = _active.value
        val t = stamp()
        val m = media.slim()
        edit { d ->
            d.putProgress(pid, m.key, ProgressEntry(m, season, episode, position.toDouble(), duration.toDouble(), t))
                .putHistory(pid, m.key, HistoryEntry(m, season, episode, t, t))
        }
    }

    fun deleteProgress(key: String) = hideProgress(key, true)

    /** Takes a removal back. What was watched, and when, is not touched. */
    fun restoreProgress(key: String) = hideProgress(key, false)

    private fun hideProgress(key: String, gone: Boolean) {
        val pid = _active.value
        val cur = _doc.value.of(pid).progress[slot(pid, key)] ?: return
        val t = stamp()
        edit { it.putProgress(pid, key, cur.copy(updatedAt = t, deleted = gone)) }
    }

    fun removeHistory(key: String) {
        val pid = _active.value
        val cur = _doc.value.of(pid).history[slot(pid, key)] ?: return
        val t = stamp()
        edit { it.putHistory(pid, key, cur.copy(updatedAt = t, deleted = true)) }
    }

    // ---- Watched marks and ratings ------------------------------------------------------------

    /** `movie:603` / `tv:1399:1:5` of everything the active profile has finished. */
    val seen: Flow<Set<String>> = scoped { d, p -> seenOf(d, p) }
    fun seenNow(): Set<String> = seenOf(_doc.value, _active.value)

    fun seenOfProfile(pid: String): Set<String> = seenOf(_doc.value, pid)

    private fun seenOf(d: SyncDoc, pid: String): Set<String> =
        d.seen.entries.filter { !it.value.deleted && it.key.startsWith("$pid/") }.mapTo(HashSet()) { it.key.substringAfter('/') }

    /**
     * Finished: marks the movie/episode as watched. "Weiterschauen" then points to [next], or drops the title.
     */
    fun markFinished(media: Media, season: Int?, episode: Int?, next: Pair<Int, Int>? = null) {
        val pid = _active.value
        val t = stamp()
        val m = media.slim()
        edit { d ->
            val cur = d.of(pid).progress[slot(pid, m.key)]
            val base = when {
                next != null -> d.putProgress(pid, m.key, ProgressEntry(m, next.first, next.second, 0.0, 0.0, t))
                cur != null -> d.putProgress(pid, m.key, cur.copy(updatedAt = t, deleted = true))
                else -> d
            }
            base.putHistory(pid, m.key, HistoryEntry(m, season, episode, t, t))
                .let { it.copy(seen = it.seen + ("$pid/${seenKey(m, season, episode)}" to SeenEntry(t, t))) }
        }
        _events.tryEmit(LibraryEvent.Seen(pid, media, season, episode))
    }

    /** A film marked by hand, or the mark taken back. */
    fun setSeen(film: Media, on: Boolean) = mark(film, null, listOf(null), on, null)

    /** The same for [episodes] of a series: "Weiterschauen" then shows the first one that is left. */
    fun setSeen(show: TvDetailDto, season: Int, episodes: List<Int>, on: Boolean) {
        val m = show.toMedia()
        val keys = episodes.mapTo(HashSet()) { seenKey(m, season, it) }
        val seen = if (on) seenNow() + keys else seenNow() - keys
        mark(m, season, episodes, on, if (on) show.after(season, episodes.max(), seen) else (season to episodes.min()).takeIf { seen.any { it.startsWith(m.key + ":") } })
    }

    /** One edit for all; only episodes that change are passed on to linked services. An episode that was started and is not among them stays open. */
    private fun mark(media: Media, season: Int?, episodes: List<Int?>, on: Boolean, next: Pair<Int, Int>?) {
        val pid = _active.value
        val t = stamp()
        val before = seenNow()
        val keys = episodes.map { seenKey(media, season, it) }
        edit { d ->
            val marked = d.copy(seen = d.seen + keys.associate { "$pid/$it" to SeenEntry(t, t, deleted = !on) })
            val cur = d.of(pid).progress[slot(pid, media.key)]?.takeIf { !it.deleted }
            when {
                cur != null && cur.currentTime > 0 && !(on && seenKey(media, cur.season, cur.episode) in keys) -> marked
                next != null -> marked.putProgress(pid, media.key, ProgressEntry(media.slim(), next.first, next.second, 0.0, 0.0, t))
                cur != null -> marked.putProgress(pid, media.key, cur.copy(updatedAt = t, deleted = true))
                else -> marked
            }
        }
        if (on) episodes.filter { seenKey(media, season, it) !in before }.forEach { _events.tryEmit(LibraryEvent.Seen(pid, media, season, it)) }
    }

    /**
     * Adds imported items that this profile does not know yet (Trakt, AniList, Letterboxd). Nothing is
     * overwritten, deleted items stay deleted, and no events go back out to the linked services.
     */
    fun importItems(pid: String, watchlist: List<Media> = emptyList(), seen: Map<String, Long> = emptyMap(), ratings: Map<String, Double> = emptyMap()): Int {
        var added = 0
        val t = stamp()
        edit { d ->
            added = 0
            var r = d
            watchlist.asReversed().forEachIndexed { i, m ->
                if (slot(pid, m.key) !in r.of(pid).watchlist) { r = r.putWatchlist(pid, m.key, WatchlistEntry(m.slim(), t + i, t)); added++ }
            }
            val newSeen = seen.filterKeys { "$pid/$it" !in d.seen }
            val newRatings = ratings.filterKeys { "$pid/$it" !in d.ratings }
            added += newSeen.size + newRatings.size
            r.copy(
                seen = r.seen + newSeen.entries.associate { "$pid/${it.key}" to SeenEntry(it.value, t) },
                ratings = r.ratings + newRatings.entries.associate { "$pid/${it.key}" to RatingEntry(it.value, t) }
            )
        }
        return added
    }

    // ---- Synced preferences (shared by all profiles) ------------------------------------------

    fun pref(name: String): String? = _doc.value.prefs[name]?.takeIf { !it.deleted }?.value
    fun prefFlow(name: String): Flow<String?> = doc.map { d -> d.prefs[name]?.takeIf { !it.deleted }?.value }.distinctUntilChanged()

    fun setPref(name: String, value: String?) {
        if (pref(name) == value) return
        val t = stamp()
        edit { d ->
            d.copy(prefs = d.prefs + (name to PrefEntry(value ?: "", t, deleted = value == null)))
        }
    }

    // ---- Legacy import (single-device installs from before the sync schema) -------------------

    fun importLegacy(watchlist: List<Pair<Media, Long>>, progress: List<WatchProgress>) {
        edit { d ->
            d.copy(
                watchlist = d.watchlist + watchlist.filter { it.first.key !in d.watchlist }
                    .associate { (m, at) -> m.key to WatchlistEntry(m.slim(), at, at) },
                progress = d.progress + progress.filter { it.mediaKey !in d.progress }.associate { p ->
                    p.mediaKey to ProgressEntry(
                        Media(p.tmdbId, p.type, p.title, p.posterPath, p.backdropPath),
                        p.season, p.episode, p.positionSeconds.toDouble(), p.durationSeconds.toDouble(), p.updatedAt
                    )
                }
            )
        }
    }
}

fun seenKey(m: Media, season: Int?, episode: Int?): String = if (m.type == "tv") "${m.key}:${season ?: 1}:${episode ?: 1}" else m.key

fun ProgressEntry.toUi() = WatchProgress(
    mediaKey = media.key, type = media.type, tmdbId = media.id, title = media.title,
    posterPath = media.posterPath, backdropPath = media.backdropPath,
    season = season, episode = episode,
    positionSeconds = currentTime.toLong(), durationSeconds = duration.toLong(), updatedAt = updatedAt
)
