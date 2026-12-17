package de.cinelite.core

import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.io.writeString

/** Small atomic JSON file helper (write temp + atomic move; a crash never leaves half a file). */
class JsonFile(dir: String, name: String) {
    private val path = Path(dir, name)
    private val tmp = Path(dir, "$name.tmp")

    init {
        runCatching { SystemFileSystem.createDirectories(Path(dir)) }
    }

    fun read(): String? = runCatching {
        if (!SystemFileSystem.exists(path)) null
        else SystemFileSystem.source(path).buffered().use { it.readString() }
    }.getOrNull()

    fun write(text: String) {
        SystemFileSystem.sink(tmp).buffered().use { it.writeString(text) }
        SystemFileSystem.atomicMove(tmp, path)
    }

    /** Keeps an unreadable file for inspection instead of silently overwriting it. */
    fun quarantine() {
        runCatching { SystemFileSystem.atomicMove(path, Path(path.parent!!, "${path.name}.corrupt")) }
    }
}
