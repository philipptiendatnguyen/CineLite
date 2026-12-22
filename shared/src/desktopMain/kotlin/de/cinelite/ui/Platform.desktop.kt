package de.cinelite.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.unit.dp
import de.cinelite.core.AdShield
import de.cinelite.core.DesktopOs
import de.cinelite.core.Embed
import de.cinelite.core.PlayerJs
import de.cinelite.core.desktopDataDir
import de.cinelite.core.desktopOs
import dev.datlag.kcef.KCEF
import dev.datlag.kcef.KCEFBrowser
import dev.datlag.kcef.KCEFClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.browser.CefMessageRouter
import org.cef.browser.CefRendering
import org.cef.callback.CefQueryCallback
import org.cef.handler.CefKeyboardHandler
import org.cef.handler.CefKeyboardHandlerAdapter
import org.cef.handler.CefLifeSpanHandlerAdapter
import org.cef.handler.CefLoadHandler
import org.cef.handler.CefLoadHandlerAdapter
import org.cef.handler.CefMessageRouterHandlerAdapter
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.handler.CefResourceRequestHandler
import org.cef.handler.CefResourceRequestHandlerAdapter
import org.cef.misc.BoolRef
import org.cef.network.CefRequest
import java.awt.Desktop
import java.io.File
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) = Unit

actual fun imageCacheDir(): String? = File(desktopDataDir(), "img-cache").absolutePath

fun openInBrowser(url: String) {
    runCatching {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) Desktop.getDesktop().browse(URI(url))
        else when (desktopOs) {
            DesktopOs.MAC -> ProcessBuilder("open", url).start()
            DesktopOs.WINDOWS -> ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start()
            DesktopOs.LINUX -> ProcessBuilder("xdg-open", url).start()
        }
    }
}

/**
 * Embedded Chromium runtime (CEF via KCEF). Downloaded once (~120 MB) into the app data folder on
 * first playback, then reused. Any failure leaves a clean system-browser fallback.
 */
object ChromiumRuntime {
    sealed interface State {
        data object Idle : State
        data class Downloading(val percent: Float) : State
        data object Preparing : State
        data object Ready : State
        data object RestartRequired : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()
    private val started = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun ensureStarted() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            val base = File(desktopDataDir())
            try {
                KCEF.init(
                    builder = {
                        installDir(File(base, "chromium"))
                        // Fresh CEF profiles have no media-engagement score, so Chromium's default
                        // policy blocks unmuted autoplay and embeds sit paused waiting for a click.
                        addArgs("--autoplay-policy=no-user-gesture-required")
                        progress {
                            onLocating { _state.value = State.Preparing }
                            onDownloading { _state.value = State.Downloading(it.coerceIn(0f, 100f)) }
                            onExtracting { _state.value = State.Preparing }
                            onInstall { _state.value = State.Preparing }
                            onInitializing { _state.value = State.Preparing }
                            onInitialized { _state.value = State.Ready }
                        }
                        settings {
                            cachePath = File(base, "chromium-cache").absolutePath
                            // Point CEF at the downloaded bundle explicitly: otherwise the helper/resources are
                            // resolved against java.home (the app's bundled JRE), every Chromium sub-process fails
                            // to start and CEF aborts the whole process ("GPU process isn't usable").
                            if (desktopOs != DesktopOs.MAC) {
                                val dir = File(base, "chromium")
                                val helper = if (desktopOs == DesktopOs.WINDOWS) "jcef_helper.exe" else "jcef_helper"
                                browserSubProcessPath = File(dir, helper).absolutePath
                                resourcesDirPath = dir.absolutePath
                                localesDirPath = File(dir, "locales").absolutePath
                            }
                        }
                    },
                    onError = { _state.value = State.Failed(it?.message ?: "Chromium konnte nicht gestartet werden.") },
                    onRestartRequired = { _state.value = State.RestartRequired }
                )
            } catch (t: Throwable) {
                _state.value = State.Failed(t.message ?: t::class.simpleName ?: "Unbekannter Fehler")
            }
        }
    }

    fun shutdown() {
        EdgeRuntime.shutdown()
        if (_state.value == State.Ready) runCatching { KCEF.disposeBlocking() }
    }
}

@Composable
actual fun PlatformEmbedPlayer(
    url: String,
    native: Boolean,
    startSeconds: Long,
    lockHost: String?,
    controller: EmbedController,
    onMessage: (String) -> Unit,
    onKey: (PlayerKey) -> Unit,
    modifier: Modifier
) {
    @Suppress("NAME_SHADOWING")
    val url = if (native) remember(url) { Embed.streamPage(url, startSeconds) } else url
    if (desktopOs == DesktopOs.WINDOWS) {
        EdgePlayer(url, lockHost, controller, onMessage, onKey, modifier)
        return
    }
    LaunchedEffect(Unit) { ChromiumRuntime.ensureStarted() }
    val state by ChromiumRuntime.state.collectAsState()
    when (val s = state) {
        ChromiumRuntime.State.Ready -> ChromiumView(url, lockHost, controller, onMessage, onKey, modifier)
        is ChromiumRuntime.State.Downloading -> RuntimeStatus(modifier, "Player-Laufzeit wird einmalig geladen … ${s.percent.toInt()} %", s.percent / 100f, url)
        ChromiumRuntime.State.RestartRequired -> Fallback(modifier, "Die Player-Laufzeit wurde installiert. Bitte CineLite neu starten.", url)
        is ChromiumRuntime.State.Failed -> Fallback(modifier, "Eingebetteter Player nicht verfügbar (${s.message}).", url)
        else -> RuntimeStatus(modifier, "Player wird vorbereitet …", null, url)
    }
}

@Composable
private fun RuntimeStatus(modifier: Modifier, text: String, progress: Float?, url: String) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 420.dp).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (progress == null) CircularProgressIndicator() else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            Text(text, style = Txt.Body)
            Pill("Stattdessen im Browser öffnen", { openInBrowser(url) })
        }
    }
}

@Composable
private fun Fallback(modifier: Modifier, text: String, url: String) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 460.dp).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text, style = Txt.Body)
            Spacer(Modifier.height(16.dp))
            Pill("Im Browser öffnen", { openInBrowser(url) }, kind = PillKind.PRIMARY)
        }
    }
}

private class CefSession(
    val client: KCEFClient,
    val browser: KCEFBrowser,
    val router: CefMessageRouter
) {
    @Volatile var loadedUrl: String? = null
}

@Composable
private fun ChromiumView(
    url: String,
    lockHost: String?,
    controller: EmbedController,
    onMessage: (String) -> Unit,
    onKey: (PlayerKey) -> Unit,
    modifier: Modifier
) {
    val latestMessage by rememberUpdatedState(onMessage)
    val latestKey by rememberUpdatedState(onKey)
    val latestLock by rememberUpdatedState(lockHost)
    val bridge = remember { PlayerJs.bridge(PlayerJs.SEND_CEF) }
    var problem by remember { mutableStateOf<String?>(null) }
    val latestProblem by rememberUpdatedState<(String?) -> Unit> { problem = it }

    // One browser for every source: a new one would never get into the panel.
    val session = remember {
        val client = KCEF.newClientBlocking()
        val router = CefMessageRouter.create(CefMessageRouter.CefMessageRouterConfig("cefQuery", "cefQueryCancel"))
        router.addHandler(object : CefMessageRouterHandlerAdapter() {
            override fun onQuery(
                browser: CefBrowser?, frame: CefFrame?, queryId: Long, request: String?,
                persistent: Boolean, callback: CefQueryCallback?
            ): Boolean {
                val payload = request ?: return false
                SwingUtilities.invokeLater { latestMessage(payload) }
                callback?.success("")
                return true
            }
        }, true)
        client.addMessageRouter(router)
        client.addLoadHandler(object : CefLoadHandlerAdapter() {
            override fun onLoadStart(browser: CefBrowser?, frame: CefFrame?, transitionType: CefRequest.TransitionType?) {
                frame?.executeJavaScript(bridge, frame.url, 0)
            }
            override fun onLoadEnd(browser: CefBrowser?, frame: CefFrame?, httpStatusCode: Int) {
                frame?.executeJavaScript(bridge, frame.url, 0)
            }
            override fun onLoadError(
                browser: CefBrowser?, frame: CefFrame?, errorCode: CefLoadHandler.ErrorCode?, errorText: String?, failedUrl: String?
            ) {
                if (frame?.isMain != true || errorCode == CefLoadHandler.ErrorCode.ERR_ABORTED) return
                val where = runCatching { URI(failedUrl).let { "${it.host}${it.path}" } }.getOrDefault(failedUrl.orEmpty())
                val msg = "PLAYER · $where · ${errorText ?: errorCode}"
                System.err.println("CineLite $msg")
                SwingUtilities.invokeLater { latestProblem(msg); controller.onFailure?.invoke(msg) }
            }
        })
        client.addLifeSpanHandler(object : CefLifeSpanHandlerAdapter() {
            // Popup shield: no secondary windows at all.
            override fun onBeforePopup(browser: CefBrowser?, frame: CefFrame?, targetUrl: String?, targetFrameName: String?): Boolean = true
        })
        client.addRequestHandler(object : CefRequestHandlerAdapter() {
            override fun onBeforeBrowse(browser: CefBrowser?, frame: CefFrame?, request: CefRequest?, userGesture: Boolean, isRedirect: Boolean): Boolean {
                val u = request?.url ?: return false
                val uri = runCatching { URI(u) }.getOrNull() ?: return true
                val scheme = uri.scheme?.lowercase()
                if (scheme != "http" && scheme != "https") return scheme != "about" && scheme != "data" && scheme != "blob"
                if (AdShield.urlBlocked(uri.host, uri.path)) return true
                // Server redirects of the provider (e.g. www -> mirror) are allowed; user jumps are not.
                return frame?.isMain == true && !isRedirect && !Embed.hostAllowed(uri.host, latestLock)
            }

            override fun getResourceRequestHandler(
                browser: CefBrowser?, frame: CefFrame?, request: CefRequest?, isNavigation: Boolean,
                isDownload: Boolean, requestInitiator: String?, disableDefaultHandling: BoolRef?
            ): CefResourceRequestHandler = object : CefResourceRequestHandlerAdapter() {
                override fun onBeforeResourceLoad(browser: CefBrowser?, frame: CefFrame?, request: CefRequest?): Boolean =
                    request?.url?.let { AdShield.urlBlocked(it) } ?: false
            }
        })
        client.addKeyboardHandler(object : CefKeyboardHandlerAdapter() {
            override fun onPreKeyEvent(browser: CefBrowser?, event: CefKeyboardHandler.CefKeyEvent?, isKeyboardShortcut: BoolRef?): Boolean {
                val e = event ?: return false
                if (e.focus_on_editable_field) return false
                val type = e.type
                if (type == CefKeyboardHandler.CefKeyEvent.EventType.KEYEVENT_CHAR) {
                    return e.character == ' ' || e.character == 'f' || e.character == 'F'
                }
                if (type != CefKeyboardHandler.CefKeyEvent.EventType.KEYEVENT_RAWKEYDOWN &&
                    type != CefKeyboardHandler.CefKeyEvent.EventType.KEYEVENT_KEYDOWN) return false
                val key = when (e.windows_key_code) {
                    0x20 -> PlayerKey.TOGGLE
                    0x25 -> PlayerKey.SEEK_BACK
                    0x27 -> PlayerKey.SEEK_FORWARD
                    0x46 -> PlayerKey.FULLSCREEN
                    0x1B -> PlayerKey.EXIT
                    else -> return false
                }
                SwingUtilities.invokeLater { latestKey(key) }
                return true
            }
        })
        val browser = client.createBrowser(url, CefRendering.DEFAULT, false)
        CefSession(client, browser, router).also { it.loadedUrl = url }
    }

    DisposableEffect(session) {
        controller.exec = { js -> session.browser.executeJavaScript(js, session.browser.url, 0) }
        onDispose {
            controller.exec = null
            runCatching { session.browser.executeJavaScript(PlayerJs.PAUSE_ALL, session.browser.url, 0) }
            runCatching { session.client.removeMessageRouter(session.router) }
            runCatching { session.router.dispose() }
            runCatching { session.browser.dispose() }
            runCatching { session.client.dispose() }
        }
    }
    LaunchedEffect(url) {
        problem = null
        if (session.loadedUrl != url) {
            session.loadedUrl = url
            session.browser.loadURL(url)
        }
    }
    Column(modifier) {
        problem?.let { PlayerDiagnostic(it, url) }
        SwingPanel(factory = { session.browser.uiComponent }, modifier = Modifier.fillMaxWidth().weight(1f))
    }
}
