package de.cinelite.tv.player

import android.app.ActivityManager
import android.content.Context
import android.content.MutableContextWrapper
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.annotation.OptIn
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewStartUpConfig
import de.cinelite.ui.applyPlayerSettings
import java.util.concurrent.Executors

/**
 * One web view kept ready while somebody is about to press Play. Starting Chromium and the first connection to
 * the provider take most of a second on a projector; here both happen while the title page is being read.
 */
object WarmWeb {
    private const val KEEP_MS = 4 * 60_000L
    private val main = Handler(Looper.getMainLooper())
    private val dropLater = Runnable { drop() }
    private var view: WebView? = null
    private var origin: String? = null
    private var started = false

    /** Any thread. */
    fun prepare(app: Context, url: String) {
        val u = Uri.parse(url)
        main.post { start(app) { load(app, "${u.scheme}://${u.authority}") } }
    }

    /** The slow part, loading the Chromium library, runs on a worker thread where the system allows it. */
    @OptIn(WebViewCompat.ExperimentalAsyncStartUp::class)
    private fun start(app: Context, then: () -> Unit) {
        if (started) { then(); return }
        if ((app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).isLowRamDevice) return
        started = true
        val worker = Executors.newSingleThreadExecutor()
        runCatching {
            WebViewCompat.startUpWebView(app, WebViewStartUpConfig.Builder(worker).setShouldRunUiThreadStartUpTasks(false).build()) { main.post { worker.shutdown(); then() } }
        }.onFailure { worker.shutdown(); then() }
    }

    private fun load(app: Context, to: String) {
        Looper.myQueue().addIdleHandler {
            main.removeCallbacks(dropLater)
            main.postDelayed(dropLater, KEEP_MS)
            val v = view ?: runCatching { WebView(MutableContextWrapper(app)).also { it.applyPlayerSettings() } }.getOrNull()?.also { view = it; origin = null }
            if (v != null && origin != to) {
                origin = to
                v.loadDataWithBaseURL(to, "<link rel=preconnect href=\"$to\"><link rel=preconnect href=\"$to\" crossorigin>", "text/html", "utf-8", null)
            }
            false
        }
    }

    /** Main thread. Hands the prepared view over to [activity]; null if there is none. */
    fun take(activity: Context): WebView? = view?.also {
        (it.context as MutableContextWrapper).baseContext = activity
        it.stopLoading()
        view = null
        main.removeCallbacks(dropLater)
    }

    fun drop() {
        main.removeCallbacks(dropLater)
        view?.destroy()
        view = null
    }
}
