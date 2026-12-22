package de.cinelite.core

import androidx.compose.runtime.Immutable
import kotlin.random.Random
import okio.ByteString.Companion.encodeUtf8

@Immutable
data class Profile(val id: String, val name: String, val avatar: Int, val accent: String?, val locked: Boolean)

object Profiles {
    /** Keeps using the original library sections, so data from before profiles existed belongs to it. */
    const val MAIN = "main"

    // Fixed ids: two devices that start separately still agree on which profile is which.
    private val defaults = listOf(MAIN to "Persönlich", "home" to "Haushalt", "guest" to "Gäste")

    fun list(doc: SyncDoc): List<Profile> {
        val ids = defaults.map { it.first } + doc.profiles.keys.filter { k -> defaults.none { it.first == k } }.sorted()
        return ids.mapNotNull { id ->
            val e = doc.profiles[id]
            if (e?.deleted == true && id != MAIN) return@mapNotNull null
            val i = defaults.indexOfFirst { it.first == id }
            Profile(
                id = id,
                name = e?.name?.takeIf { it.isNotBlank() } ?: defaults.getOrNull(i)?.second ?: "Profil",
                avatar = e?.avatar ?: i.coerceAtLeast(0),
                accent = e?.accent,
                locked = e?.pin != null
            )
        }
    }

    fun newId(): String = "p" + Random.nextLong(1_000_000_000L, 9_999_999_999L)

    /** Stretched hash, so the synced document never holds the PIN itself. A child lock, not strong security. */
    fun hashPin(profileId: String, pin: String): String {
        var h = "cinelite:$profileId:$pin".encodeUtf8().sha256()
        repeat(4_000) { h = h.sha256() }
        return h.hex()
    }

    fun pinMatches(doc: SyncDoc, profileId: String, pin: String): Boolean {
        val want = doc.profiles[profileId]?.pin ?: return true
        return hashPin(profileId, pin) == want
    }
}

enum class ListFilter(val label: String) { ALL("Alle"), MOVIES("Filme"), SERIES("Serien"), UNSEEN("Ungesehen"), DONE("Fertig") }
enum class ListSort(val label: String) { ADDED("Zuletzt hinzugefügt"), YEAR("Jahr"), RATING("Bewertung") }

/** What "Meine Liste" shows. The titles come in the order they were added; [started] holds the keys with an open position, [done] those of finished series. */
fun List<Media>.arranged(filter: ListFilter, sort: ListSort, seen: Set<String>, started: Set<String>, done: Set<String> = emptySet()): List<Media> {
    val touched = seen.mapTo(HashSet()) { it.split(':').take(2).joinToString(":") }
    val kept = filter { m ->
        when (filter) {
            ListFilter.ALL -> true
            ListFilter.MOVIES -> m.type == "movie"
            ListFilter.SERIES -> m.type == "tv"
            ListFilter.UNSEEN -> m.key !in touched && m.key !in started
            ListFilter.DONE -> m.key in seen || m.key in done
        }
    }
    return when (sort) { ListSort.ADDED -> kept; ListSort.YEAR -> kept.sortedByDescending { it.year }; ListSort.RATING -> kept.sortedByDescending { it.rating } }
}

/** "Auf beiden Listen": titles on the watchlists of every selected profile, most recently added first. */
object Match {
    fun overlap(lists: List<List<Media>>): List<Media> {
        if (lists.size < 2) return lists.firstOrNull().orEmpty()
        val common = lists.map { l -> l.mapTo(HashSet()) { it.key } }.reduce { a, b -> a.apply { retainAll(b) } }
        return lists.first().filter { it.key in common }
    }

    /** Roulette pool: type, longest acceptable runtime in minutes (unknown runtimes stay in) and TMDB genre. */
    fun pool(items: List<Media>, type: String?, maxMinutes: Int?, genre: Int?): List<Media> = items.filter { m ->
        (type == null || m.type == type) &&
            (maxMinutes == null || m.runtime <= 0 || m.runtime <= maxMinutes) &&
            (genre == null || genre in m.genreIds)
    }
}
