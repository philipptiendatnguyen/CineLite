package de.cinelite.core

import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface SyncStatus {
    data object Off : SyncStatus
    data object Idle : SyncStatus
    data object Running : SyncStatus
    data class Ok(val at: Long) : SyncStatus
    data class Error(val message: String, val at: Long) : SyncStatus
}

/**
 * Pull -> LWW merge -> apply -> push (only when the remote differs).
 * Triggers: app open/resume, 3 s after the last local edit, and the manual "Sync now" button.
 */
class SyncManager(
    private val library: LibraryStore,
    private val settings: DeviceSettings,
    private val secrets: SecureStore,
    private val http: HttpClient,
    private val scope: CoroutineScope
) {
    private val mutex = Mutex()
    // Initial state resolved off the main thread: configured() may read the Keystore-backed secret store.
    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Off)
    val status: StateFlow<SyncStatus> = _status.asStateFlow()
    private var lastAuto = 0L

    init {
        scope.launch { if (configured()) _status.compareAndSet(SyncStatus.Off, SyncStatus.Idle) }
        scope.launch {
            library.localEdits.debounce(DEBOUNCE_MS).collect { if (configured()) syncNow() }
        }
    }

    fun configured(): Boolean {
        val c = settings.value
        return when (c.syncBackend) {
            SyncBackendKind.GIST -> !secrets.get(Secrets.GITHUB_PAT).isNullOrBlank() && c.gistId.isNotBlank()
            SyncBackendKind.SERVER -> c.serverUrl.isNotBlank()
            else -> false
        }
    }

    private fun backend(): SyncBackend? {
        val c = settings.value
        return when (c.syncBackend) {
            SyncBackendKind.GIST -> {
                val pat = secrets.get(Secrets.GITHUB_PAT)?.takeIf { it.isNotBlank() } ?: return null
                c.gistId.takeIf { it.isNotBlank() }?.let { GistBackend(http, pat, it.trim()) }
            }
            SyncBackendKind.SERVER -> c.serverUrl.takeIf { it.isNotBlank() }?.let {
                ServerBackend(http, it, secrets.get(Secrets.SYNC_TOKEN).orEmpty())
            }
            else -> null
        }
    }

    /** App open / resume. Throttled so quick app switches don't hammer the API. */
    fun onAppResume() {
        val now = nowMillis()
        if (now - lastAuto < 15_000) return
        lastAuto = now
        scope.launch { if (configured()) syncNow() }
    }

    fun requestSync() { scope.launch { syncNow() } }

    /** Re-evaluates Off/Idle after settings changed. */
    fun refreshConfig() {
        if (_status.value !is SyncStatus.Running) _status.value = if (configured()) SyncStatus.Idle else SyncStatus.Off
    }

    suspend fun syncNow(): Boolean = mutex.withLock {
        val backend = backend() ?: run { _status.value = SyncStatus.Off; return false }
        _status.value = SyncStatus.Running
        try {
            val local = library.doc.value
            val remote = backend.pull()
            val merged = if (remote == null) local else SyncMerge.merge(local, remote)
            library.mergeIn(merged)
            val outgoing = library.doc.value
            if (remote == null || outgoing != remote) {
                backend.push(outgoing)?.let { library.mergeIn(it) }
            }
            library.flush()
            val at = nowMillis()
            settings.update { it.copy(lastSyncedAt = at) }
            _status.value = SyncStatus.Ok(at)
            true
        } catch (e: CancellationException) {
            _status.value = SyncStatus.Idle
            throw e
        } catch (e: Exception) {
            _status.value = SyncStatus.Error(e.message ?: e::class.simpleName ?: "Sync fehlgeschlagen", nowMillis())
            false
        }
    }

    /** Creates a private Gist with the current library and stores its id. */
    suspend fun createGist(): Result<String> = try {
        val pat = secrets.get(Secrets.GITHUB_PAT)?.takeIf { it.isNotBlank() }
            ?: throw SyncException("Zuerst einen GitHub-Token (Scope „gist“) eintragen.")
        val id = GistBackend.create(http, pat, library.doc.value)
        settings.update { it.copy(gistId = id, syncBackend = SyncBackendKind.GIST) }
        refreshConfig()
        Result.success(id)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    companion object { const val DEBOUNCE_MS = 3_000L }
}
