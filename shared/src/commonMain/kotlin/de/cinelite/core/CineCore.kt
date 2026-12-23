package de.cinelite.core

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile

/** Manual DI root shared by every platform: zero reflection, one instance per process. */
class CineCore(private val dataDir: String, val secrets: SecureStore, update: UpdateTarget? = null) {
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
    val repo = TmdbRepository(apiHttp, key = { tmdbKey() }, lang = { settings.value.lang })
    val aniList = AniListClient(http)
    val idMap = IdMap(dataDir, http, library, aniList)
    val sync = SyncManager(library, settings, secrets, http, scope)
    val sources = SourceStore(library, secrets)
    val router = SourceRouter(http, scope, sources::list, sources::token, ::embedOptions) { t -> settings.value.run { listOfNotNull(sourceOf[t.media.key], source) } }
    val link = LinkClient(http)
    val party = PartyClient(http, scope, { settings.value.serverUrl }, { secrets.get(Secrets.SYNC_TOKEN).orEmpty() }, settings.value.deviceId)
    val trackers = TrackerSync(this, scope)
    val episodes = EpisodeTracker(this)
    val updates = Updater(update, http, settings, scope)
    val forYou = ForYou(dataDir, library, repo, scope) { settings.value.lang }
    private val hubStores = Lang.entries.associateWith { l -> HubId.entries.associateWith { id -> lazy { HubStore(dataDir, repo, scope, id, l) } } }

    /** Reads the saved page on first use; [preload] does that for all of them away from the main thread. */
    fun hub(id: HubId): HubStore = hubStores.getValue(settings.value.lang).getValue(id).value
    fun preload() {
        forYou.refresh()
        HubId.entries.forEach { hub(it) }
    }

    fun selectProfile(id: String) {
        library.selectProfile(id)
        settings.update { it.copy(activeProfile = id) }
        forYou.refresh()
        episodes.clear()
        scope.launch { delay(HubStore.QUIET_MS); if (settings.value.episodeAlerts) episodes.check() }
    }

    /** The open profile makes way for the main one, so [pin] has to be the PIN of that one. False: it is not, nothing happens. */
    fun deleteProfile(id: String, pin: String = ""): Boolean {
        if (id == library.active.value) {
            if (!Profiles.pinMatches(library.doc.value, Profiles.MAIN, pin)) return false
            selectProfile(Profiles.MAIN)
        }
        library.deleteProfile(id)
        return true
    }

    /** The title [media] really played on source [id]. [picked] by hand, it goes first for every other title as well. */
    fun rememberSource(media: String, id: String, picked: Boolean) {
        if (router.enabled().size < 2) return
        settings.update { c -> c.copy(source = if (picked) id else c.source, sourceOf = (c.sourceOf - media + (media to id)).entries.toList().takeLast(200).associate { it.toPair() }) }
    }

    /** An order set by hand counts more than what was remembered. */
    fun moveSource(id: String, by: Int) {
        sources.move(id, by)
        settings.update { it.copy(source = null, sourceOf = emptyMap()) }
    }

    private var started = false
    @Volatile private var front = false

    /** App opened or came back to the front. */
    fun onAppResume() {
        val wait = if (started) 0L else 2 * HubStore.QUIET_MS
        started = true
        front = true
        scope.launch {
            delay(wait)
            // Left again before it began: nothing may run in the background.
            if (!front) return@launch
            sync.onAppResume()
            trackers.onAppResume()
            if (settings.value.episodeAlerts) episodes.check()
            updates.auto()
        }
    }

    fun onAppPause() {
        front = false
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

    /** A profile colour wins over the general one, both win over the theme. */
    fun accentHex(): String = accentOf(library.activeProfileNow().accent, library.pref(PrefKeys.ACCENT_COLOR), settings.value.theme)
    val accentFlow: Flow<String> = combine(library.activeProfile, library.prefFlow(PrefKeys.ACCENT_COLOR), settings.config) { p, a, c -> accentOf(p.accent, a, c.theme) }
        .distinctUntilChanged()

    fun embedOptions(startSeconds: Long) = EmbedOptions(
        color = accentHex(),
        autoplayNextEpisode = settings.value.autoplayNext,
        progress = startSeconds
    )

    companion object {
        /** Stands for "the colour of the theme". */
        const val DEFAULT_ACCENT = "D4A86A"
        /** Default until 1.1; whoever kept it gets the new one. */
        private const val OLD_ACCENT = "FF3B4E"
        val ACCENTS = listOf(DEFAULT_ACCENT, "C98A62", "B7A97A", "8FAE8B", "86A3B8", "B98A97", "F5F1E8")

        internal fun accentOf(profile: String?, general: String?, theme: ThemeId = ThemeId.GOLD): String =
            listOf(profile, general).firstNotNullOfOrNull { c -> normalizeHex(c)?.takeIf { it != OLD_ACCENT && it != DEFAULT_ACCENT } } ?: theme.accent

        fun normalizeHex(raw: String?): String? {
            val h = raw?.trim()?.removePrefix("#")?.uppercase() ?: return null
            return h.takeIf { it.length == 6 && it.all { c -> c in '0'..'9' || c in 'A'..'F' } }
        }
    }
}
