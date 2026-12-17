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
    val prefs: Map<String, PrefEntry> = emptyMap()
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
            prefs = mergeMaps(a.prefs, b.prefs, PrefEntry.serializer())
        )
        return merged.copy(updatedAt = latest(merged))
    }

    fun latest(d: SyncDoc): Long = maxOf(
        d.watchlist.values.maxOfOrNull { it.updatedAt } ?: 0,
        d.history.values.maxOfOrNull { it.updatedAt } ?: 0,
        d.progress.values.maxOfOrNull { it.updatedAt } ?: 0,
        d.prefs.values.maxOfOrNull { it.updatedAt } ?: 0
    )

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
