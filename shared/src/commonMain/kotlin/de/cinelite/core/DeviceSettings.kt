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
    val legacyImported: Boolean = false
)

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
    val config: StateFlow<DeviceConfig> = _config.asStateFlow()
    val value: DeviceConfig get() = _config.value

    fun update(block: (DeviceConfig) -> DeviceConfig) {
        _config.update(block)
        runCatching { file.write(SyncJson.encodeToString(DeviceConfig.serializer(), _config.value)) }
    }
}
