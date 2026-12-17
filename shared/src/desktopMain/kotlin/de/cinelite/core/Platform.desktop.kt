package de.cinelite.core

import com.sun.jna.platform.win32.Crypt32Util
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit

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

enum class DesktopOs { WINDOWS, MAC, LINUX }

val desktopOs: DesktopOs = System.getProperty("os.name").lowercase().let {
    when {
        it.contains("win") -> DesktopOs.WINDOWS
        it.contains("mac") || it.contains("darwin") -> DesktopOs.MAC
        else -> DesktopOs.LINUX
    }
}

/** %APPDATA%\CineLite, ~/Library/Application Support/CineLite or ~/.local/share/cinelite. */
fun desktopDataDir(): String {
    val home = System.getProperty("user.home")
    val dir = when (desktopOs) {
        DesktopOs.WINDOWS -> File(System.getenv("APPDATA") ?: "$home\\AppData\\Roaming", "CineLite")
        DesktopOs.MAC -> File(home, "Library/Application Support/CineLite")
        DesktopOs.LINUX -> File(System.getenv("XDG_DATA_HOME") ?: "$home/.local/share", "cinelite")
    }
    dir.mkdirs()
    return dir.absolutePath
}

/**
 * Windows: DPAPI (CryptProtectData, bound to the user account) in secrets.dat.
 * macOS: login Keychain via /usr/bin/security. Linux: owner-only file.
 */
class DesktopSecureStore(dataDir: String) : SecureStore {
    private val file = File(dataDir, "secrets.dat")
    private val mapSer = MapSerializer(String.serializer(), String.serializer())
    private val lock = Any()

    override fun get(name: String): String? = when (desktopOs) {
        DesktopOs.MAC -> keychainGetDecoded(name)
        else -> synchronized(lock) { readMap()[name] }
    }?.takeIf { it.isNotBlank() }

    override fun set(name: String, value: String?) {
        when (desktopOs) {
            DesktopOs.MAC -> if (value.isNullOrBlank()) keychainDelete(name) else keychainSet(name, value.trim())
            else -> synchronized(lock) {
                val m = readMap().toMutableMap()
                if (value.isNullOrBlank()) m.remove(name) else m[name] = value.trim()
                writeMap(m)
            }
        }
    }

    private fun readMap(): Map<String, String> = runCatching {
        if (!file.exists()) return emptyMap()
        val bytes = file.readBytes()
        val plain = if (desktopOs == DesktopOs.WINDOWS) Crypt32Util.cryptUnprotectData(bytes) else bytes
        SyncJson.decodeFromString(mapSer, plain.decodeToString())
    }.getOrDefault(emptyMap())

    private fun writeMap(m: Map<String, String>) {
        val plain = SyncJson.encodeToString(mapSer, m).encodeToByteArray()
        val out = if (desktopOs == DesktopOs.WINDOWS) Crypt32Util.cryptProtectData(plain) else plain
        val tmp = File(file.parentFile, "secrets.tmp")
        tmp.writeBytes(out)
        if (desktopOs == DesktopOs.LINUX) {
            tmp.setReadable(false, false); tmp.setReadable(true, true)
            tmp.setWritable(false, false); tmp.setWritable(true, true)
        }
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    // macOS Keychain ----------------------------------------------------------------------------

    private fun run(vararg args: String, stdin: String? = null): Pair<Int, String> {
        val p = ProcessBuilder(*args).redirectErrorStream(false).start()
        stdin?.let { p.outputStream.use { o -> o.write(it.toByteArray()) } } ?: p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(10, TimeUnit.SECONDS)
        return p.exitValue() to out
    }

    private fun keychainGet(name: String): String? = runCatching {
        val (code, out) = run("/usr/bin/security", "find-generic-password", "-s", SERVICE, "-a", name, "-w")
        if (code == 0) out.trimEnd('\n') else null
    }.getOrNull()

    private fun keychainSet(name: String, value: String) {
        // Stored base64 so the secret never contains shell/argv-sensitive characters.
        val enc = "b64:" + Base64.getEncoder().encodeToString(value.toByteArray())
        runCatching { run("/usr/bin/security", "add-generic-password", "-U", "-s", SERVICE, "-a", name, "-w", enc) }
    }

    private fun keychainDelete(name: String) {
        runCatching { run("/usr/bin/security", "delete-generic-password", "-s", SERVICE, "-a", name) }
    }

    private fun decodeKeychain(v: String?): String? =
        if (v != null && v.startsWith("b64:")) String(Base64.getDecoder().decode(v.removePrefix("b64:"))) else v

    private fun keychainGetDecoded(name: String) = decodeKeychain(keychainGet(name))

    private companion object { const val SERVICE = "de.cinelite.app" }
}
