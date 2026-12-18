package de.cinelite.core

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer

@Serializable
data class AniIds(val anilist: Long, val mal: Long? = null)

@Serializable
data class IdRow(
    val anilist: Long? = null,
    val myanimelist: Long? = null,
    val media: String? = null,
    val themoviedb: Long? = null,
    @SerialName("themoviedb-season") val season: Int? = null
)

/**
 * TMDB <-> AniList/MyAnimeList ids per season. Order: manual override (synced), table cached on this
 * device, community table (arm.haglund.dev), AniList title search.
 */
class IdMap(dir: String, private val http: HttpClient, private val library: LibraryStore, private val aniList: AniListClient) {
    private val file = JsonFile(dir, "idmap.json")
    private val ser = MapSerializer(String.serializer(), AniIds.serializer())
    private val mutex = Mutex()
    private val cache: HashMap<String, AniIds> by lazy {
        HashMap(file.read()?.let { runCatching { SyncJson.decodeFromString(ser, it) }.getOrNull() }.orEmpty())
    }

    private fun prefKey(tmdbId: Long, season: Int) = "anilist.$tmdbId.$season"

    fun override(tmdbId: Long, season: Int): Long? = library.pref(prefKey(tmdbId, season))?.toLongOrNull()
    fun setOverride(tmdbId: Long, season: Int, anilistId: Long?) = library.setPref(prefKey(tmdbId, season), anilistId?.toString())

    suspend fun resolve(tmdbId: Long, season: Int, title: String): AniIds? {
        val manual = override(tmdbId, season)
        val k = "$tmdbId:$season"
        mutex.withLock { cache[k] }?.let { if (manual == null || manual == it.anilist) return it }
        if (manual != null) return AniIds(manual, null)
        val hit = lookup(tmdbId)?.let { pick(it, season) }
            ?: aniList.findAnimeId(if (season > 1) "$title Season $season" else title)?.let { AniIds(it) }
            ?: return null
        mutex.withLock {
            cache[k] = hit
            runCatching { file.write(SyncJson.encodeToString(ser, cache)) }
        }
        return hit
    }

    private suspend fun lookup(tmdbId: Long): List<IdRow>? = fetch { http.get("https://arm.haglund.dev/api/v2/themoviedb?id=$tmdbId").let { if (it.status.isSuccess()) it.bodyAsText() else null } }

    /** AniList id -> TMDB id, for importing lists; unknown ids are missing from the result. */
    suspend fun toTmdb(anilistIds: List<Long>): Map<Long, IdRow> = anilistIds.chunked(50).flatMap { part ->
        fetch {
            http.post("https://arm.haglund.dev/api/v2/ids") {
                contentType(ContentType.Application.Json)
                setBody(part.joinToString(",", "[", "]") { """{"anilist":$it}""" })
            }.let { if (it.status.isSuccess()) it.bodyAsText() else null }
        }.orEmpty()
    }.filter { it.anilist != null && it.themoviedb != null }.associateBy { it.anilist!! }

    private suspend fun fetch(block: suspend () -> String?): List<IdRow>? = try {
        block()?.let(::parse)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        /** The bulk endpoint answers null for ids it does not know. */
        fun parse(json: String): List<IdRow> =
            LenientJson.decodeFromString(ListSerializer(IdRow.serializer().nullable), json).filterNotNull()

        /** The row of that season; TV seasons win over specials that share the number. */
        fun pick(rows: List<IdRow>, season: Int): AniIds? {
            val usable = rows.filter { it.anilist != null }
            val same = usable.filter { it.season == season }.ifEmpty { if (season == 1) usable.filter { it.season == null } else emptyList() }
            val r = same.firstOrNull { it.media == "TV" } ?: same.firstOrNull() ?: return null
            return AniIds(r.anilist!!, r.myanimelist)
        }
    }
}
