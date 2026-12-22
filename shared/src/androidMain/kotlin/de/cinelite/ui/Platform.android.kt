package de.cinelite.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.net.Uri
import android.net.http.SslError
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.cinelite.core.AdShield
import de.cinelite.core.Embed
import de.cinelite.core.PlayerJs
import java.io.ByteArrayInputStream
import java.util.Locale

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) = BackHandler(enabled, onBack)

/** Android uses the Application-level image loader (hardware bitmaps, cache dir), set in App.onCreate. */
actual fun imageCacheDir(): String? = null

/** Logcat tag for player diagnostics: `adb logcat -s CineLitePlayer`. */
const val PLAYER_LOG = "CineLitePlayer"

/**
 * WebView client shared by the TV player activity and the touch player.
 * - Main-frame navigation stays on the configured embed host, plus any host the provider itself
 *   redirects to (server redirects, or script navigations without a user gesture during the initial
 *   load). User-triggered main-frame jumps to foreign hosts (ad clicks) are cancelled.
 * - Sub-frames and media requests are never host-locked, so cross-origin player/CDN redirects work.
 * - Known ad/tracker hosts are dead-ended.
 */
open class ShieldWebClient(
    lockHost: String?,
    private val bridgeJs: String,
    private val onPageLoaded: () -> Unit = {},
    private val onMainFrameError: (String) -> Unit = {},
    private val onRendererGone: () -> Unit = {}
) : WebViewClient() {
    private val allowedHosts = LinkedHashSet<String>().apply { lockHost?.let(::add) }
    private var initialLoadDone = false

    private fun hostAllowed(host: String?): Boolean =
        allowedHosts.isEmpty() || allowedHosts.any { Embed.hostAllowed(host, it) }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val url = request.url
        val scheme = url.scheme?.lowercase(Locale.ROOT)
        if (scheme == "about" || scheme == "blob" || scheme == "data") return false
        if (scheme != "http" && scheme != "https") return true          // intent://, market://, etc.
        if (AdShield.urlBlocked(url.host, url.path)) return true
        if (!request.isForMainFrame) return false
        if (hostAllowed(url.host)) return false
        val providerRedirect = request.isRedirect || (!initialLoadDone && !request.hasGesture())
        if (providerRedirect) {
            url.host?.lowercase(Locale.ROOT)?.removePrefix("www.")?.let(allowedHosts::add)
            Log.i(PLAYER_LOG, "main-frame redirect allowed -> $url")
            return false
        }
        Log.i(PLAYER_LOG, "main-frame navigation blocked -> $url")
        return true
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
        if (AdShield.urlBlocked(request.url.host, request.url.path))
            WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        else null

    // No script injection here: at this point evaluateJavascript still targets the outgoing document.
    // The bridge is registered as a document-start script (installBridge) and re-checked on finish.
    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        Log.d(PLAYER_LOG, "page started: $url")
    }

    override fun onPageFinished(view: WebView, url: String?) {
        if (url == null || url.startsWith("about:")) return     // teardown / blank page
        initialLoadDone = true
        Log.i(PLAYER_LOG, "page finished, resolved URL: $url")
        view.evaluateJavascript(bridgeJs, null)                  // idempotent (window.__cineBridge guard)
        onPageLoaded()
    }

    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
        // Never proceed on a broken certificate; report it when it is the provider's own host.
        Log.w(PLAYER_LOG, "SSL error ${error.primaryError} ${error.url}")
        handler.cancel()
        val host = runCatching { Uri.parse(error.url).host }.getOrNull()
        if (allowedHosts.isNotEmpty() && hostAllowed(host)) onMainFrameError("SSL-Fehler ${error.primaryError}")
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        Log.w(PLAYER_LOG, "load error ${error.errorCode} '${error.description}' main=${request.isForMainFrame} ${request.url}")
        if (request.isForMainFrame) onMainFrameError("${error.description}")
    }

    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
        Log.w(PLAYER_LOG, "HTTP ${response.statusCode} main=${request.isForMainFrame} ${request.url}")
        if (request.isForMainFrame && response.statusCode >= 400) onMainFrameError("HTTP ${response.statusCode}")
    }

    @RequiresApi(26)
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        Log.e(PLAYER_LOG, "renderer gone (crash=${detail.didCrash()})")
        onRendererGone()
        return true
    }
}

/**
 * Chrome client shared by both Android players: HTML5 fullscreen, protected-media permission,
 * popup windows dropped (the main frame is never touched), console forwarded to logcat.
 */
open class PlayerChromeClient(
    private val onShowCustom: (View, WebChromeClient.CustomViewCallback) -> Unit,
    private val onHideCustom: () -> Unit,
    private val onConsoleError: (String) -> Unit = {}
) : WebChromeClient() {
    override fun onShowCustomView(view: View, callback: CustomViewCallback) = onShowCustom(view, callback)
    override fun onHideCustomView() = onHideCustom()
    /** Instead of the large grey play sign the system paints over a video that is still loading. */
    override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

    override fun onPermissionRequest(request: PermissionRequest) {
        val granted = request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
        if (granted.isEmpty()) request.deny() else request.grant(granted.toTypedArray())
    }

    /** Popups (ad tabs, popunders) are created by nobody: returning false drops them silently. */
    override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
        Log.i(PLAYER_LOG, "popup window dropped (gesture=$isUserGesture)")
        return false
    }

    override fun onConsoleMessage(message: ConsoleMessage): Boolean {
        Log.d(PLAYER_LOG, "console ${message.messageLevel()}: ${message.message()} (${message.sourceId()}:${message.lineNumber()})")
        if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) onConsoleError(message.message())
        return true
    }
}

/** Shared player WebView settings (TV + touch). */
@SuppressLint("SetJavaScriptEnabled")
@Suppress("DEPRECATION")
fun WebView.applyPlayerSettings() {
    settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        databaseEnabled = true
        mediaPlaybackRequiresUserGesture = false         // autoplay with sound, no muted fallback
        setSupportMultipleWindows(true)                  // window.open goes to onCreateWindow (dropped)
        javaScriptCanOpenWindowsAutomatically = false
        useWideViewPort = true
        loadWithOverviewMode = true
        setSupportZoom(false)
        builtInZoomControls = false
        displayZoomControls = false
        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        cacheMode = WebSettings.LOAD_DEFAULT             // keep HTTP cache + cookies across launches
        setGeolocationEnabled(false)
        allowFileAccess = false
        allowContentAccess = false
        // Standard Chrome UA: strip the WebView markers ("; wv", "Version/4.0 ") that players sniff.
        userAgentString = WebSettings.getDefaultUserAgent(context)
            .replace("; wv", "")
            .replace(Regex("""Version/\d+(\.\d+)* """), "")
    }
    setBackgroundColor(Color.BLACK)
    isVerticalScrollBarEnabled = false
    isHorizontalScrollBarEnabled = false
    if (Build.VERSION.SDK_INT >= 26) setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
    CookieManager.getInstance().apply {
        setAcceptCookie(true)
        setAcceptThirdPartyCookies(this@applyPlayerSettings, true)  // player API/CDN hosts are third-party
    }
}

/**
 * Registers the passive postMessage/<video> bridge: as a document-start script in every frame where the
 * WebView supports it (so cross-origin player iframes report too), otherwise via onPageFinished only.
 * Never touches window.postMessage; the page's own messaging is unaffected.
 */
fun WebView.installBridge(bridgeJs: String) {
    if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
        runCatching { WebViewCompat.addDocumentStartJavaScript(this, bridgeJs, setOf("*")) }
            .onFailure { Log.w(PLAYER_LOG, "document-start bridge unavailable: $it") }
    }
}

/** Genuine touch tap (touchscreen source) at the view centre: gives the page real user activation. */
fun View.tapCenter() {
    val x = width / 2f
    val y = height / 2f
    val t = SystemClock.uptimeMillis()
    listOf(MotionEvent.ACTION_DOWN to t, MotionEvent.ACTION_UP to t + 50).forEach { (action, time) ->
        val ev = MotionEvent.obtain(t, time, action, x, y, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        dispatchTouchEvent(ev)
        ev.recycle()
    }
}

private class Holder(val root: FrameLayout, val web: WebView, val full: FrameLayout) {
    var loadedUrl: String? = null
    var alive = true
    var customCb: WebChromeClient.CustomViewCallback? = null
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
    if (native) {
        NativeStreamPlayer(url, startSeconds, controller, onMessage, modifier)
        return
    }
    val latestMessage by rememberUpdatedState(onMessage)
    val main = remember { Handler(Looper.getMainLooper()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val holderRef = remember { arrayOfNulls<Holder>(1) }

    AndroidView(
        factory = { ctx ->
            val root = FrameLayout(ctx).apply { setBackgroundColor(Color.BLACK) }
            val web = WebView(ctx)
            val full = FrameLayout(ctx).apply { visibility = View.GONE; setBackgroundColor(Color.BLACK) }
            val h = Holder(root, web, full)
            web.applyPlayerSettings()
            web.addJavascriptInterface(object {
                @JavascriptInterface
                fun onEvent(payload: String) { main.post { if (h.alive) latestMessage(payload) } }
            }, PlayerJs.ANDROID_NAME)
            web.installBridge(PlayerJs.bridge(PlayerJs.SEND_ANDROID))
            web.webChromeClient = PlayerChromeClient(
                onShowCustom = { view, callback ->
                    h.customCb = callback
                    full.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    full.visibility = View.VISIBLE
                },
                onHideCustom = {
                    full.removeAllViews()
                    full.visibility = View.GONE
                    h.customCb?.onCustomViewHidden()
                    h.customCb = null
                }
            )
            root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            root.addView(full, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            holderRef[0] = h
            root
        },
        update = {
            val h = holderRef[0]
            if (h != null && h.alive && h.loadedUrl != url) {
                h.loadedUrl = url
                // One per page: it remembers which hosts this source may lead to.
                h.web.webViewClient = ShieldWebClient(
                    lockHost, PlayerJs.bridge(PlayerJs.SEND_ANDROID),
                    onMainFrameError = { reason -> controller.onFailure?.invoke("PLAYER · $reason") },
                    onRendererGone = {
                        h.alive = false
                        (h.web.parent as? ViewGroup)?.removeView(h.web)
                        h.web.destroy()
                    }
                )
                h.web.loadUrl(url)
            }
        },
        onRelease = {
            val h = holderRef[0] ?: return@AndroidView
            runCatching { h.customCb?.onCustomViewHidden() }
            h.full.removeAllViews()
            if (h.alive) {
                h.alive = false
                h.web.apply {
                    stopLoading()
                    removeJavascriptInterface(PlayerJs.ANDROID_NAME)
                    (parent as? ViewGroup)?.removeView(this)
                    loadUrl("about:blank")
                    clearHistory()
                    removeAllViews()
                    destroy()
                }
            }
            holderRef[0] = null
        },
        modifier = modifier
    )

    DisposableEffect(lifecycle) {
        // Not in the factory: a native player that makes way for this one clears it after that.
        controller.exec = { js -> holderRef[0]?.takeIf { it.alive }?.web?.evaluateJavascript(js, null) }
        val obs = LifecycleEventObserver { _, e ->
            val h = holderRef[0] ?: return@LifecycleEventObserver
            if (!h.alive) return@LifecycleEventObserver
            when (e) {
                Lifecycle.Event.ON_PAUSE -> { h.web.evaluateJavascript(PlayerJs.PAUSE_ALL, null); h.web.onPause(); h.web.pauseTimers() }
                Lifecycle.Event.ON_RESUME -> { h.web.resumeTimers(); h.web.onResume() }
                else -> Unit
            }
        }
        lifecycle.addObserver(obs)
        onDispose { controller.exec = null; lifecycle.removeObserver(obs) }
    }
}
