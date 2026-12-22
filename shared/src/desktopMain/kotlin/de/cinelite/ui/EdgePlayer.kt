package de.cinelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import de.cinelite.core.AdShield
import de.cinelite.core.Embed
import de.cinelite.core.PlayerJs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.eclipse.swt.SWT
import org.eclipse.swt.awt.SWT_AWT
import org.eclipse.swt.browser.Browser
import org.eclipse.swt.browser.BrowserFunction
import org.eclipse.swt.browser.LocationEvent
import org.eclipse.swt.browser.LocationListener
import org.eclipse.swt.browser.OpenWindowListener
import org.eclipse.swt.browser.ProgressEvent
import org.eclipse.swt.browser.ProgressListener
import org.eclipse.swt.events.KeyAdapter
import org.eclipse.swt.events.KeyEvent
import org.eclipse.swt.layout.FillLayout
import org.eclipse.swt.widgets.Display
import org.eclipse.swt.widgets.Shell
import java.awt.Canvas
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.io.File
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

/**
 * WebView2 profile/cache: always user-writable, never roaming, and outside the program folder
 * (%LOCALAPPDATA%\CineLite), which the installer empties on every update. Takes an older profile along.
 */
internal fun edgeProfileDir(base: File): File {
    val dir = File(base, "CineLite-Player/WebView2")
    val old = File(base, "CineLite/WebView2")
    dir.parentFile.mkdirs()
    if (!dir.exists() && old.isDirectory) old.renameTo(dir)
    return dir.apply { mkdirs() }
}

/**
 * Windows player engine: Microsoft Edge WebView2 (through SWT). The KCEF/JCEF Chromium build has no
 * proprietary codecs (canPlayType H.264/AAC = "", MSE H.264 = false), so HLS/MP4 embeds never start there;
 * WebView2 uses the system's Edge media stack with H.264/AAC.
 */
internal object EdgeRuntime {
    private val ready = CountDownLatch(1)
    @Volatile private var display: Display? = null
    @Volatile var startError: Throwable? = null
        private set
    private var started = false
    private const val AUTOPLAY = "--autoplay-policy=no-user-gesture-required"

    private fun dataDir(): String =
        edgeProfileDir(File(System.getenv("LOCALAPPDATA") ?: (System.getProperty("user.home") + "\\AppData\\Local"))).absolutePath

    fun display(): Display? {
        synchronized(this) {
            if (!started) {
                started = true
                System.setProperty("org.eclipse.swt.browser.DefaultType", "edge")
                System.setProperty("org.eclipse.swt.browser.EdgeArgs", AUTOPLAY)
                System.setProperty("org.eclipse.swt.browser.EdgeDataDir", dataDir())
                // Read by the WebView2 loader itself; must be set before the first environment is created.
                Kernel32.INSTANCE.SetEnvironmentVariable("WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS", AUTOPLAY)
                Kernel32.INSTANCE.SetEnvironmentVariable("WEBVIEW2_DEFAULT_BACKGROUND_COLOR", "FF000000")
                Thread({
                    try {
                        val d = Display()
                        display = d
                        ready.countDown()
                        while (!d.isDisposed) if (!d.readAndDispatch()) d.sleep()
                    } catch (t: Throwable) {
                        startError = t
                        ready.countDown()
                    }
                }, "CineLite-WebView2").apply { isDaemon = true; start() }
            }
        }
        ready.await(15, TimeUnit.SECONDS)
        return display
    }

    fun shutdown() {
        display?.let { d -> if (!d.isDisposed) d.asyncExec { if (!d.isDisposed) d.dispose() } }
    }
}

/** One WebView2 inside an AWT canvas; all SWT calls run on the runtime's display thread. */
private class EdgeHost(
    /** The provider the page may not leave. */
    @Volatile var lockHost: String?,
    private val onMessage: (String) -> Unit,
    private val onKey: (PlayerKey) -> Unit,
    private val onProblem: (String?) -> Unit
) {
    private val bridge = PlayerJs.bridge(PlayerJs.SEND_SWT)
    private var display: Display? = null
    private var shell: Shell? = null
    private var browser: Browser? = null
    @Volatile private var pendingUrl: String? = null
    @Volatile private var disposed = false
    private var loaded = false

    val canvas = object : Canvas() {
        init {
            background = java.awt.Color.BLACK
            // SWT_AWT misses the canvas' initial bounds (shell stays 0x0 → invisible WebView2), so sync them explicitly.
            addComponentListener(object : ComponentAdapter() {
                override fun componentResized(e: ComponentEvent) {
                    display?.takeUnless { it.isDisposed }?.asyncExec { fitToCanvas() }
                }
            })
        }
        override fun addNotify() {
            super.addNotify()
            attach(this)
        }
        override fun removeNotify() {
            detach()
            super.removeNotify()
        }
    }

    private fun attach(c: Canvas) {
        val d = EdgeRuntime.display()
        if (d == null) {
            onProblem("PLAYER · WebView2 · ${EdgeRuntime.startError?.let { "${it::class.simpleName}: ${it.message}" } ?: "SWT-Display nicht gestartet"}")
            return
        }
        display = d
        d.asyncExec {
            if (disposed || browser != null) return@asyncExec
            try {
                val s = SWT_AWT.new_Shell(d, c).apply {
                    layout = FillLayout()
                    background = d.getSystemColor(SWT.COLOR_BLACK)
                }
                shell = s
                // SWT_AWT's own resize listener scales AWT's already scaled size again (2/3 at 150 %) and may run last.
                s.addListener(SWT.Resize) { d.asyncExec { fitToCanvas() } }
                val b = Browser(s, SWT.EDGE)
                b.background = d.getSystemColor(SWT.COLOR_BLACK)
                configure(b)
                browser = b
                fitToCanvas()
                s.layout()
                pendingUrl?.let { open(b, it) }
            } catch (t: Throwable) {
                System.err.println("CineLite WebView2: $t")
                onProblem("PLAYER · WebView2 · ${t::class.simpleName}: ${t.message}")
            }
        }
    }

    /** Fills the canvas in native pixels, so AWT and SWT may disagree about display scaling (125 %, 150 % …). */
    private fun fitToCanvas() {
        val s = shell?.takeUnless { it.isDisposed } ?: return
        val hwnd = WinDef.HWND(Pointer(s.handle))
        val parent = User32.INSTANCE.GetAncestor(hwnd, WinUser.GA_PARENT) ?: return
        val r = WinDef.RECT()
        val now = WinDef.RECT()
        if (!User32.INSTANCE.GetClientRect(parent, r) || !User32.INSTANCE.GetClientRect(hwnd, now)) return
        if (now.right != r.right || now.bottom != r.bottom) User32.INSTANCE.MoveWindow(hwnd, 0, 0, r.right, r.bottom, true)
    }

    private fun configure(b: Browser) {
        object : BrowserFunction(b, "cineliteSend") {
            override fun function(arguments: Array<out Any?>): Any? {
                (arguments.firstOrNull() as? String)?.let(onMessage)
                return null
            }
        }
        // Popup shield: popups are cancelled (no browser supplied), the main window is never replaced.
        b.addOpenWindowListener(OpenWindowListener { it.required = true })
        b.addLocationListener(object : LocationListener {
            override fun changing(e: LocationEvent) {
                if (!e.top) return
                val uri = runCatching { URI(e.location) }.getOrNull() ?: return
                val scheme = uri.scheme?.lowercase()
                if (scheme != "http" && scheme != "https") {
                    e.doit = scheme == "about" || scheme == "data" || scheme == "blob"
                    return
                }
                if (AdShield.urlBlocked(uri.host, uri.path)) { e.doit = false; return }
                // Provider redirects during the initial load are allowed; later jumps must stay on the provider.
                if (loaded && !Embed.hostAllowed(uri.host, lockHost)) e.doit = false
            }
            override fun changed(e: LocationEvent) = Unit
        })
        b.addProgressListener(object : ProgressListener {
            override fun changed(e: ProgressEvent) = Unit
            override fun completed(e: ProgressEvent) {
                loaded = true
                runCatching { b.execute(bridge) }
            }
        })
        b.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                when (e.keyCode) {
                    SWT.ESC.code -> onKey(PlayerKey.EXIT)
                    SWT.F11 -> onKey(PlayerKey.FULLSCREEN)
                }
            }
        })
        scheduleProbe(b)
    }

    private fun open(b: Browser, url: String) {
        loaded = false
        onProblem(null)
        b.url = url
    }

    /** Every 15 s: is there a <video> that actually loads? Anything else is shown, never swallowed. */
    private fun scheduleProbe(b: Browser) {
        display?.timerExec(15_000) {
            if (disposed || b.isDisposed) return@timerExec
            val raw = runCatching { b.evaluate("return ${PlayerJs.PROBE.trim().removeSuffix(";")};") as? String }.getOrNull()
            onProblem(raw?.let { probeProblem(it, b.url) })
            scheduleProbe(b)
        }
    }

    private fun probeProblem(raw: String, url: String): String? = runCatching {
        val o = Json.parseToJsonElement(raw).jsonObject
        val where = runCatching { URI(url).let { "${it.host}${it.path}" } }.getOrDefault(url)
        val found = o["found"]?.jsonPrimitive?.boolean ?: false
        val iframes = o["iframes"]?.jsonPrimitive?.int ?: 0
        val error = o["error"]?.jsonPrimitive?.int ?: 0
        val ready = o["readyState"]?.jsonPrimitive?.int ?: 0
        val net = o["networkState"]?.jsonPrimitive?.int ?: 0
        when {
            !found && iframes > 0 -> null // cross-origin player frame: not inspectable, events come via postMessage
            !found -> "PLAYER · $where · kein <video> auf der Seite"
            error != 0 -> "PLAYER · $where · Medienfehler $error ${o["errorMsg"]?.jsonPrimitive?.content.orEmpty()}".trim()
            ready == 0 -> "PLAYER · $where · Video lädt nicht (readyState 0, networkState $net)"
            else -> null
        }
    }.getOrElse { "PLAYER · Diagnose fehlgeschlagen: ${it::class.simpleName}" }

    fun load(url: String) {
        pendingUrl = url
        val d = display ?: return
        d.asyncExec { browser?.takeUnless { it.isDisposed }?.let { open(it, url) } }
    }

    fun run(js: String) {
        display?.asyncExec { browser?.takeUnless { it.isDisposed }?.let { runCatching { it.execute(js) } } }
    }

    private fun detach() {
        val d = display ?: return
        if (d.isDisposed) return
        d.asyncExec {
            runCatching { browser?.takeUnless { it.isDisposed }?.execute(PlayerJs.PAUSE_ALL) }
            browser?.takeUnless { it.isDisposed }?.dispose()
            shell?.takeUnless { it.isDisposed }?.dispose()
            browser = null
            shell = null
        }
    }

    fun dispose() {
        disposed = true
        detach()
    }
}

@Composable
internal fun EdgePlayer(
    url: String,
    lockHost: String?,
    controller: EmbedController,
    onMessage: (String) -> Unit,
    onKey: (PlayerKey) -> Unit,
    modifier: Modifier
) {
    val latestMessage by rememberUpdatedState(onMessage)
    val latestKey by rememberUpdatedState(onKey)
    var problem by remember { mutableStateOf<String?>(null) }
    // One web view for every source: a new one would never get into the panel, and finds the profile locked by the old one.
    val host = remember {
        EdgeHost(
            lockHost,
            onMessage = { p -> SwingUtilities.invokeLater { latestMessage(p) } },
            onKey = { k -> SwingUtilities.invokeLater { latestKey(k) } },
            onProblem = { p -> SwingUtilities.invokeLater { if (p != problem) { p?.let { System.err.println("CineLite $it"); controller.onFailure?.invoke(it) }; problem = p } } }
        )
    }
    SideEffect { host.lockHost = lockHost }
    DisposableEffect(host) {
        controller.exec = host::run
        onDispose {
            controller.exec = null
            host.dispose()
        }
    }
    LaunchedEffect(url) { host.load(url) }
    Column(modifier) {
        problem?.let { PlayerDiagnostic(it, url) }
        SwingPanel(background = Color.Black, factory = { host.canvas }, modifier = Modifier.fillMaxWidth().weight(1f))
    }
}

/** Compact on-screen diagnostic (stage · host/path · cause) above the native player surface. */
@Composable
internal fun PlayerDiagnostic(text: String, url: String) {
    Row(
        Modifier.fillMaxWidth().background(Color(0xCC3A0D12)).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(text, style = Txt.Meta, color = Color.White, modifier = Modifier.weight(1f))
        Pill("Im Browser öffnen", { openInBrowser(url) })
    }
}
