package de.cinelite.core

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Versioned, offline-first library document shared by every device.
 * Every entry carries `updatedAt` (epoch ms) and a `deleted` tombstone so a Last-Write-Wins merge
 * is deterministic and deleted items can never resurrect from a stale device.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SyncDoc(
    @EncodeDefault val schema: Int = SCHEMA,
    val updatedAt: Long = 0,
    val watchlist: Map<String, WatchlistEntry> = emptyMap(),
    val history: Map<String, HistoryEntry> = emptyMap(),
    val progress: Map<String, ProgressEntry> = emptyMap(),
    val prefs: Map<String, PrefEntry> = emptyMap(),
    val profiles: Map<String, ProfileEntry> = emptyMap(),
    /** Shelves of every profile except the main one, keyed `profileId/mediaKey` (older apps ignore them). */
    val pWatchlist: Map<String, WatchlistEntry> = emptyMap(),
    val pHistory: Map<String, HistoryEntry> = emptyMap(),
    val pProgress: Map<String, ProgressEntry> = emptyMap(),
    /** Finished movies / episodes, keyed `profileId/movie:603` or `profileId/tv:1399:1:5`. */
    val seen: Map<String, SeenEntry> = emptyMap(),
    val ratings: Map<String, RatingEntry> = emptyMap()
) {
    companion object { const val SCHEMA = 1 }
}

interface Stamped {
    val updatedAt: Long
    val deleted: Boolean
}

@Serializable
data class WatchlistEntry(
    val media: Media,
    val addedAt: Long,
    override val updatedAt: Long,
    override val deleted: Boolean = false
) : Stamped

@Serializable
data class ProgressEntry(
    val media: Media,
    val season: Int? = null,
    val episode: Int? = null,
    val currentTime: Double = 0.0,
    val duration: Double = 0.0,
    override val updatedAt: Long,
    override val deleted: Boolean = false
) : Stamped

@Serializable
data class HistoryEntry(
    val media: Media,
    val season: Int? = null,
    val episode: Int? = null,
    val watchedAt: Long,
    override val updatedAt: Long,
    override val deleted: Boolean = false
) : Stamped

@Serializable
data class PrefEntry(
    val value: String,
    override val updatedAt: Long,
    override val deleted: Boolean = false
) : Stamped

@Serializable
data class ProfileEntry(
    val name: String,
    val avatar: Int = 0,
    val accent: String? = null,
    /** Hash from [Profiles.hashPin]; null = no PIN. */
    val pin: String? = null,
    override val updatedAt: Long,
    override val deleted: Boolean = false
) : Stamped

@Serializable
data class SeenEntry(
    val at: Long,
    override val updatedAt: Long,
    override val deleted: Boolean = false
) : Stamped

@Serializable
data class RatingEntry(
    /** 0.5 to 5 stars (Letterboxd scale). */
    val stars: Double,
    override val updatedAt: Long,
    override val deleted: Boolean = false
) : Stamped

val SyncJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = false
}

object SyncMerge {
    /**
     * Deterministic LWW: newer `updatedAt` wins; on a tie the tombstone wins; on a full tie the
     * lexicographically larger canonical JSON wins. Commutative, associative and idempotent.
     */
    fun merge(a: SyncDoc, b: SyncDoc): SyncDoc {
        val merged = SyncDoc(
            schema = maxOf(a.schema, b.schema, SyncDoc.SCHEMA),
            watchlist = mergeMaps(a.watchlist, b.watchlist, WatchlistEntry.serializer()),
            history = mergeMaps(a.history, b.history, HistoryEntry.serializer()),
            progress = mergeMaps(a.progress, b.progress, ProgressEntry.serializer()),
            prefs = mergeMaps(a.prefs, b.prefs, PrefEntry.serializer()),
            profiles = mergeMaps(a.profiles, b.profiles, ProfileEntry.serializer()),
            pWatchlist = mergeMaps(a.pWatchlist, b.pWatchlist, WatchlistEntry.serializer()),
            pHistory = mergeMaps(a.pHistory, b.pHistory, HistoryEntry.serializer()),
            pProgress = mergeMaps(a.pProgress, b.pProgress, ProgressEntry.serializer()),
            seen = mergeMaps(a.seen, b.seen, SeenEntry.serializer()),
            ratings = mergeMaps(a.ratings, b.ratings, RatingEntry.serializer())
        )
        return merged.copy(updatedAt = latest(merged))
    }

    fun latest(d: SyncDoc): Long = sections(d).maxOf { s -> s.values.maxOfOrNull { it.updatedAt } ?: 0L }

    private fun sections(d: SyncDoc): List<Map<String, Stamped>> = listOf(
        d.watchlist, d.history, d.progress, d.prefs, d.profiles, d.pWatchlist, d.pHistory, d.pProgress, d.seen, d.ratings
    )

    /**
     * Turns [snap] into new edits on top of [current]: entries that differ get the snapshot's content with
     * the stamp [now], entries the snapshot does not know become tombstones. Because every change is newer
     * than anything synced before, the restored state also wins on all other devices.
     */
    fun restore(current: SyncDoc, snap: SyncDoc, now: Long): SyncDoc {
        val r = SyncDoc(
            schema = maxOf(current.schema, SyncDoc.SCHEMA),
            watchlist = back(current.watchlist, snap.watchlist) { e, d -> e.copy(updatedAt = now, deleted = d) },
            history = back(current.history, snap.history) { e, d -> e.copy(updatedAt = now, deleted = d) },
            progress = back(current.progress, snap.progress) { e, d -> e.copy(updatedAt = now, deleted = d) },
            prefs = back(current.prefs, snap.prefs) { e, d -> e.copy(updatedAt = now, deleted = d) },
            profiles = back(current.profiles, snap.profiles) { e, d -> e.copy(updatedAt = now, deleted = d) },
            pWatchlist = back(current.pWatchlist, snap.pWatchlist) { e, d -> e.copy(updatedAt = now, deleted = d) },
            pHistory = back(current.pHistory, snap.pHistory) { e, d -> e.copy(updatedAt = now, deleted = d) },
            pProgress = back(current.pProgress, snap.pProgress) { e, d -> e.copy(updatedAt = now, deleted = d) },
            seen = back(current.seen, snap.seen) { e, d -> e.copy(updatedAt = now, deleted = d) },
            ratings = back(current.ratings, snap.ratings) { e, d -> e.copy(updatedAt = now, deleted = d) }
        )
        return r.copy(updatedAt = latest(r))
    }

    private fun <T : Stamped> back(cur: Map<String, T>, snap: Map<String, T>, stamp: (T, Boolean) -> T): Map<String, T> =
        (cur.keys + snap.keys).sorted().associateWith { k ->
            val c = cur[k]
            val s = snap[k]
            when {
                s == null -> if (c!!.deleted) c else stamp(c, true)
                c == s -> c
                else -> stamp(s, s.deleted)
            }
        }

    private fun <T : Stamped> mergeMaps(a: Map<String, T>, b: Map<String, T>, ser: KSerializer<T>): Map<String, T> {
        if (a == b) return a.toSortedMap()
        return (a.keys + b.keys).sorted().associateWith { k -> pick(a[k], b[k], ser) }
    }

    private fun <T : Stamped> pick(x: T?, y: T?, ser: KSerializer<T>): T = when {
        x == null -> y!!
        y == null -> x
        x.updatedAt != y.updatedAt -> if (x.updatedAt > y.updatedAt) x else y
        x.deleted != y.deleted -> if (x.deleted) x else y
        else -> if (SyncJson.encodeToString(ser, x) >= SyncJson.encodeToString(ser, y)) x else y
    }

    private fun <T> Map<String, T>.toSortedMap(): Map<String, T> = keys.sorted().associateWith { getValue(it) }

    fun encode(d: SyncDoc): String = SyncJson.encodeToString(SyncDoc.serializer(), d)
    fun decode(s: String): SyncDoc = SyncJson.decodeFromString(SyncDoc.serializer(), s)
}
