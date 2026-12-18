package de.cinelite.core

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

class SyncException(message: String) : Exception(message)

interface SyncBackend {
    /** Remote document, or null when nothing has been stored yet. */
    suspend fun pull(): SyncDoc?
    /** Stores [doc]; returns the server's merged result when the server merges itself. */
    suspend fun push(doc: SyncDoc): SyncDoc?
}

private fun HttpResponse.fail(what: String): Nothing = throw SyncException(
    when (status) {
        HttpStatusCode.Unauthorized -> "$what: Token ungültig oder abgelaufen (401)."
        HttpStatusCode.Forbidden -> "$what: Zugriff verweigert (403) – Token-Berechtigung prüfen."
        HttpStatusCode.NotFound -> "$what: nicht gefunden (404)."
        else -> "$what: HTTP ${status.value}."
    }
)

/** Private GitHub Gist as zero-server storage (PAT with `gist` scope). */
class GistBackend(private val http: HttpClient, private val token: String, private val gistId: String) : SyncBackend {

    override suspend fun pull(): SyncDoc? {
        val resp = http.get("$API/gists/$gistId") { gh(token) }
        if (!resp.status.isSuccess()) resp.fail("Gist")
        val file = (LenientJson.parseToJsonElement(resp.bodyAsText()).jsonObject["files"] as? JsonObject)
            ?.get(FILE_NAME) as? JsonObject ?: return null
        val truncated = (file["truncated"] as? JsonPrimitive)?.booleanOrNull == true
        val content = if (truncated) {
            val raw = (file["raw_url"] as? JsonPrimitive)?.content ?: return null
            val r = http.get(raw) { gh(token) }
            if (!r.status.isSuccess()) r.fail("Gist-Datei")
            r.bodyAsText()
        } else (file["content"] as? JsonPrimitive)?.content ?: return null
        if (content.isBlank()) return null
        return runCatching { SyncMerge.decode(content) }.getOrElse { throw SyncException("Gist enthält kein gültiges CineLite-JSON.") }
    }

    override suspend fun push(doc: SyncDoc): SyncDoc? {
        val body = buildJsonObject {
            putJsonObject("files") { putJsonObject(FILE_NAME) { put("content", SyncMerge.encode(doc)) } }
        }.toString()
        val resp = http.patch("$API/gists/$gistId") {
            gh(token)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        if (!resp.status.isSuccess()) resp.fail("Gist")
        return null
    }

    companion object {
        const val API = "https://api.github.com"
        const val FILE_NAME = "cinelite-sync.json"

        internal fun HttpRequestBuilder.gh(token: String) {
            header(HttpHeaders.Authorization, "Bearer $token")
            header(HttpHeaders.Accept, "application/vnd.github+json")
            header("X-GitHub-Api-Version", "2022-11-28")
            header(HttpHeaders.UserAgent, "CineLite")
        }

        /** Creates a new private (secret) Gist holding [doc]; returns its id. */
        suspend fun create(http: HttpClient, token: String, doc: SyncDoc): String {
            val body = buildJsonObject {
                put("description", "CineLite sync")
                put("public", false)
                putJsonObject("files") { putJsonObject(FILE_NAME) { put("content", SyncMerge.encode(doc)) } }
            }.toString()
            val resp = http.post("$API/gists") {
                gh(token)
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            if (!resp.status.isSuccess()) resp.fail("Gist anlegen")
            return (LenientJson.parseToJsonElement(resp.bodyAsText()).jsonObject["id"] as? JsonPrimitive)?.content
                ?: throw SyncException("Gist anlegen: keine ID erhalten.")
        }
    }
}

/** Self-hosted sync API (see sync-server/): `GET /sync` and `POST /sync` with a bearer token. */
class ServerBackend(private val http: HttpClient, baseUrl: String, private val token: String, private val device: String = "") : SyncBackend {
    private val endpoint = baseUrl.trim().trimEnd('/').let { if (it.endsWith("/sync")) it else "$it/sync" }

    private fun HttpRequestBuilder.auth() {
        if (token.isNotBlank()) header(HttpHeaders.Authorization, "Bearer $token")
        header(HttpHeaders.Accept, "application/json")
        if (device.isNotEmpty()) header("X-Device", device)
    }

    private val snapshots = endpoint.removeSuffix("/sync") + "/snapshots"

    /** States the server kept, newest first: id (epoch ms). Empty on servers before 1.1.0. */
    suspend fun snapshotIds(): List<Long> {
        val resp = http.get(snapshots) { auth() }
        if (!resp.status.isSuccess()) return emptyList()
        return LenientJson.decodeFromString(ListSerializer(Long.serializer()), resp.bodyAsText())
    }

    suspend fun snapshot(id: Long): SyncDoc {
        val resp = http.get("$snapshots/$id") { auth() }
        if (!resp.status.isSuccess()) resp.fail("Sync-Server")
        return SyncMerge.decode(resp.bodyAsText())
    }

    override suspend fun pull(): SyncDoc? {
        val resp = http.get(endpoint) { auth() }
        if (resp.status == HttpStatusCode.NoContent || resp.status == HttpStatusCode.NotFound) return null
        if (!resp.status.isSuccess()) resp.fail("Sync-Server")
        val text = resp.bodyAsText()
        if (text.isBlank() || text.trim() == "{}") return null
        return runCatching { SyncMerge.decode(text) }.getOrElse { throw SyncException("Sync-Server: ungültige Antwort.") }
    }

    override suspend fun push(doc: SyncDoc): SyncDoc? {
        val resp = http.post(endpoint) {
            auth()
            contentType(ContentType.Application.Json)
            setBody(SyncMerge.encode(doc))
        }
        if (!resp.status.isSuccess()) resp.fail("Sync-Server")
        val text = resp.bodyAsText()
        return if (text.isBlank()) null else runCatching { SyncMerge.decode(text) }.getOrNull()
    }
}
