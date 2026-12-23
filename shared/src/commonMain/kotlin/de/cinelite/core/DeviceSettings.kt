package de.cinelite.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

/** Colour themes; [accent] applies until a profile picks a colour of its own. */
enum class ThemeId(val label: String, val accent: String) { GOLD("Obsidian Gold", "D4A86A"), TEAL("Midnight Teal", "4CC3D9") }

/** Language of titles, texts and pictures from TMDB; the app itself speaks German. */
enum class Lang(val label: String, val code: String) { DE("Deutsch", "de-DE"), EN("Englisch", "en-US") }

/**
 * What the interface may cost: [scale] of the focused card, [rotate] lets the hero turn by itself, [ahead] is the
 * number of rows composed before anyone gets there.
 */
enum class Quality(val label: String, val scale: Float, val rotate: Boolean, val ahead: Int) {
    PERFORMANCE("Leistung", 1.02f, false, 1), BALANCED("Ausgewogen", 1.04f, true, 1), CINEMATIC("Kino", 1.06f, true, 2);

    companion object {
        /** [choice] null = automatic. */
        fun of(choice: String?, lowRam: Boolean): Quality = entries.firstOrNull { it.name == choice } ?: if (lowRam) PERFORMANCE else BALANCED

        /** Up to 2.5 GB is shared with the system, the video decoder and the web player. */
        fun isLowRam(totalBytes: Long, flagged: Boolean): Boolean = flagged || totalBytes in 1..2_684_354_560L
    }
}

/** Per-device, non-synced settings (secrets live in [SecureStore], never here). */
@Serializable
data class DeviceConfig(
    val syncBackend: String = SyncBackendKind.OFF,
    val gistId: String = "",
    val serverUrl: String = "",
    val autoplayNext: Boolean = true,
    val lastSyncedAt: Long = 0,
    /** Android only: auto | tv | touch. */
    val uiMode: String = "auto",
    val legacyImported: Boolean = false,
    val deviceId: String = "",
    /** A TMDB key is stored (the key itself stays in [SecureStore]). */
    val hasKey: Boolean = false,
    val activeProfile: String = Profiles.MAIN,
    /** Ask "Wer schaut?" on start; only does so when a second profile is in use. */
    val askProfile: Boolean = true,
    /** Profile whose library is linked with Trakt / AniList. */
    val trackerProfile: String = Profiles.MAIN,
    /** Distance to the picture edge in dp, set once per TV or projector. */
    val overscan: Overscan = Overscan(),
    /** TV: the one-time picture frame step was shown. */
    val overscanDone: Boolean = false,
    /** Darkening 0..70 % and warm tint 0..60 %, drawn over the whole picture. */
    val dim: Int = 0,
    val warm: Int = 0,
    val nightAudio: Int = NightAudio.OFF,
    val skipIntro: Boolean = true,
    val manualSkipSeconds: Int = 85,
    val episodeAlerts: Boolean = true,
    /** mediaKey -> "season:episode" that was already announced. */
    val notified: Map<String, String> = emptyMap(),
    /** A [Quality] name; null = chosen by the memory of the device. */
    val quality: String? = null,
    /** Profile id -> [ThemeId] and [Lang] name. */
    val themes: Map<String, String> = emptyMap(),
    val langs: Map<String, String> = emptyMap(),
    /** "movie" / "tv" -> the last choice on the page Kategorien, and which of the two was open. */
    val filters: Map<String, BrowseFilter> = emptyMap(),
    val browseType: String = "movie",
    /** Profile id -> what was searched for last, newest first. */
    val searches: Map<String, List<String>> = emptyMap(),
    /** Id of the playback source someone picked in the player, and per [Media.key] the one that played last; both are tried first. */
    val source: String? = null,
    val sourceOf: Map<String, String> = emptyMap(),
    /** Look for new versions and fetch them by itself; when GitHub answered last, and the newer version it named. */
    val autoUpdate: Boolean = true,
    val updateCheckedAt: Long = 0,
    val update: Update? = null,
    /** Versions someone was asked about, and one they do not want. */
    val updateAnswered: String = "",
    val updateSkipped: String = "",
    /** Frame times and memory on screen (hidden switch). */
    val telemetry: Boolean = false
) {
    val theme: ThemeId get() = ThemeId.entries.firstOrNull { it.name == themes[activeProfile] } ?: ThemeId.GOLD
    val lang: Lang get() = Lang.entries.firstOrNull { it.name == langs[activeProfile] } ?: Lang.DE
}

@Serializable
data class Overscan(val left: Int = 48, val top: Int = 28, val right: Int = 48, val bottom: Int = 28)

object NightAudio {
    const val OFF = 0
    /** Quiet speech up, loud effects down. */
    const val NIGHT = 1
    /** Adds presence around the voice. */
    const val DIALOGUE = 2

    fun label(mode: Int) = when (mode) { NIGHT -> "Nachtmodus"; DIALOGUE -> "Dialoge"; else -> "Normal" }
}

object SyncBackendKind {
    const val OFF = "off"
    const val GIST = "gist"
    const val SERVER = "server"
}

class DeviceSettings(dir: String) {
    private val file = JsonFile(dir, "device.json")
    private val _config = MutableStateFlow(
        file.read()?.let { runCatching { SyncJson.decodeFromString(DeviceConfig.serializer(), it) }.getOrNull() } ?: DeviceConfig()
    )
    init {
        if (_config.value.deviceId.isEmpty()) update { it.copy(deviceId = Codes.new(10)) }
    }

    val config: StateFlow<DeviceConfig> = _config.asStateFlow()
    val value: DeviceConfig get() = _config.value

    fun update(block: (DeviceConfig) -> DeviceConfig) {
        _config.update(block)
        runCatching { file.write(SyncJson.encodeToString(DeviceConfig.serializer(), _config.value)) }
    }
}
