package de.cinelite.core

import io.ktor.client.engine.HttpClientEngineFactory

expect fun nowMillis(): Long

/** Platform HTTP engine: OkHttp (Android, desktop) or NSURLSession (iOS). */
expect fun httpEngine(): HttpClientEngineFactory<*>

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
