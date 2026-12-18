package de.cinelite.core

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okio.ByteString.Companion.encodeUtf8

/**
 * Everything a fresh device needs. Travels only encrypted (link code, config file) or straight into the
 * one-shot setup page on the local network; missing fields leave the current value alone.
 */
@Serializable
data class ConfigBundle(
    val tmdbKey: String? = null,
    val embedUrl: String? = null,
    val sources: List<SourceConfig>? = null,
    val syncBackend: String? = null,
    val gistId: String? = null,
    val serverUrl: String? = null,
    /** [Secrets] name -> value (GitHub, sync server, Trakt, AniList, source keys). */
    val secrets: Map<String, String> = emptyMap(),
    val profiles: Map<String, ProfileEntry> = emptyMap(),
    val accent: String? = null
)

object Setup {
    private val portable = listOf(
        Secrets.GITHUB_PAT, Secrets.SYNC_TOKEN, Secrets.TRAKT_ID, Secrets.TRAKT_SECRET, Secrets.ANILIST_ID, Secrets.ANILIST_TOKEN
    )

    fun export(core: CineCore): ConfigBundle {
        val c = core.settings.value
        val list = core.sources.list()
        val keys = portable + list.map { SourceStore.tokenKey(it.id) }
        return ConfigBundle(
            tmdbKey = core.tmdbKey(), sources = list, syncBackend = c.syncBackend, gistId = c.gistId.ifBlank { null }, serverUrl = c.serverUrl.ifBlank { null },
            secrets = keys.mapNotNull { k -> core.secrets.get(k)?.let { k to it } }.toMap(),
            profiles = core.library.doc.value.profiles, accent = core.library.pref(PrefKeys.ACCENT_COLOR)
        )
    }

    /** Stores the bundle; returns an error text when a given TMDB key is refused (nothing is saved then). */
    suspend fun apply(core: CineCore, b: ConfigBundle): String? = withContext(Dispatchers.Default) {
        val key = b.tmdbKey?.trim().orEmpty()
        if (key.isNotEmpty()) {
            if (!core.validateKey(key)) return@withContext "Der TMDB-Key wurde abgelehnt, oder es besteht keine Internetverbindung."
            core.setTmdbKey(key)
        }
        if (!b.embedUrl.isNullOrBlank()) {
            val url = Embed.normalizeBase(b.embedUrl) ?: return@withContext "Die Adresse des Web-Players ist ungültig."
            core.library.setPref(PrefKeys.EMBED_BASE_URL, url)
        }
        b.secrets.forEach { (k, v) -> if ((k in portable || k.startsWith("src_")) && v.isNotBlank()) core.secrets.set(k, v) }
        b.sources?.forEach(core.sources::put)
        b.accent?.let { core.library.setPref(PrefKeys.ACCENT_COLOR, it) }
        if (b.profiles.isNotEmpty()) core.library.mergeIn(SyncDoc(profiles = b.profiles))
        core.settings.update { c ->
            val server = b.serverUrl?.trim()?.ifBlank { null } ?: c.serverUrl
            val gist = b.gistId?.trim()?.ifBlank { null } ?: c.gistId
            c.copy(
                serverUrl = server, gistId = gist,
                syncBackend = b.syncBackend ?: when {
                    !b.serverUrl.isNullOrBlank() -> SyncBackendKind.SERVER
                    !b.gistId.isNullOrBlank() -> SyncBackendKind.GIST
                    else -> c.syncBackend
                }
            )
        }
        core.sync.refreshConfig()
        if (core.sync.configured()) core.sync.requestSync()
        null
    }

    fun toFile(b: ConfigBundle, password: String): String = Sealed.seal(SyncJson.encodeToString(ConfigBundle.serializer(), b), password)
    fun fromFile(text: String, password: String): ConfigBundle? =
        Sealed.open(text, password)?.let { runCatching { SyncJson.decodeFromString(ConfigBundle.serializer(), it) }.getOrNull() }
}

/**
 * Device link through the user's own sync server. The configured device uploads its encrypted bundle under
 * an id derived from a 6-character code; the new device types the code. The server only ever sees the id
 * and ciphertext, hands the bundle out once and forgets it after ten minutes.
 */
class LinkClient(private val http: HttpClient) {
    private fun id(code: String) = Sealed.pbkdf2(code, "cinelite-link".encodeUtf8(), 20_000, 16).hex()
    private fun base(url: String) = url.trim().trimEnd('/').removeSuffix("/sync").let { if ("://" in it) it else "http://$it" }

    /** Uploads [b] and returns the code to type on the new device. */
    suspend fun offer(server: String, token: String, b: ConfigBundle): String = withContext(Dispatchers.Default) {
        val code = Codes.new(6)
        val sealed = Sealed.seal(SyncJson.encodeToString(ConfigBundle.serializer(), b), code)
        val r = http.post("${base(server)}/link/${id(code)}") {
            header(HttpHeaders.Authorization, "Bearer $token")
            contentType(ContentType.Text.Plain)
            setBody(sealed)
        }
        if (r.status == HttpStatusCode.NotFound) throw SyncException("Der Sync-Server ist zu alt. Bitte auf 1.1.0 aktualisieren.")
        if (!r.status.isSuccess()) throw SyncException("Sync-Server: HTTP ${r.status.value}.")
        code
    }

    suspend fun redeem(server: String, rawCode: String): ConfigBundle = withContext(Dispatchers.Default) {
        val code = Codes.clean(rawCode)
        if (code.length != 6) throw SyncException("Der Code hat 6 Zeichen.")
        val r = http.get("${base(server)}/link/${id(code)}")
        if (r.status == HttpStatusCode.TooManyRequests) throw SyncException("Zu viele Versuche. Bitte eine Minute warten.")
        if (r.status == HttpStatusCode.NotFound) throw SyncException("Code unbekannt, schon benutzt oder abgelaufen.")
        if (!r.status.isSuccess()) throw SyncException("Sync-Server: HTTP ${r.status.value}.")
        Setup.fromFile(r.bodyAsText(), code) ?: throw SyncException("Der Code passt nicht zu den Daten.")
    }

    /** Looks for a sync server on the same network (port 8787), so nobody has to type an address. */
    suspend fun discover(localIps: List<String>): String? = coroutineScope {
        localIps.map { it.substringBeforeLast('.') }.distinct().take(2).firstNotNullOfOrNull { net ->
            (1..254).chunked(64).firstNotNullOfOrNull { part ->
                part.map { n ->
                    async {
                        val url = "http://$net.$n:8787"
                        runCatching {
                            val r = http.get("$url/health") { timeout { connectTimeoutMillis = 600; requestTimeoutMillis = 1_200 } }
                            url.takeIf { r.status.isSuccess() && r.headers[HttpHeaders.Server].orEmpty().contains("CineLiteSync") }
                        }.getOrNull()
                    }
                }.awaitAll().firstOrNull { it != null }
            }
        }
    }

    companion object {
        /** `cinelite://setup?server=…&code=…`: carries the code only, never a key. */
        fun deepLink(server: String, code: String): String = "cinelite://setup?server=${server.encodeParam()}&code=$code"

        fun parseDeepLink(url: String): Pair<String, String>? {
            if (!url.startsWith("cinelite://setup")) return null
            val u = runCatching { Url(url.replaceFirst("cinelite://", "https://")) }.getOrNull() ?: return null
            val server = u.parameters["server"] ?: return null
            val code = u.parameters["code"]?.let(Codes::clean)?.takeIf { it.length == 6 } ?: return null
            return server to code
        }

        private fun String.encodeParam() = io.ktor.http.parametersOf("v", this).let { p ->
            io.ktor.http.URLBuilder("https://x").apply { parameters.appendAll(p) }.buildString().substringAfter("v=")
        }
    }
}
