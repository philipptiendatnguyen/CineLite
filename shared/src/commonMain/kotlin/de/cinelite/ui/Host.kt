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
}

val LocalHost = staticCompositionLocalOf<PlatformHost> { error("PlatformHost not provided") }

/** Remote/keyboard shortcuts the player understands on every platform. */
enum class PlayerKey { TOGGLE, SEEK_BACK, SEEK_FORWARD, FULLSCREEN, EXIT }

/** Bridge from shared UI to the native web view (JS execution / reload). */
class EmbedController {
    internal var exec: ((String) -> Unit)? = null
    fun run(js: String) { exec?.invoke(js) }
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
    lockHost: String?,
    controller: EmbedController,
    onMessage: (String) -> Unit,
    onKey: (PlayerKey) -> Unit,
    modifier: Modifier
)
