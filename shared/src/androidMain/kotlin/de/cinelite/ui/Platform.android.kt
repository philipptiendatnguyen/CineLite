package de.cinelite.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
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

/**
 * Strict WebView shield shared by the TV player activity and the touch player: main frame locked to
 * the configured embed host, ad/tracker hosts dead-ended, popups structurally impossible.
 */
open class ShieldWebClient(
    private val lockHost: String?,
    private val bridgeJs: String,
    private val onPageLoaded: () -> Unit = {},
    private val onMainFrameError: () -> Unit = {},
    private val onRendererGone: () -> Unit = {}
) : WebViewClient() {

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val url = request.url
        val scheme = url.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return true          // intent://, market://, etc.
        if (AdShield.urlBlocked(url.host, url.path)) return true
        if (request.isForMainFrame && !Embed.hostAllowed(url.host, lockHost)) return true
        return false
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
        if (AdShield.urlBlocked(request.url.host, request.url.path))
            WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        else null

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) { view.evaluateJavascript(bridgeJs, null) }

    override fun onPageFinished(view: WebView, url: String?) {
        view.evaluateJavascript(bridgeJs, null)
        onPageLoaded()
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame) onMainFrameError()
    }

    @RequiresApi(26)
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        onRendererGone()
        return true
    }
}

/** Shared hardened WebView settings (TV + touch). */
@SuppressLint("SetJavaScriptEnabled")
@Suppress("DEPRECATION")
fun WebView.applyPlayerSettings() {
    settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        databaseEnabled = true
        mediaPlaybackRequiresUserGesture = false
        setSupportMultipleWindows(false)                 // popup shield: no secondary windows
        javaScriptCanOpenWindowsAutomatically = false    // popup shield: no window.open
        useWideViewPort = true
        loadWithOverviewMode = true
        setSupportZoom(false)
        builtInZoomControls = false
        displayZoomControls = false
        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        cacheMode = WebSettings.LOAD_DEFAULT
    }
    setBackgroundColor(Color.BLACK)
    if (Build.VERSION.SDK_INT >= 26) setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
    CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
}

private class Holder(val root: FrameLayout, val web: WebView, val full: FrameLayout) {
    var loadedUrl: String? = null
    var alive = true
    var customCb: WebChromeClient.CustomViewCallback? = null
}

@Composable
actual fun PlatformEmbedPlayer(
    url: String,
    lockHost: String?,
    controller: EmbedController,
    onMessage: (String) -> Unit,
    onKey: (PlayerKey) -> Unit,
    modifier: Modifier
) {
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
            web.webViewClient = ShieldWebClient(
                lockHost, PlayerJs.bridge(PlayerJs.SEND_ANDROID),
                onRendererGone = {
                    h.alive = false
                    (web.parent as? ViewGroup)?.removeView(web)
                    web.destroy()
                }
            )
            web.webChromeClient = object : WebChromeClient() {
                override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                    h.customCb = callback
                    full.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    full.visibility = View.VISIBLE
                }
                override fun onHideCustomView() {
                    full.removeAllViews()
                    full.visibility = View.GONE
                    h.customCb?.onCustomViewHidden()
                    h.customCb = null
                }
            }
            root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            root.addView(full, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            controller.exec = { js -> if (h.alive) web.evaluateJavascript(js, null) }
            h.loadedUrl = url
            web.loadUrl(url)
            holderRef[0] = h
            root
        },
        update = {
            val h = holderRef[0]
            if (h != null && h.alive && h.loadedUrl != url) {
                h.loadedUrl = url
                h.web.loadUrl(url)
            }
        },
        onRelease = {
            val h = holderRef[0] ?: return@AndroidView
            controller.exec = null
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
        onDispose { lifecycle.removeObserver(obs) }
    }
}
