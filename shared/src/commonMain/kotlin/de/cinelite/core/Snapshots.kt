package de.cinelite.core

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

@Immutable
data class Snapshot(val at: Long, val reason: String)

/** The last [KEEP] library states on this device, one file each: `<time>-<reason>.json`. */
class SnapshotStore(private val dir: String) {
    private val _list = MutableStateFlow(scan())
    val list: StateFlow<List<Snapshot>> = _list.asStateFlow()

    private fun name(s: Snapshot) = "${s.at}-${s.reason}.json"

    private fun scan(): List<Snapshot> = runCatching {
        SystemFileSystem.list(Path(dir)).mapNotNull { p ->
            val n = p.name.removeSuffix(".json")
            if (n == p.name) return@mapNotNull null
            n.substringBefore('-').toLongOrNull()?.let { Snapshot(it, n.substringAfter('-')) }
        }.sortedByDescending { it.at }
    }.getOrDefault(emptyList())

    /** Routine snapshots ([AUTO]) are at least [GAP_MS] apart; those before a big change are always taken. */
    fun take(doc: SyncDoc, reason: String, now: Long = nowMillis()) {
        val newest = _list.value.firstOrNull()?.at ?: 0L
        if (doc == SyncDoc() || (reason == AUTO && now - newest < GAP_MS)) return
        val s = Snapshot(maxOf(now, newest + 1), reason)
        runCatching { JsonFile(dir, name(s)).write(SyncMerge.encode(doc)) }.onFailure { return }
        val all = listOf(s) + _list.value
        all.drop(KEEP).forEach { runCatching { SystemFileSystem.delete(Path(dir, name(it)), mustExist = false) } }
        _list.value = all.take(KEEP)
    }

    fun read(s: Snapshot): SyncDoc? = JsonFile(dir, name(s)).read()?.let { runCatching { SyncMerge.decode(it) }.getOrNull() }

    companion object {
        const val KEEP = 15
        const val GAP_MS = 10 * 60_000L
        const val AUTO = "auto"
        const val RESTORE = "restore"
        const val IMPORT = "import"
        const val DELETE = "delete"

        fun label(reason: String): String = when (reason) {
            RESTORE -> "Vor Wiederherstellung"
            IMPORT -> "Vor Import"
            DELETE -> "Vor Löschen"
            else -> "Automatisch"
        }
    }
}
