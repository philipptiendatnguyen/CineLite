package de.cinelite.core

import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Optional AniList ID mapping for Japanese animation (GraphQL, no auth, cached). */
class AniListClient(private val http: HttpClient) {
    private val cache = HashMap<String, Long>()
    private val mutex = Mutex()

    suspend fun findAnimeId(title: String): Long? {
        mutex.withLock { cache[title] }?.let { return it }
        val media = query("query(\$s:String){Media(search:\$s,type:ANIME){id}}", buildJsonObject { put("s", title) })
        val id = media?.get("id")?.jsonPrimitive?.longOrNull ?: return null
        if (id <= 0) return null
        mutex.withLock { if (cache.size > 64) cache.clear(); cache[title] = id }
        return id
    }

    /** Episodes available so far: total count, or (next airing - 1) for running shows; null if unknown. */
    suspend fun episodeCount(id: Long): Int? {
        val media = query(
            "query(\$id:Int){Media(id:\$id,type:ANIME){episodes nextAiringEpisode{episode}}}",
            buildJsonObject { put("id", id) }
        ) ?: return null
        val airing = (media["nextAiringEpisode"] as? JsonObject)?.get("episode")?.jsonPrimitive?.intOrNull ?: 0
        val total = media["episodes"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.intOrNull ?: 0
        return when {
            airing > 1 -> airing - 1
            total > 0 -> total
            else -> null
        }
    }

    /** Planned length of the season; null while AniList does not know it. */
    suspend fun episodeTotal(id: Long): Int? =
        query("query(\$id:Int){Media(id:\$id,type:ANIME){episodes}}", buildJsonObject { put("id", id) })
            ?.get("episodes")?.takeIf { it !is JsonNull }?.jsonPrimitive?.intOrNull

    private suspend fun query(q: String, variables: JsonElement): JsonObject? = try {
        val body = buildJsonObject { put("query", q); put("variables", variables) }.toString()
        val resp = http.post("https://graphql.anilist.co") {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        if (!resp.status.isSuccess()) null
        else (LenientJson.parseToJsonElement(resp.bodyAsText()).jsonObject["data"] as? JsonObject)?.get("Media") as? JsonObject
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
