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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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
 * Picks the first source in priority order that can play a title. Play never waits for a check it can avoid:
 * [warm] runs them while the title page is open, a web player opens right away and is replaced if it fails,
 * and a source that was down a moment ago goes to the end of the line.
 */
class SourceRouter(
    private val http: HttpClient,
    private val scope: CoroutineScope,
    private val sources: () -> List<SourceConfig>,
    private val token: (String) -> String?,
    private val options: (Long) -> EmbedOptions,
    /** Ids to try before the others, best first. */
    private val preferred: (PlayTarget) -> List<String> = { emptyList() }
) {
    private val _health = MutableStateFlow<Map<String, SourceHealth>>(emptyMap())
    val health: StateFlow<Map<String, SourceHealth>> = _health.asStateFlow()

    /** Time of the last finished check, per server for web players and per title for everything else. */
    private val checked = MutableStateFlow<Map<String, Long>>(emptyMap())
    /** Stream addresses found during this session. */
    private val streams = MutableStateFlow<Map<String, Route>>(emptyMap())

    fun enabled(): List<SourceConfig> = sources().filter { it.enabled }

    private fun set(id: String, h: SourceHealth) = _health.update { it + (id to h) }

    private fun slot(s: SourceConfig, t: PlayTarget) = "${s.id}|${s.url}|" + if (s.kind == SourceKind.EMBED) "" else "${t.media.key}:${t.season}:${t.episode}"
    private fun fresh(s: SourceConfig, t: PlayTarget) = nowMillis() - (checked.value[slot(s, t)] ?: 0L) < KEEP_MS

    private fun embedRoute(s: SourceConfig, t: PlayTarget, latency: Long? = (_health.value[s.id] as? SourceHealth.Up)?.latencyMs) =
        Route(s, Embed.url(s.url, t, options(t.startSeconds)), native = false, latencyMs = latency)

    /** Remembered sources, then the order of the list; whatever failed within the last minutes comes last. */
    private fun candidates(t: PlayTarget, skip: Set<String>): List<SourceConfig> {
        val first = preferred(t)
        return enabled().filter { it.id !in skip }.sortedWith(
            compareBy({ _health.value[it.id] is SourceHealth.Down && fresh(it, t) }, { s -> first.indexOf(s.id).let { if (it < 0) first.size else it } })
        )
    }

    /** This source and no other; null if it does not have the title. */
    suspend fun use(id: String, t: PlayTarget): Route? =
        enabled().firstOrNull { it.id == id }?.let { if (it.kind == SourceKind.EMBED) embedRoute(it, t) else check(it, t) }

    /** The route that needs no request: the first web player, or a stream address [warm] has already found. */
    fun immediate(t: PlayTarget, skip: Set<String> = emptySet()): Route? {
        val s = candidates(t, skip).firstOrNull() ?: return null
        return streams.value[slot(s, t)]?.takeIf { fresh(s, t) } ?: if (s.kind == SourceKind.EMBED) embedRoute(s, t) else null
    }

    /** Checks in the background what [t] could play on, so that Play has the answer already. */
    fun warm(t: PlayTarget) {
        val list = enabled()
        if (list.size == 1 && list[0].kind == SourceKind.EMBED) return
        list.filterNot { fresh(it, t) || _health.value[it.id] == SourceHealth.Checking }.forEach { s -> scope.launch { check(s, t) } }
    }

    suspend fun pick(t: PlayTarget, skip: Set<String> = emptySet()): Route? {
        val list = candidates(t, skip)
        if (list.singleOrNull()?.kind == SourceKind.EMBED) return embedRoute(list[0], t)
        val answers = Channel<Pair<Int, Route?>>(Channel.UNLIMITED)
        list.forEachIndexed { i, s -> scope.launch { answers.send(i to check(s, t)) } }
        val found = arrayOfNulls<Route>(list.size)
        val done = BooleanArray(list.size)
        var until = 0L
        while (!done.all { it }) {
            val (i, r) = (if (until == 0L) answers.receive() else withTimeoutOrNull(until - nowMillis()) { answers.receive() }) ?: break
            found[i] = r; done[i] = true
            val best = found.indexOfFirst { it != null }
            if (best < 0) continue
            if ((0 until best).all { done[it] }) return found[best]
            // One source is ready: the ones ranked above it get a moment, not the whole time-out.
            if (until == 0L) until = nowMillis() + GRACE_MS
        }
        // Some web players refuse the plain check but work in a browser, so the first one still gets its chance.
        return found.firstOrNull { it != null } ?: list.firstOrNull { it.kind == SourceKind.EMBED }?.let { embedRoute(it, t, null) }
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
            finish(s, t, SourceHealth.Up(ms))
            route.copy(latencyMs = ms).also { r -> if (r.native && s.kind != SourceKind.EMBED) streams.update { (if (it.size > 60) emptyMap() else it) + (slot(s, t) to r) } }
        } catch (e: TimeoutCancellationException) {
            finish(s, t, SourceHealth.Down("keine Antwort")); null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            finish(s, t, SourceHealth.Down(maskSecrets(e.message?.take(80) ?: "nicht erreichbar"))); null
        }
    }

    private fun finish(s: SourceConfig, t: PlayTarget, h: SourceHealth) {
        checked.update { (if (it.size > 200) emptyMap() else it) + (slot(s, t) to nowMillis()) }
        set(s.id, h)
    }

    /** The player gave up on this source: the next title starts with another one. */
    fun markDown(id: String, reason: String, t: PlayTarget) {
        sources().firstOrNull { it.id == id }?.let { s -> streams.update { it - slot(s, t) }; finish(s, t, SourceHealth.Down(reason)) }
    }

    private companion object {
        const val TIMEOUT_MS = 4_000L
        const val GRACE_MS = 700L
        const val KEEP_MS = 5 * 60_000L
    }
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
