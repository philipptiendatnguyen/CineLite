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
}

/** Synced preference keys (same on every platform). */
object PrefKeys {
    const val EMBED_BASE_URL = "embedBaseUrl"
    const val ACCENT_COLOR = "accentColor"
}

/** TMDB v4 "API Read Access Token" (JWT) vs. classic 32-char v3 key: both are accepted. */
fun isV4Token(key: String): Boolean = key.startsWith("eyJ") && key.count { it == '.' } == 2
