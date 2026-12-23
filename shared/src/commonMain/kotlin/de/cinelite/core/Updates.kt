package de.cinelite.core

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okio.HashingSink
import okio.blackholeSink
import okio.buffer

/** The installed [version] and the [file] of a release that replaces it; it is kept in [dir]. [dir] null: the system installs nothing from here (iPhone). */
class UpdateTarget(val version: String, val file: String, val dir: String?)

/** A newer version. */
@Serializable
data class Update(val version: String, val url: String, val sha256: String, val size: Long) {
    val page: String get() = "${Updater.RELEASES}/tag/v$version"
}

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    /** Nothing newer; only said after a check by hand. */
    data object Current : UpdateState
    data class Found(val update: Update) : UpdateState
    data class Loading(val update: Update, val percent: Int) : UpdateState
    /** Downloaded and identical to what GitHub published. */
    data class Ready(val update: Update) : UpdateState
    data class Failed(val text: String) : UpdateState
}

@Serializable
internal class GhRelease(@SerialName("tag_name") val tag: String = "", val draft: Boolean = false, val prerelease: Boolean = false, val assets: List<GhAsset> = emptyList())

@Serializable
internal class GhAsset(val name: String = "", val size: Long = 0, val digest: String? = null, @SerialName("browser_download_url") val url: String = "")

private val SemVer = Regex("""v?(\d{1,9})\.(\d{1,9})\.(\d{1,9})(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?""")

/** Semantic versioning: above 0 if [a] is newer than [b], null if one of them is no version. */
internal fun compareVersions(a: String, b: String): Int? {
    val (x, y) = listOf(a, b).map { SemVer.matchEntire(it)?.groupValues ?: return null }
    for (i in 1..3) x[i].toInt().compareTo(y[i].toInt()).let { if (it != 0) return it }
    // 1.3.0 is newer than 1.3.0-beta.
    if (x[4].isEmpty() || y[4].isEmpty()) return y[4].length.compareTo(x[4].length)
    val p = x[4].split('.')
    val q = y[4].split('.')
    p.zip(q).forEach { (s, t) ->
        val m = s.toLongOrNull()
        val n = t.toLongOrNull()
        val c = if (m != null && n != null) m.compareTo(n) else if (m != null) -1 else if (n != null) 1 else s.compareTo(t)
        if (c != 0) return c
    }
    return p.size.compareTo(q.size)
}

/** The [file] of this release; null without a checksum or if it lies anywhere but in the releases of CineLite. */
internal fun GhRelease.update(file: String): Update? {
    val a = assets.firstOrNull { it.name == file } ?: return null
    val sum = a.digest?.lowercase()?.takeIf { Regex("sha256:[0-9a-f]{64}").matches(it) } ?: return null
    if (!a.url.startsWith("${Updater.RELEASES}/download/")) return null
    return Update(tag.removePrefix("v"), a.url, sum.removePrefix("sha256:"), a.size)
}

internal fun sha256(file: Path): String {
    val hash = HashingSink.sha256(blackholeSink())
    val out = hash.buffer()
    val chunk = ByteArray(64 * 1024)
    SystemFileSystem.source(file).buffered().use { s ->
        while (true) {
            val n = s.readAtMostTo(chunk)
            if (n < 0) break
            out.write(chunk, 0, n)
        }
    }
    out.flush()
    return hash.hash.hex()
}

/**
 * Looks for a newer release on GitHub and fetches its installer. By itself at most every twelve hours, without a word
 * about failures; [check] and [load] are the same by hand and say in [state] what came out.
 */
class Updater(private val target: UpdateTarget?, private val http: HttpClient, private val settings: DeviceSettings, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()
    val supported: Boolean get() = target != null
    val installs: Boolean get() = target?.dir != null

    /** The version to ask about once: ready to install, or just found where the system does not let the app install it. */
    val offer: Flow<Update?> = combine(state, settings.config) { s, c ->
        val u = if (installs) (s as? UpdateState.Ready)?.update else (s as? UpdateState.Found)?.update
        u?.takeIf { c.autoUpdate && it.version != c.updateAnswered }
    }.distinctUntilChanged()

    private val busy = Mutex()
    private var tidied = false
    /** Version whose download failed on its own; the next try is up to the user or the next start. */
    private var tried: String? = null

    private suspend fun alone(block: suspend (UpdateTarget) -> Unit) {
        if (target == null || !busy.tryLock()) return
        try { block(target) } finally { busy.unlock() }
    }

    suspend fun auto() = alone { t ->
        if (!tidied) { tidied = true; tidy(t) }
        if (!settings.value.autoUpdate) return@alone
        // A clock that was set back counts as due.
        if (nowMillis() - settings.value.updateCheckedAt !in 0..<EVERY_MS) ask(t, byHand = false)
        settings.value.update?.let { fetch(t, it, byHand = false) }
    }

    fun check() { scope.launch { alone { t -> if (ask(t, byHand = true)) settings.value.update?.let { u -> if (settings.value.autoUpdate) fetch(t, u, byHand = true) else show(t, u) } } } }

    fun load(u: Update) { scope.launch { alone { t -> fetch(t, u, byHand = true) } } }

    /** The question was answered; it is not asked again for this version. [skip]: nor is it fetched again by itself. */
    fun answered(u: Update, skip: Boolean = false) {
        settings.update { if (skip) it.copy(updateAnswered = u.version, updateSkipped = u.version, update = null) else it.copy(updateAnswered = u.version) }
        if (!skip) return
        _state.value = UpdateState.Idle
        target?.path(u)?.let(::delete)
    }

    /** Path of the installer, compared with the published checksum once more right before it runs. */
    suspend fun installer(u: Update): String? = withContext(Dispatchers.Default) {
        val f = target?.path(u) ?: return@withContext null
        if (runCatching { sha256(f) }.getOrNull() == u.sha256) return@withContext f.toString()
        delete(f)
        _state.value = UpdateState.Failed("Die geladene Datei fehlt oder ist beschädigt. Suche noch einmal nach Updates.")
        null
    }

    /** True if GitHub knows a newer version for this device; it is in the settings then. */
    private suspend fun ask(t: UpdateTarget, byHand: Boolean): Boolean {
        fun end(s: UpdateState): Boolean { if (byHand) _state.value = s; return false }
        if (byHand) _state.value = UpdateState.Checking
        val answer = try {
            val r = http.get(LATEST) { header(HttpHeaders.Accept, "application/vnd.github+json"); header(HttpHeaders.UserAgent, "CineLite") }
            r.status to r.bodyAsText()
        } catch (e: CancellationException) { throw e } catch (e: Exception) { return end(UpdateState.Failed("Keine Verbindung zu GitHub.")) }
        // Any answer counts, also a refusal: asking again at once would only prolong it.
        settings.update { it.copy(updateCheckedAt = nowMillis()) }
        when (answer.first) {
            HttpStatusCode.OK -> Unit
            HttpStatusCode.Forbidden, HttpStatusCode.TooManyRequests -> return end(UpdateState.Failed("GitHub nimmt gerade keine Anfragen an. Versuche es später noch einmal."))
            else -> return end(UpdateState.Failed("GitHub antwortet mit Fehler ${answer.first.value}."))
        }
        val r = runCatching { LenientJson.decodeFromString(GhRelease.serializer(), answer.second) }.getOrNull() ?: return end(UpdateState.Failed("GitHub antwortet anders als erwartet."))
        if (r.draft || r.prerelease || (compareVersions(r.tag, t.version) ?: 0) <= 0) {
            settings.update { it.copy(update = null) }
            return end(UpdateState.Current)
        }
        val u = r.update(t.file) ?: return end(UpdateState.Failed("Version ${r.tag.removePrefix("v")} ist da, aber noch ohne geprüfte Datei für dieses Gerät."))
        if (!byHand && u.version == settings.value.updateSkipped) return false
        settings.update { it.copy(update = u, updateSkipped = "") }
        return true
    }

    /** What can be done about [u] right now. */
    private fun show(t: UpdateTarget, u: Update) { _state.value = if (t.path(u)?.let(SystemFileSystem::exists) == true) UpdateState.Ready(u) else UpdateState.Found(u) }

    private suspend fun fetch(t: UpdateTarget, u: Update, byHand: Boolean) {
        val file = t.path(u)
        if (file == null || SystemFileSystem.exists(file) || (!byHand && tried == u.version)) return show(t, u)
        tried = u.version
        _state.value = UpdateState.Loading(u, 0)
        val part = Path(file.parent!!, "${file.name}.part")
        try {
            SystemFileSystem.createDirectories(file.parent!!)
            http.prepareGet(u.url) { timeout { requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS; socketTimeoutMillis = 30_000 } }.execute { r ->
                check(r.status == HttpStatusCode.OK) { "HTTP ${r.status.value}" }
                val body = r.bodyAsChannel()
                val chunk = ByteArray(64 * 1024)
                var done = 0L
                SystemFileSystem.sink(part).buffered().use { out ->
                    while (true) {
                        val n = body.readAvailable(chunk)
                        if (n < 0) break
                        done += n
                        check(done <= u.size) { "longer than published" }
                        out.write(chunk, 0, n)
                        _state.value = UpdateState.Loading(u, (done * 100 / u.size).toInt())
                    }
                }
            }
            if (sha256(part) == u.sha256) {
                SystemFileSystem.atomicMove(part, file)
                _state.value = UpdateState.Ready(u)
            } else {
                delete(part)
                settings.update { it.copy(update = null) }
                _state.value = if (byHand) UpdateState.Failed("Die Prüfsumme stimmt nicht. Die Datei wurde gelöscht.") else UpdateState.Idle
            }
        } catch (e: Exception) {
            delete(part)
            _state.value = if (byHand && e !is CancellationException) UpdateState.Failed("Der Download ist abgebrochen. Versuche es noch einmal.") else UpdateState.Found(u)
            if (e is CancellationException) throw e
        }
    }

    /** Once per start: installers of versions that are installed by now, and what an interrupted download left. */
    private fun tidy(t: UpdateTarget) {
        settings.value.update?.let { u -> if ((compareVersions(u.version, t.version) ?: 0) <= 0) settings.update { it.copy(update = null) } }
        val keep = settings.value.update?.let { t.path(it) }?.name
        runCatching { SystemFileSystem.list(Path(t.dir ?: return)).forEach { if (it.name != keep) delete(it) } }
    }

    private fun UpdateTarget.path(u: Update): Path? = dir?.let { Path(it, "${u.version}-$file") }
    private fun delete(p: Path) { runCatching { SystemFileSystem.delete(p, mustExist = false) } }

    companion object {
        const val RELEASES = "https://github.com/philipptiendatnguyen/CineLite/releases"
        private const val LATEST = "https://api.github.com/repos/philipptiendatnguyen/CineLite/releases/latest"
        internal const val EVERY_MS = 12 * 60 * 60_000L
    }
}
