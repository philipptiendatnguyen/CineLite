package de.cinelite.core

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.okhttp.OkHttp

actual fun nowMillis(): Long = System.currentTimeMillis()

actual fun httpEngine(): HttpClientEngineFactory<*> = OkHttp

/**
 * Android Keystore-backed secrets (AES-256-GCM values, AES-256-SIV keys). Self-heals a corrupted
 * keyset; falls back to private prefs only if the Keystore itself is broken.
 */
class AndroidSecureStore(context: Context) : SecureStore {
    private val prefs: SharedPreferences = openEncrypted(context)
        ?: run {
            context.deleteSharedPreferences(SECURE_FILE)
            openEncrypted(context)
        }
        ?: context.getSharedPreferences("keys_fallback", Context.MODE_PRIVATE)

    // "tmdb" keeps keys entered before the multi-platform release readable.
    private fun slot(name: String) = if (name == Secrets.TMDB) "tmdb" else name

    override fun get(name: String): String? = prefs.getString(slot(name), null)?.takeIf { it.isNotBlank() }

    override fun set(name: String, value: String?) {
        prefs.edit().apply {
            if (value.isNullOrBlank()) remove(slot(name)) else putString(slot(name), value.trim())
        }.apply()
    }

    private fun openEncrypted(context: Context): SharedPreferences? = runCatching {
        val mk = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context, SECURE_FILE, mk,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        ).also { it.getString("tmdb", null) } // force a decrypt to detect a broken keyset early
    }.getOrNull()

    private companion object { const val SECURE_FILE = "secure_keys" }
}
