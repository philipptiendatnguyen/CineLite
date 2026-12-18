package de.cinelite.core

import androidx.compose.runtime.Immutable
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlin.random.Random

object SourceKind {
    /** Web player with `/movie/{id}` style routes, shown in the web view. */
    const val EMBED = "embed"
    /** Direct file or HLS address with placeholders, played natively. */
    const val DIRECT = "direct"
    /** Jellyfin or Emby server, matched by TMDB id, played natively. */
    const val MEDIA_SERVER = "jellyfin"

    fun label(kind: String) = when (kind) { DIRECT -> "Direkte Adresse"; MEDIA_SERVER -> "Jellyfin / Emby"; else -> "Web-Player" }
}

/** One playback source; list order is the priority. Access keys live in [SecureStore], never in here. */
@Immutable
@Serializable
data class SourceConfig(val id: String, val name: String, val kind: String, val url: String, val enabled: Boolean = true)

/** A source that can play the requested title right now. */
@Immutable
data class Route(val source: SourceConfig, val url: String, val native: Boolean, val latencyMs: Long?)

sealed interface SourceHealth {
    data object Checking : SourceHealth
    data class Up(val latencyMs: Long) : SourceHealth
    data class Down(val reason: String) : SourceHealth
}

/** The user's source list (synced). Nothing is built in: every address is entered by the user. */
class SourceStore(private val library: LibraryStore, private val secrets: SecureStore) {
    private val ser = ListSerializer(SourceConfig.serializer())

    val flow: Flow<List<SourceConfig>> =
        combine(library.prefFlow(PrefKeys.SOURCES), library.prefFlow(PrefKeys.EMBED_BASE_URL), ::read).distinctUntilChanged()

    fun list(): List<SourceConfig> = read(library.pref(PrefKeys.SOURCES), library.pref(PrefKeys.EMBED_BASE_URL))

    /** An embed address saved by an older app version, or on an older device, joins the list in first place. */
    private fun read(json: String?, embed: String?): List<SourceConfig> {
        val saved = json?.let { runCatching { SyncJson.decodeFromString(ser, it) }.getOrNull() }.orEmpty()
        val base = Embed.normalizeBase(embed) ?: return saved
        return if (saved.any { it.kind == SourceKind.EMBED && it.url == base }) saved
        else listOf(SourceConfig("embed", Embed.lockHost(base) ?: "Web-Player", SourceKind.EMBED, base)) + saved.filter { it.id != "embed" }
    }

    fun save(list: List<SourceConfig>) {
        library.setPref(PrefKeys.SOURCES, SyncJson.encodeToString(ser, list))
        // Older app versions on other devices only know this one address.
        library.setPref(PrefKeys.EMBED_BASE_URL, list.firstOrNull { it.kind == SourceKind.EMBED }?.url)
    }

    fun put(s: SourceConfig) = list().let { l -> save(if (l.any { it.id == s.id }) l.map { if (it.id == s.id) s else it } else l + s) }
    fun remove(id: String) { secrets.set(tokenKey(id), null); save(list().filter { it.id != id }) }
    fun move(id: String, by: Int) {
        val l = list().toMutableList()
        val i = l.indexOfFirst { it.id == id }
        val j = i + by
        if (i < 0 || j !in l.indices) return
        l.add(j, l.removeAt(i))
        save(l)
    }

    fun token(id: String): String? = secrets.get(tokenKey(id))
    fun setToken(id: String, value: String?) = secrets.set(tokenKey(id), value)

    companion object {
        fun tokenKey(id: String) = "src_$id"
        fun newId() = "s" + Random.nextInt(100_000, 999_999)

        /** Returns the cleaned address, or null if it cannot work for this [kind]. */
        fun normalize(kind: String, raw: String): String? = when (kind) {
            SourceKind.DIRECT -> raw.trim().takeIf { (it.startsWith("http://") || it.startsWith("https://")) && ("{tmdb}" in it || "{title}" in it) }
            SourceKind.MEDIA_SERVER -> raw.trim().trimEnd('/').let { if ("://" in it) it else "http://$it" }.takeIf { it.substringAfter("://").isNotBlank() }
            else -> Embed.normalizeBase(raw)
        }
    }
}

/** Fills a direct address: `{type} {tmdb} {season} {episode} {s2} {e2} {title} {year}`. */
fun fillTemplate(template: String, t: PlayTarget): String = template
    .replace("{type}", t.media.type).replace("{tmdb}", "${t.media.id}")
    .replace("{season}", "${t.season}").replace("{episode}", "${t.episode}")
    .replace("{s2}", t.season.toString().padStart(2, '0')).replace("{e2}", t.episode.toString().padStart(2, '0'))
    .replace("{title}", t.media.title.encodeURLPathPart()).replace("{year}", t.media.year)

/**
 * Picks the first source in priority order that can play a title. All sources are checked at the same
 * time, so a dead first choice costs no more than the time-out and never adds up.
 */
class SourceRouter(
    private val http: HttpClient,
    private val scope: CoroutineScope,
    private val sources: () -> List<SourceConfig>,
    private val token: (String) -> String?,
    private val options: (Long) -> EmbedOptions
) {
    private val _health = MutableStateFlow<Map<String, SourceHealth>>(emptyMap())
    val health: StateFlow<Map<String, SourceHealth>> = _health.asStateFlow()

    fun enabled(): List<SourceConfig> = sources().filter { it.enabled }

    private fun set(id: String, h: SourceHealth) = _health.update { it + (id to h) }

    private fun embedRoute(s: SourceConfig, t: PlayTarget, latency: Long? = null) =
        Route(s, Embed.url(s.url, t, options(t.startSeconds)), native = false, latencyMs = latency)

    /** With a single web player there is nothing to choose: start it at once, without waiting for a check. */
    fun immediate(t: PlayTarget, skip: Set<String> = emptySet()): Route? =
        enabled().singleOrNull()?.takeIf { it.kind == SourceKind.EMBED && it.id !in skip }?.let { embedRoute(it, t) }

    suspend fun pick(t: PlayTarget, skip: Set<String> = emptySet()): Route? {
        immediate(t, skip)?.let { return it }
        val candidates = enabled().filter { it.id !in skip }
        val checks = candidates.map { s -> scope.async { check(s, t) } }
        checks.forEach { c -> c.await()?.let { return it } }
        // Some web players refuse the plain check but work in a browser, so the first one still gets its chance.
        return candidates.firstOrNull { it.kind == SourceKind.EMBED }?.let { embedRoute(it, t) }
    }

    /** Checks one source for [t] and records the result in [health]. */
    suspend fun check(s: SourceConfig, t: PlayTarget): Route? {
        set(s.id, SourceHealth.Checking)
        val started = nowMillis()
        return try {
            val route = withTimeout(TIMEOUT_MS) {
                when (s.kind) {
                    SourceKind.DIRECT -> {
                        val url = fillTemplate(s.url, t)
                        val r = StreamProbe.inspect(http, url)
                        if (r.ok) Route(s, r.stream ?: url, native = true, latencyMs = null) else throw SyncException(r.reason)
                    }
                    SourceKind.MEDIA_SERVER -> MediaServer(http, s.url, token(s.id).orEmpty()).find(t)
                        ?.let { Route(s, it, native = true, latencyMs = null) } ?: throw SyncException("Titel nicht gefunden")
                    else -> {
                        val base = embedRoute(s, t)
                        val r = StreamProbe.inspect(http, base.url)
                        // 401/403 usually means "browsers only", which is what the web view is.
                        if (!r.ok && r.status !in 401..403) throw SyncException(r.reason)
                        if (r.stream != null) Route(s, r.stream, native = true, latencyMs = null) else base
                    }
                }
            }
            val ms = nowMillis() - started
            set(s.id, SourceHealth.Up(ms))
            route.copy(latencyMs = ms)
        } catch (e: TimeoutCancellationException) {
            set(s.id, SourceHealth.Down("keine Antwort")); null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            set(s.id, SourceHealth.Down(maskSecrets(e.message?.take(80) ?: "nicht erreichbar"))); null
        }
    }

    fun markDown(id: String, reason: String) = set(id, SourceHealth.Down(reason))

    private companion object { const val TIMEOUT_MS = 6_000L }
}

/** Minimal Jellyfin/Emby client: finds a title by its TMDB id and returns a stream address. */
class MediaServer(private val http: HttpClient, private val base: String, private val key: String) {
    private suspend fun items(path: String, vararg p: Pair<String, String>): List<JsonObject> {
        val resp = http.get("$base/$path") {
            header("X-Emby-Token", key)
            p.forEach { (k, v) -> parameter(k, v) }
        }
        if (!resp.status.isSuccess()) throw SyncException("HTTP ${resp.status.value}")
        return (LenientJson.parseToJsonElement(resp.bodyAsText()).jsonObject["Items"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    }

    suspend fun find(t: PlayTarget): String? {
        val tv = t.media.type == "tv"
        val hits = items(
            "Items", "Recursive" to "true", "IncludeItemTypes" to if (tv) "Series" else "Movie",
            "SearchTerm" to t.media.title, "Fields" to "ProviderIds", "Limit" to "25"
        )
        val item = hits.firstOrNull { tmdbId(it) == "${t.media.id}" } ?: return null
        val id = item.str("Id") ?: return null
        val playId = if (!tv) id else items("Shows/$id/Episodes", "Season" to "${t.season}", "Fields" to "ProviderIds")
            .firstOrNull { (it["IndexNumber"] as? JsonPrimitive)?.intOrNull == t.episode }?.str("Id") ?: return null
        return "$base/Videos/$playId/stream.mp4?static=true&api_key=$key"
    }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.content
    private fun tmdbId(o: JsonObject): String? = (o["ProviderIds"] as? JsonObject)?.entries?.firstOrNull { it.key.equals("tmdb", true) }?.let { (it.value as? JsonPrimitive)?.content }
}
