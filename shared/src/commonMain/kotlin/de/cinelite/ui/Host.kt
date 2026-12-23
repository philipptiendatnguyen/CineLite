package de.cinelite.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier

enum class HostKind { ANDROID, IOS, DESKTOP }

/** Window/OS services the shared UI needs from each platform entry point. */
interface PlatformHost {
    val kind: HostKind
    /** Desktop: real window fullscreen; mobile: immersive landscape for the player. */
    fun setFullscreen(on: Boolean)
    fun isFullscreen(): Boolean
    /** Mobile: lock landscape + hide system bars while the player is open. */
    fun setPlayerMode(on: Boolean)
    fun openExternal(url: String)
    /** Android only: switch between TV (D-Pad) and touch UI. */
    val uiModeSwitch: ((String) -> Unit)? get() = null
    val versionName: String
    /** Hands a checked installer to the system; false if the user has to allow that first and is on the way there. */
    fun installUpdate(file: String): Boolean = false
    /** What to expect when installing; null = nothing special. */
    fun updateHint(): String? = null
    /** Opens a file chooser and returns name to text; null where the platform has no chooser. */
    val pickFiles: ((onResult: (Map<String, String>) -> Unit) -> Unit)? get() = null
    /** Offers a text file for saving or sharing. */
    val saveFile: ((name: String, text: String) -> Unit)? get() = null
    /** Asks for the notification permission where the system wants one. */
    fun askNotifications() = Unit
    /** False where no app could open a web address (many projectors have neither browser nor YouTube). */
    fun canOpen(url: String): Boolean = true
    /** Local time for the top bar, and what the connected display really offers ("4K HDR"); null shows nothing. */
    fun clock(): String? = null
    val displayFormat: String? get() = null
    /** 2.5 GB of memory or less: small picture cache, no idle motion. */
    val lowRam: Boolean get() = false

    /** Reports the time of every drawn frame in ms until the returned function is called; null = only the frame clock can tell. */
    fun watchFrames(onFrame: (Float) -> Unit): (() -> Unit)? = null
    /** Memory of this app in MB. */
    fun usedMemoryMb(): Int? = null
    /** Asks the system for spoken text; null = this device has no such service. */
    val listen: (((String) -> Unit) -> Unit)? get() = null
}

val LocalHost = staticCompositionLocalOf<PlatformHost> { error("PlatformHost not provided") }

/** Remote/keyboard shortcuts the player understands on every platform. */
enum class PlayerKey { TOGGLE, SEEK_BACK, SEEK_FORWARD, FULLSCREEN, EXIT }

/** Bridge from shared UI to the native web view (JS execution / reload). */
class EmbedController {
    internal var exec: ((String) -> Unit)? = null
    fun run(js: String) { exec?.invoke(js) }

    /** Called on the main thread when the source cannot play (page, network or media error). */
    var onFailure: ((String) -> Unit)? = null
}

@Composable
expect fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit)

/**
 * Native embed player: Android WebView (@JavascriptInterface), iOS WKWebView
 * (WKScriptMessageHandler), desktop embedded Chromium (CEF message router) with a system-browser
 * fallback. [onMessage] receives bridge JSON on the main thread; [onKey] gets shortcuts pressed
 * while the web view has keyboard focus.
 */
@Composable
expect fun PlatformEmbedPlayer(
    url: String,
    /** Plain media stream instead of a web player. */
    native: Boolean,
    startSeconds: Long,
    lockHost: String?,
    controller: EmbedController,
    onMessage: (String) -> Unit,
    onKey: (PlayerKey) -> Unit,
    modifier: Modifier
)
