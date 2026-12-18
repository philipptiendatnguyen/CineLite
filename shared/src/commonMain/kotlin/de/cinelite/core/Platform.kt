package de.cinelite.core

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig

expect fun nowMillis(): Long

/**
 * Platform HTTP client: OkHttp (Android, desktop; one shared connection pool, HTTP/2, 8 s connect /
 * 12 s read) or NSURLSession (iOS). [cacheDir] != null adds a 20 MB HTTP disk cache for API calls.
 */
expect fun createHttpClient(cacheDir: String?, config: HttpClientConfig<*>.() -> Unit): HttpClient

/** Secret storage backed by Android Keystore, Apple Keychain or Windows DPAPI / macOS Keychain. */
interface SecureStore {
    fun get(name: String): String?
    fun set(name: String, value: String?)
}

object Secrets {
    const val TMDB = "tmdb_key"
    const val GITHUB_PAT = "github_pat"
    const val SYNC_TOKEN = "sync_token"
    const val TRAKT_ID = "trakt_client_id"
    const val TRAKT_SECRET = "trakt_client_secret"
    const val TRAKT_TOKEN = "trakt_token"
    const val TRAKT_REFRESH = "trakt_refresh"
    const val TRAKT_EXPIRES = "trakt_expires"
    const val ANILIST_ID = "anilist_client_id"
    const val ANILIST_TOKEN = "anilist_token"
}

/** IPv4 addresses of this device on the local network (empty where the platform does not tell). */
expect fun localIpv4(): List<String>

/** Synced preference keys (same on every platform). */
object PrefKeys {
    const val EMBED_BASE_URL = "embedBaseUrl"
    const val ACCENT_COLOR = "accentColor"
    const val SOURCES = "sources"
}

/** TMDB v4 "API Read Access Token" (JWT) vs. classic 32-char v3 key: both are accepted. */
fun isV4Token(key: String): Boolean = key.startsWith("eyJ") && key.count { it == '.' } == 2
