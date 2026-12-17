package de.cinelite.core

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.File
import java.util.concurrent.TimeUnit
import io.ktor.client.engine.okhttp.OkHttp

actual fun nowMillis(): Long = System.currentTimeMillis()

private val baseOkHttp: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(6, 5, TimeUnit.MINUTES))
        .retryOnConnectionFailure(true)
        .build()
}

/** API responses (TMDB sends no-cache headers) become cacheable for 5 min; stale copies serve offline/cold start. */
private object ApiCacheInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val resp = chain.proceed(chain.request())
        return if (resp.isSuccessful && chain.request().method == "GET")
            resp.newBuilder().header("Cache-Control", "public, max-age=300").removeHeader("Pragma").removeHeader("Expires").build()
        else resp
    }
}

actual fun createHttpClient(cacheDir: String?, config: HttpClientConfig<*>.() -> Unit): HttpClient =
    HttpClient(OkHttp) {
        engine {
            preconfigured = if (cacheDir == null) baseOkHttp
            else baseOkHttp.newBuilder()
                .cache(Cache(File(cacheDir), 20L * 1024 * 1024))
                .addNetworkInterceptor(ApiCacheInterceptor)
                .build()
        }
        config()
    }

/**
 * Android Keystore-backed secrets (AES-256-GCM values, AES-256-SIV keys). Self-heals a corrupted
 * keyset; falls back to private prefs only if the Keystore itself is broken.
 */
class AndroidSecureStore(context: Context) : SecureStore {
    // Lazy: Keystore + Tink init costs hundreds of ms on low-end ARM; App warms it up on Dispatchers.IO
    // so it never runs on the main thread before the first frame.
    private val prefs: SharedPreferences by lazy {
        openEncrypted(context)
            ?: run {
                context.deleteSharedPreferences(SECURE_FILE)
                openEncrypted(context)
            }
            ?: context.getSharedPreferences("keys_fallback", Context.MODE_PRIVATE)
    }

    /** Opens the encrypted store now (call from a background thread). */
    fun warmUp() { prefs }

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
