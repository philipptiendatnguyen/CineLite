package de.cinelite.core

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Manual DI root shared by every platform: zero reflection, one instance per process. */
class CineCore(private val dataDir: String, val secrets: SecureStore) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** For page models: their state is only written on the main thread. Network calls leave it by themselves. */
    val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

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
    val library = LibraryStore(dataDir, scope, settings.value.activeProfile)
    val repo = TmdbRepository(apiHttp, key = { tmdbKey() })
    val aniList = AniListClient(http)
    val idMap = IdMap(dataDir, http, library, aniList)
    val sync = SyncManager(library, settings, secrets, http, scope)
    val sources = SourceStore(library, secrets)
    val router = SourceRouter(http, scope, sources::list, sources::token, ::embedOptions)
    val link = LinkClient(http)
    val party = PartyClient(http, scope, { settings.value.serverUrl }, { secrets.get(Secrets.SYNC_TOKEN).orEmpty() }, settings.value.deviceId)
    val trackers = TrackerSync(this, scope)
    val episodes = EpisodeTracker(this)
    private val hubStores = HubId.entries.associateWith { id -> lazy { HubStore(dataDir, repo, scope, id) } }

    /** Reads the saved page on first use; [preload] does that for all of them away from the main thread. */
    fun hub(id: HubId): HubStore = hubStores.getValue(id).value
    fun preload() = HubId.entries.forEach { hub(it) }

    /** Set by the app: gets the platform's player ready for a web address. */
    var warmPlayer: ((String) -> Unit)? = null

    /** Someone is about to press Play: checks the sources and warms the player, all in the background. */
    fun prepare(t: PlayTarget) {
        router.warm(t)
        router.immediate(t)?.takeIf { !it.native }?.let { warmPlayer?.invoke(it.url) }
    }

    fun selectProfile(id: String) {
        library.selectProfile(id)
        settings.update { it.copy(activeProfile = id) }
    }

    /** App opened or came back to the front. */
    fun onAppResume() {
        sync.onAppResume()
        trackers.onAppResume()
        scope.launch { if (settings.value.episodeAlerts) episodes.check() }
    }

    fun onAppPause() {
        library.flush()
        sync.onAppPause()
    }

    fun tmdbKey(): String? = secrets.get(Secrets.TMDB)?.takeIf { it.isNotBlank() }

    /** Whether the setup is done, without opening the key store: that takes hundreds of ms on a projector. */
    fun ready(): Boolean = settings.value.hasKey || verifyKey()

    /** Reads the key store and corrects the remembered answer. */
    fun verifyKey(): Boolean = (tmdbKey() != null).also { on -> if (on != settings.value.hasKey) settings.update { it.copy(hasKey = on) } }

    suspend fun validateKey(raw: String): Boolean = repo.validate(raw)

    suspend fun setTmdbKey(raw: String) {
        secrets.set(Secrets.TMDB, raw.trim())
        verifyKey()
        repo.clearCache()
    }

    /** Normalized embed base URL, or null until the user configured a provider. */
    fun embedBase(): String? = Embed.normalizeBase(library.pref(PrefKeys.EMBED_BASE_URL))
    val embedBaseFlow: Flow<String?> = library.prefFlow(PrefKeys.EMBED_BASE_URL).map { Embed.normalizeBase(it) }

    /** A profile colour wins over the general one. */
    fun accentHex(): String = accentOf(library.activeProfileNow().accent, library.pref(PrefKeys.ACCENT_COLOR))
    val accentFlow: Flow<String> = combine(library.activeProfile, library.prefFlow(PrefKeys.ACCENT_COLOR)) { p, a -> accentOf(p.accent, a) }
        .distinctUntilChanged()

    fun embedOptions(startSeconds: Long) = EmbedOptions(
        color = accentHex(),
        autoplayNextEpisode = settings.value.autoplayNext,
        progress = startSeconds
    )

    companion object {
        const val DEFAULT_ACCENT = "D4A86A"
        /** Default until 1.1; whoever kept it gets the new one. */
        private const val OLD_ACCENT = "FF3B4E"
        val ACCENTS = listOf(DEFAULT_ACCENT, "C98A62", "B7A97A", "8FAE8B", "86A3B8", "B98A97", "F5F1E8")

        internal fun accentOf(profile: String?, general: String?): String =
            listOf(profile, general).firstNotNullOfOrNull { c -> normalizeHex(c)?.takeIf { it != OLD_ACCENT } } ?: DEFAULT_ACCENT

        fun normalizeHex(raw: String?): String? {
            val h = raw?.trim()?.removePrefix("#")?.uppercase() ?: return null
            return h.takeIf { it.length == 6 && it.all { c -> c in '0'..'9' || c in 'A'..'F' } }
        }
    }
}
