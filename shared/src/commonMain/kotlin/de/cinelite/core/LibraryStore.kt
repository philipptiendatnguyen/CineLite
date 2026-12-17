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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Offline-first library (watchlist, history, resume progress, synced prefs) persisted as one
 * [SyncDoc] JSON file. All mutations are lock-free state updates; disk writes are coalesced.
 */
class LibraryStore(dir: String, private val scope: CoroutineScope) {
    private val file = JsonFile(dir, "library.json")
    private val _doc = MutableStateFlow(load())
    val doc: StateFlow<SyncDoc> = _doc.asStateFlow()

    private val _localEdits = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Emits after every local (user/player) edit; drives the debounced auto-sync. */
    val localEdits: SharedFlow<Unit> = _localEdits.asSharedFlow()

    private val dirty = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch {
            for (u in dirty) {
                delay(400)
                flush()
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

    // ---- Watchlist ----------------------------------------------------------------------------

    val watchlist: Flow<List<Media>> = doc.map { d ->
        d.watchlist.values.filter { !it.deleted }.sortedByDescending { it.addedAt }.map { it.media }
    }.distinctUntilChanged()

    fun inWatchlist(key: String): Flow<Boolean> = doc.map { d -> d.watchlist[key]?.deleted == false }.distinctUntilChanged()
    fun inWatchlistNow(key: String): Boolean = _doc.value.watchlist[key]?.deleted == false

    fun upsertWatchlist(m: Media) {
        val t = stamp()
        edit { d -> d.copy(watchlist = d.watchlist + (m.key to WatchlistEntry(m.slim(), t, t))) }
    }

    fun removeWatchlist(key: String) {
        val cur = _doc.value.watchlist[key] ?: return
        val t = stamp()
        edit { d -> d.copy(watchlist = d.watchlist + (key to cur.copy(updatedAt = t, deleted = true))) }
    }

    /** Returns the new state (true = now in the watchlist). */
    fun toggleWatchlist(m: Media): Boolean =
        if (inWatchlistNow(m.key)) { removeWatchlist(m.key); false } else { upsertWatchlist(m); true }

    // ---- Resume progress + history ------------------------------------------------------------

    val progress: Flow<List<WatchProgress>> = doc.map { d ->
        d.progress.values.filter { !it.deleted }.sortedByDescending { it.updatedAt }.map { it.toUi() }
    }.distinctUntilChanged()

    val history: Flow<List<HistoryEntry>> = doc.map { d ->
        d.history.values.filter { !it.deleted }.sortedByDescending { it.watchedAt }
    }.distinctUntilChanged()

    fun progressByKey(key: String): WatchProgress? = _doc.value.progress[key]?.takeIf { !it.deleted }?.toUi()

    fun saveProgress(media: Media, season: Int?, episode: Int?, position: Long, duration: Long) {
        val t = stamp()
        val m = media.slim()
        edit { d ->
            d.copy(
                progress = d.progress + (m.key to ProgressEntry(m, season, episode, position.toDouble(), duration.toDouble(), t)),
                history = d.history + (m.key to HistoryEntry(m, season, episode, t, t))
            )
        }
    }

    fun upsertProgress(p: WatchProgress) = saveProgress(
        Media(p.tmdbId, p.type, p.title, p.posterPath, p.backdropPath), p.season, p.episode, p.positionSeconds, p.durationSeconds
    )

    fun deleteProgress(key: String) {
        val cur = _doc.value.progress[key] ?: return
        val t = stamp()
        edit { d -> d.copy(progress = d.progress + (key to cur.copy(updatedAt = t, deleted = true))) }
    }

    fun removeHistory(key: String) {
        val cur = _doc.value.history[key] ?: return
        val t = stamp()
        edit { d -> d.copy(history = d.history + (key to cur.copy(updatedAt = t, deleted = true))) }
    }

    /** Marks a finished movie as watched: history keeps it, "continue watching" drops it. */
    fun markFinished(media: Media, season: Int?, episode: Int?) {
        val t = stamp()
        val m = media.slim()
        edit { d ->
            val cur = d.progress[m.key]
            d.copy(
                progress = if (cur != null) d.progress + (m.key to cur.copy(updatedAt = t, deleted = true)) else d.progress,
                history = d.history + (m.key to HistoryEntry(m, season, episode, t, t))
            )
        }
    }

    // ---- Synced preferences -------------------------------------------------------------------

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

fun ProgressEntry.toUi() = WatchProgress(
    mediaKey = media.key, type = media.type, tmdbId = media.id, title = media.title,
    posterPath = media.posterPath, backdropPath = media.backdropPath,
    season = season, episode = episode,
    positionSeconds = currentTime.toLong(), durationSeconds = duration.toLong(), updatedAt = updatedAt
)
