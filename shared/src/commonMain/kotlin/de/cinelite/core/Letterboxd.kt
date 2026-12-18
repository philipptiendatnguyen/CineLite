package de.cinelite.core

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** RFC 4180: quoted fields, doubled quotes, commas and line breaks inside quotes, optional BOM. */
fun parseCsv(text: String): List<List<String>> {
    val rows = ArrayList<List<String>>()
    var row = ArrayList<String>()
    val cell = StringBuilder()
    var quoted = false
    var i = if (text.startsWith("\uFEFF")) 1 else 0
    fun endCell() { row.add(cell.toString()); cell.clear() }
    fun endRow() { endCell(); if (row.size > 1 || row[0].isNotBlank()) rows.add(row); row = ArrayList() }
    while (i < text.length) {
        val c = text[i]
        when {
            quoted && c == '"' && text.getOrNull(i + 1) == '"' -> { cell.append('"'); i++ }
            quoted -> if (c == '"') quoted = false else cell.append(c)
            c == '"' -> quoted = true
            c == ',' -> endCell()
            c == '\n' -> endRow()
            c != '\r' -> cell.append(c)
        }
        i++
    }
    if (cell.isNotEmpty() || row.isNotEmpty()) endRow()
    return rows
}

@Immutable
data class LetterboxdFilm(val title: String, val year: String, val watched: Boolean, val watchlist: Boolean, val stars: Double?)

/** One film of the preview; [match] is null when TMDB has no convincing hit. */
@Immutable
data class LetterboxdMatch(val film: LetterboxdFilm, val match: Media?)

object Letterboxd {
    /** [files]: file name to content. watched.csv and watchlist.csv look the same inside, so the name decides. */
    fun parse(files: Map<String, String>): List<LetterboxdFilm> {
        val films = LinkedHashMap<String, LetterboxdFilm>()
        files.forEach { (file, text) ->
            val rows = parseCsv(text)
            val head = rows.firstOrNull()?.map { it.trim().lowercase() } ?: return@forEach
            val name = head.indexOf("name")
            val year = head.indexOf("year")
            val rating = head.indexOf("rating")
            if (name < 0) return@forEach
            val wish = "watchlist" in file.lowercase()
            rows.drop(1).forEach row@{ r ->
                val title = r.getOrNull(name)?.trim().orEmpty()
                if (title.isEmpty()) return@row
                val y = r.getOrNull(year)?.trim().orEmpty()
                val stars = r.getOrNull(rating)?.trim()?.toDoubleOrNull()
                val old = films["$title|$y"]
                films["$title|$y"] = LetterboxdFilm(
                    title, y, watched = old?.watched == true || !wish, watchlist = old?.watchlist == true || wish, stars = stars ?: old?.stars
                )
            }
        }
        return films.values.toList()
    }

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** Exact title first, then the right year; TMDB answers in German, so a lone hit of that year also counts. */
    fun choose(film: LetterboxdFilm, hits: List<Media>): Media? {
        val year = film.year.toIntOrNull()
        val close = hits.filter { h -> year == null || h.year.toIntOrNull()?.let { it in year - 1..year + 1 } == true }
        return close.firstOrNull { norm(it.title) == norm(film.title) } ?: close.firstOrNull { it.year == film.year } ?: close.singleOrNull()
    }

    /** Looks every film up on TMDB, six at a time to stay well inside its limits. */
    suspend fun match(repo: TmdbRepository, films: List<LetterboxdFilm>, onProgress: (Int) -> Unit): List<LetterboxdMatch> {
        val out = ArrayList<LetterboxdMatch>()
        films.chunked(6).forEach { part ->
            out += coroutineScope {
                part.map { f -> async { LetterboxdMatch(f, choose(f, repo.searchMovie(f.title, f.year.ifBlank { null }).getOrNull().orEmpty())) } }.awaitAll()
            }
            onProgress(out.size)
        }
        return out
    }

    fun commit(library: LibraryStore, matches: List<LetterboxdMatch>): Int {
        library.snapshots.take(library.doc.value, SnapshotStore.IMPORT)
        val hits = matches.filter { it.match != null }
        val now = nowMillis()
        return library.importItems(
            library.active.value,
            watchlist = hits.filter { it.film.watchlist && !it.film.watched }.map { it.match!! },
            seen = hits.filter { it.film.watched }.associate { it.match!!.key to now },
            ratings = hits.mapNotNull { m -> m.film.stars?.let { m.match!!.key to it } }.toMap()
        )
    }
}
