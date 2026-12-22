package de.cinelite.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import de.cinelite.core.AdShield
import de.cinelite.core.Embed
import de.cinelite.core.PlayerJs
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSUserDomainMask
import platform.UIKit.UIColor
import platform.WebKit.WKAudiovisualMediaTypeNone
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationAction
import platform.WebKit.WKNavigationActionPolicy
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKScriptMessage
import platform.WebKit.WKScriptMessageHandlerProtocol
import platform.WebKit.WKUserContentController
import platform.WebKit.WKUserScript
import platform.WebKit.WKUserScriptInjectionTime
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.darwin.NSObject

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) = Unit

actual fun imageCacheDir(): String? {
    val urls = NSFileManager.defaultManager.URLsForDirectory(NSCachesDirectory, NSUserDomainMask)
    return (urls.firstOrNull() as? NSURL)?.path?.let { "$it/cinelite-img" }
}

/** WKScriptMessageHandler: receives the bridge JSON posted by the injected user script. */
private class BridgeHandler(private val deliver: (String) -> Unit) : NSObject(), WKScriptMessageHandlerProtocol {
    override fun userContentController(userContentController: WKUserContentController, didReceiveScriptMessage: WKScriptMessage) {
        (didReceiveScriptMessage.body as? String)?.let(deliver)
    }
}

/** Navigation shield: main frame locked to the embed host, ad hosts and new windows cancelled. */
private class ShieldDelegate(private val lockHost: () -> String?, private val onFailure: (String) -> Unit) : NSObject(), WKNavigationDelegateProtocol {
    override fun webView(webView: WKWebView, didFailProvisionalNavigation: WKNavigation?, withError: NSError) {
        // -999: replaced by a newer navigation, 204: handed over to the media player. Neither is a failure.
        if (withError.code != -999L && withError.code != 204L) onFailure("PLAYER · ${withError.localizedDescription}")
    }

    override fun webView(
        webView: WKWebView,
        decidePolicyForNavigationAction: WKNavigationAction,
        decisionHandler: (WKNavigationActionPolicy) -> Unit
    ) {
        val action = decidePolicyForNavigationAction
        val url = action.request.URL
        val scheme = url?.scheme?.lowercase()
        val frame = action.targetFrame
        val allow = when {
            frame == null -> false // window.open / target=_blank: popups are never allowed
            scheme == "about" || scheme == "blob" || scheme == "data" -> true
            scheme != "http" && scheme != "https" -> false
            AdShield.urlBlocked(url?.host, url?.path) -> false
            frame.mainFrame && !Embed.hostAllowed(url?.host, lockHost()) -> false
            else -> true
        }
        decisionHandler(if (allow) WKNavigationActionPolicy.WKNavigationActionPolicyAllow else WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
    }
}

@OptIn(ExperimentalForeignApi::class)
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
    val latestMessage by rememberUpdatedState(onMessage)
    val handler = remember { BridgeHandler { latestMessage(it) } }
    val latestLock by rememberUpdatedState(lockHost)
    // WKWebView holds its navigationDelegate weakly: keep a strong reference in composition. One for every source: a
    // change of delegate would end the web view's reports.
    val delegate = remember { ShieldDelegate({ latestLock }) { controller.onFailure?.invoke(it) } }
    val web = remember {
        val config = WKWebViewConfiguration().apply {
            allowsInlineMediaPlayback = true
            mediaTypesRequiringUserActionForPlayback = WKAudiovisualMediaTypeNone
            userContentController.addScriptMessageHandler(handler, PlayerJs.WEBKIT_NAME)
            userContentController.addUserScript(
                WKUserScript(
                    source = PlayerJs.bridge(PlayerJs.SEND_WEBKIT),
                    injectionTime = WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentStart,
                    forMainFrameOnly = false
                )
            )
        }
        WKWebView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0), configuration = config).apply {
            backgroundColor = UIColor.blackColor
            scrollView.backgroundColor = UIColor.blackColor
            scrollView.bounces = false
        }
    }
    DisposableEffect(web, delegate) {
        web.navigationDelegate = delegate
        controller.exec = { js -> web.evaluateJavaScript(js, null) }
        onDispose {
            controller.exec = null
            web.evaluateJavaScript(PlayerJs.PAUSE_ALL, null)
            web.stopLoading()
            web.navigationDelegate = null
            web.configuration.userContentController.removeScriptMessageHandlerForName(PlayerJs.WEBKIT_NAME)
            web.loadHTMLString("", null)
        }
    }
    val loaded = remember { arrayOfNulls<String>(1) }
    LaunchedEffect(url) {
        if (loaded[0] != url) {
            loaded[0] = url
            // Safari plays HLS and MP4 itself; the fragment sets the start position.
            NSURL.URLWithString(if (native && startSeconds > 0) "$url#t=$startSeconds" else url)?.let { web.loadRequest(NSURLRequest.requestWithURL(it)) }
        }
    }
    UIKitView(factory = { web }, modifier = modifier)
}
