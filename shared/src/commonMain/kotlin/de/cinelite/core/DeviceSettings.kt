package de.cinelite.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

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
    val notified: Map<String, String> = emptyMap()
)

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
