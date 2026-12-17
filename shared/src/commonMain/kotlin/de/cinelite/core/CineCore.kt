package de.cinelite.core

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Manual DI root shared by every platform: zero reflection, one instance per process. */
class CineCore(dataDir: String, val secrets: SecureStore) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val clientConfig: HttpClientConfig<*>.() -> Unit = {
        install(HttpTimeout) {
            connectTimeoutMillis = 8_000
            socketTimeoutMillis = 12_000
            requestTimeoutMillis = 20_000
        }
        expectSuccess = false
    }

    /** General client (images, sync, AniList, stream probe); shares the platform connection pool. */
    val http: HttpClient = createHttpClient(null, clientConfig)

    /** TMDB API client with a 20 MB HTTP disk cache: instant cold starts and offline fallback. */
    private val apiHttp: HttpClient = createHttpClient("$dataDir/http-cache", clientConfig)

    val settings = DeviceSettings(dataDir)
    val library = LibraryStore(dataDir, scope)
    val repo = TmdbRepository(apiHttp, key = { tmdbKey() })
    val aniList = AniListClient(http)
    val sync = SyncManager(library, settings, secrets, http, scope)

    fun tmdbKey(): String? = secrets.get(Secrets.TMDB)?.takeIf { it.isNotBlank() }

    suspend fun validateKey(raw: String): Boolean = repo.validate(raw)

    suspend fun setTmdbKey(raw: String) {
        secrets.set(Secrets.TMDB, raw.trim())
        repo.clearCache()
    }

    /** Normalized embed base URL, or null until the user configured a provider. */
    fun embedBase(): String? = Embed.normalizeBase(library.pref(PrefKeys.EMBED_BASE_URL))
    val embedBaseFlow: Flow<String?> = library.prefFlow(PrefKeys.EMBED_BASE_URL).map { Embed.normalizeBase(it) }

    fun accentHex(): String = normalizeHex(library.pref(PrefKeys.ACCENT_COLOR)) ?: DEFAULT_ACCENT
    val accentFlow: Flow<String> = library.prefFlow(PrefKeys.ACCENT_COLOR).map { normalizeHex(it) ?: DEFAULT_ACCENT }

    fun embedOptions(startSeconds: Long) = EmbedOptions(
        color = accentHex(),
        autoplayNextEpisode = settings.value.autoplayNext,
        progress = startSeconds
    )

    companion object {
        const val DEFAULT_ACCENT = "FF3B4E"
        val ACCENTS = listOf("FF3B4E", "FF8A3D", "FFC94D", "3DDC97", "3DB8FF", "8B7CFF", "FF5FA2", "F7F8FA")

        fun normalizeHex(raw: String?): String? {
            val h = raw?.trim()?.removePrefix("#")?.uppercase() ?: return null
            return h.takeIf { it.length == 6 && it.all { c -> c in '0'..'9' || c in 'A'..'F' } }
        }
    }
}
