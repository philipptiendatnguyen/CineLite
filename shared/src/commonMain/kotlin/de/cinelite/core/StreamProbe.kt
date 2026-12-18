package de.cinelite.core

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.contentLength
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Looks at what an address answers with: a direct media stream (native players can bypass the WebView)
 * or an HTML player page. HTML and media bodies are abandoned after the headers.
 */
object StreamProbe {
    private val streamExt = Regex("""\.(m3u8|mp4|m4v|webm|mkv)$""", RegexOption.IGNORE_CASE)
    private val streamTypes = setOf(
        "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl"
    )
    private val urlKeys = listOf("streamUrl", "stream_url", "stream", "hls", "file", "url", "src", "source")

    class Answer(val status: Int, val stream: String?) {
        val ok: Boolean get() = status in 200..299
        val reason: String get() = "HTTP $status"
    }

    /** True when the URL path itself names a stream (no request needed). */
    fun looksLikeStream(url: String): Boolean =
        runCatching { streamExt.containsMatchIn(Url(url).encodedPath) }.getOrDefault(false)

    /** One GET, headers first. Network failures are thrown to the caller. */
    suspend fun inspect(http: HttpClient, url: String): Answer =
        http.prepareGet(url) { header(HttpHeaders.Accept, "*/*") }.execute { resp ->
            if (!resp.status.isSuccess()) return@execute Answer(resp.status.value, null)
            val type = resp.contentType()?.let { "${it.contentType}/${it.contentSubtype}".lowercase() }.orEmpty()
            val finalUrl = resp.call.request.url.toString()
            val stream = when {
                type.startsWith("video/") || type in streamTypes || looksLikeStream(finalUrl) -> finalUrl
                type == "application/json" && (resp.contentLength() ?: 0L) < 262_144L ->
                    findStream(LenientJson.parseToJsonElement(resp.bodyAsText()), 0)
                else -> null
            }
            Answer(resp.status.value, stream)
        }

    /** Direct stream URL for [url], or null when it is a regular (HTML) player page or unreachable. */
    suspend fun resolve(http: HttpClient, url: String, timeoutMs: Long = 6_000): String? {
        if (looksLikeStream(url)) return url
        return try {
            withTimeout(timeoutMs) { inspect(http, url).stream }
        } catch (e: CancellationException) {
            if (e is kotlinx.coroutines.TimeoutCancellationException) null else throw e
        } catch (e: Exception) {
            null
        }
    }

    private fun findStream(e: JsonElement, depth: Int): String? {
        if (depth > 4) return null
        return when (e) {
            is JsonObject -> {
                urlKeys.firstNotNullOfOrNull { k ->
                    (e[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(::isHttpStream)
                } ?: e.values.firstNotNullOfOrNull { findStream(it, depth + 1) }
            }
            is JsonArray -> e.firstNotNullOfOrNull { findStream(it, depth + 1) }
            else -> null
        }
    }

    private fun isHttpStream(s: String): Boolean =
        (s.startsWith("https://") || s.startsWith("http://")) && looksLikeStream(s)
}
