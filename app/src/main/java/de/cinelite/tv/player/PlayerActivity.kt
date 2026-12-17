package de.cinelite.tv.player

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil3.SingletonImageLoader
import de.cinelite.core.Media
import de.cinelite.core.PlayTarget
import de.cinelite.core.PlaybackSession
import de.cinelite.core.PlayerJs
import de.cinelite.tv.App
import de.cinelite.tv.ui.CineLiteTheme
import de.cinelite.ui.ShieldWebClient
import de.cinelite.ui.applyPlayerSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Full-screen WebView player with a native Compose HUD on top (the WebView never takes focus:
 * no virtual-mouse mode). Leaving the player (BACK, HOME, standby) saves progress and tears the
 * WebView down so the video decoder and renderer RAM are freed. URL building, resume persistence
 * and next-episode logic live in the shared [PlaybackSession].
 */
class PlayerActivity : ComponentActivity() {

    private lateinit var session: PlaybackSession
    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private lateinit var full: FrameLayout
    private lateinit var loading: ProgressBar
    private lateinit var errorView: TextView
    private lateinit var hud: HudState
    private var customView: View? = null
    private var customCb: WebChromeClient.CustomViewCallback? = null
    private var backDown = false
    private var currentUrl: String? = null
    private var webAlive = true
    private var endedAt = 0L

    private val container get() = (application as App).container
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())

    private val mediaKeys = setOf(
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_NEXT
    )
    private val centerKeys = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)
    private val dpadKeys = centerKeys + setOf(
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val media = Media(
            id = intent.getLongExtra(EXTRA_ID, 0L),
            type = intent.getStringExtra(EXTRA_TYPE) ?: "movie",
            title = intent.getStringExtra(EXTRA_TITLE) ?: "",
            posterPath = intent.getStringExtra(EXTRA_POSTER),
            backdropPath = intent.getStringExtra(EXTRA_BACKDROP)
        )
        val target = PlayTarget(
            media = media,
            season = intent.getIntExtra(EXTRA_SEASON, 1),
            episode = intent.getIntExtra(EXTRA_EPISODE, 1),
            startSeconds = intent.getLongExtra(EXTRA_START, 0L),
            anilistId = intent.getLongExtra(EXTRA_ANILIST, -1L).takeIf { it > 0 }
        )
        session = PlaybackSession(container.core, target)
        hud = HudState(media.title)
        hud.sync(target.startSeconds, 0L, null)
        refreshHudMeta()
        // Free poster/backdrop bitmaps before the WebView allocates its decoder buffers.
        SingletonImageLoader.get(this).memoryCache?.clear()
        buildUi()
        configureWebView()
        immersive()
        val u = session.url()
        if (u == null) {
            loading.visibility = View.GONE
            errorView.text = "Kein Player konfiguriert.\nBitte unter Einstellungen → Player eine Embed-URL eintragen.\nZurück = Beenden"
            errorView.visibility = View.VISIBLE
        } else {
            currentUrl = u
            web.loadUrl(u)
        }
        io.launch {
            session.loadEpisodeCounts()
            main.post { if (!isDestroyed) refreshHudMeta() }
        }
    }

    private fun refreshHudMeta() {
        hud.label = session.label
        hud.hasNext = session.nextEpisode() != null
    }

    private fun playNext() {
        if (!webAlive) return
        val u = session.advance() ?: return
        hud.reset()
        hud.visible = false
        refreshHudMeta()
        hud.showToast(hud.label)
        currentUrl = u
        errorView.visibility = View.GONE
        loading.visibility = View.VISIBLE
        web.loadUrl(u)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); keepScreenOn = true }
        web = WebView(this).apply {
            // Remote input goes to the HUD only: the page never gets focus or a pointer.
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        full = FrameLayout(this).apply {
            visibility = View.GONE; setBackgroundColor(Color.BLACK)
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        root.addView(full, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        loading = ProgressBar(this).apply { isIndeterminate = true }
        root.addView(loading, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
        val hudView = ComposeView(this).apply {
            setContent {
                CineLiteTheme {
                    PlayerHud(
                        hud,
                        onSeek = { d -> hud.bump(); command("seek", d, if (d < 0) "−10 s" else "+10 s") },
                        onToggle = { hud.bump(); command("toggle", 0, null) },
                        onNext = ::playNext
                    )
                }
            }
        }
        root.addView(hudView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        errorView = TextView(this).apply {
            textSize = 18f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            text = "Wiedergabe konnte nicht geladen werden.\nOK = Erneut versuchen · Zurück = Beenden"
            visibility = View.GONE; setBackgroundColor(0xE6000000.toInt())
        }
        root.addView(errorView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
    }

    private fun configureWebView() {
        // No LAYER_TYPE_HARDWARE: WebView already composites on the GPU; an extra offscreen
        // layer would cost a full-screen RGBA buffer on a 1–2 GB device.
        web.applyPlayerSettings()
        web.addJavascriptInterface(ProgressBridge(), PlayerJs.ANDROID_NAME)
        web.webViewClient = ShieldWebClient(
            lockHost = session.lockHost(),
            bridgeJs = PlayerJs.bridge(PlayerJs.SEND_ANDROID),
            onPageLoaded = { loading.visibility = View.GONE },
            onMainFrameError = { loading.visibility = View.GONE; errorView.visibility = View.VISIBLE },
            onRendererGone = ::onRendererGone
        )
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) { showCustom(view, callback) }
            override fun onHideCustomView() { hideCustom() }
        }
    }

    // ---- D-Pad remote control -------------------------------------------------------------

    /**
     * Remote map. HUD hidden: LEFT/RIGHT seek ±10 s, CENTER toggles (+ shows HUD), UP/DOWN show HUD,
     * BACK exits. HUD visible: D-Pad drives the HUD, BACK hides it. Media keys work in every state.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        val first = down && event.repeatCount == 0

        if (code == KeyEvent.KEYCODE_BACK) {
            if (down) { backDown = true; return true }
            if (event.action == KeyEvent.ACTION_UP && backDown) {
                backDown = false
                when {
                    customView != null -> hideCustom()
                    hud.visible -> hud.visible = false
                    else -> finish()
                }
            }
            return true
        }

        if (errorView.visibility == View.VISIBLE) {
            if (code in centerKeys && first) reload()
            return code in dpadKeys || code in mediaKeys || super.dispatchKeyEvent(event)
        }

        if (code in mediaKeys) {
            if (first) when (code) {
                KeyEvent.KEYCODE_MEDIA_REWIND -> command("seek", -10, "−10 s")
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> command("seek", 10, "+10 s")
                KeyEvent.KEYCODE_MEDIA_PLAY -> { hud.markPaused(false); command("play", 0, "Play") }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { hud.markPaused(true); command("pause", 0, "Pause") }
                KeyEvent.KEYCODE_MEDIA_NEXT -> playNext()
                else -> command("toggle", 0, null)
            }
            return true
        }

        if (hud.visible) {
            hud.bump()
            return super.dispatchKeyEvent(event)
        }

        if (code in dpadKeys) {
            if (first) when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> command("seek", -10, "−10 s")
                KeyEvent.KEYCODE_DPAD_RIGHT -> command("seek", 10, "+10 s")
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> showHud()
                else -> { command("toggle", 0, null); showHud() }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun showHud() {
        refreshHudMeta()
        hud.toast = null
        hud.visible = true
        hud.bump()
    }

    /** [label] != null shows a toast while the HUD is hidden; toggles flip the HUD state optimistically. */
    private fun command(cmd: String, delta: Int, label: String?) {
        if (errorView.visibility == View.VISIBLE || !webAlive) return
        when (cmd) {
            "seek" -> hud.nudge(delta)
            "toggle" -> hud.markPaused(!hud.paused)
        }
        val text = label ?: if (hud.paused) "Pause" else "Play"
        if (!hud.visible) hud.showToast(text)
        web.evaluateJavascript(PlayerJs.control(cmd, delta)) { result ->
            if (webAlive && (result == null || !result.contains("ok"))) fallbackGesture(delta)
        }
    }

    /** Universal cross-origin fallback: center tap toggles, double-tap on the sides seeks ±10 s. */
    private fun fallbackGesture(seek: Int) {
        val x = when {
            seek > 0 -> web.width * 0.85f
            seek < 0 -> web.width * 0.15f
            else -> web.width * 0.5f
        }
        val y = web.height * 0.5f
        if (seek == 0) tap(x, y) else { tap(x, y); main.postDelayed({ if (webAlive) tap(x, y) }, 140) }
    }

    private fun tap(x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0)
        web.dispatchTouchEvent(down); down.recycle()
        val up = MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, x, y, 0)
        web.dispatchTouchEvent(up); up.recycle()
    }

    private fun reload() {
        val u = currentUrl ?: return
        if (!webAlive) return
        errorView.visibility = View.GONE
        loading.visibility = View.VISIBLE
        web.loadUrl(u)
    }

    // ---- HTML5 fullscreen -----------------------------------------------------------------

    private fun showCustom(v: View, cb: WebChromeClient.CustomViewCallback) {
        customView = v; customCb = cb
        full.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        full.visibility = View.VISIBLE
        web.visibility = View.GONE
        immersive()
    }

    private fun hideCustom() {
        customView?.let { full.removeView(it) }
        full.visibility = View.GONE
        web.visibility = View.VISIBLE
        customView = null
        customCb?.onCustomViewHidden()
        customCb = null
    }

    private fun immersive() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()
    }

    // ---- Watch progress (PLAYER_EVENT / MEDIA_DATA bridge) --------------------------------

    inner class ProgressBridge {
        @JavascriptInterface
        fun onEvent(payload: String) {
            val u = session.onBridgeMessage(payload) ?: return
            val pos = session.position
            val dur = session.duration
            main.post {
                if (isDestroyed) return@post
                hud.sync(pos, dur, u.paused)
                if (hud.label != session.label) refreshHudMeta()
                if (u.event == "ended" && session.target.isEpisodic) scheduleAutoNext()
            }
        }
    }

    /** Fallback when the embed does not advance by itself within 4 s after an episode ended. */
    private fun scheduleAutoNext() {
        if (!container.core.settings.value.autoplayNext) return
        val now = SystemClock.uptimeMillis()
        if (now - endedAt < 10_000) return
        endedAt = now
        val before = session.season to session.episode
        main.postDelayed({
            if (webAlive && !isDestroyed && session.season to session.episode == before) playNext()
        }, 4_000)
    }

    // ---- Lifecycle / RAM hygiene ----------------------------------------------------------

    override fun onResume() {
        super.onResume()
        if (webAlive) { web.resumeTimers(); web.onResume() }
        immersive()
    }

    override fun onPause() {
        session.persist()
        if (webAlive) {
            web.evaluateJavascript(PlayerJs.PAUSE_ALL, null)
            web.onPause()
            web.pauseTimers()
        }
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        container.core.library.flush()
        // HOME / input switch / standby: release the decoder and WebView renderer immediately.
        if (!isChangingConfigurations && !isFinishing) finish()
    }

    private fun onRendererGone() {
        // Low-memory kill of the WebView renderer: destroy it, otherwise the app process crashes.
        session.persist()
        webAlive = false
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
        finish()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        io.cancel()
        runCatching { customCb?.onCustomViewHidden() }
        full.removeAllViews()
        if (webAlive) {
            webAlive = false
            web.apply {
                stopLoading()
                removeJavascriptInterface(PlayerJs.ANDROID_NAME)
                (parent as? ViewGroup)?.removeView(this)
                loadUrl("about:blank")
                clearHistory()
                removeAllViews()
                destroy()
            }
        }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_TYPE = "type"
        private const val EXTRA_ID = "id"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_POSTER = "poster"
        private const val EXTRA_BACKDROP = "backdrop"
        private const val EXTRA_SEASON = "season"
        private const val EXTRA_EPISODE = "episode"
        private const val EXTRA_START = "start"
        private const val EXTRA_ANILIST = "anilist"

        fun newIntent(
            ctx: Context, type: String, tmdbId: Long, title: String,
            posterPath: String?, backdropPath: String?,
            season: Int, episode: Int, startSeconds: Long, anilistId: Long?
        ): Intent = Intent(ctx, PlayerActivity::class.java)
            .putExtra(EXTRA_TYPE, type)
            .putExtra(EXTRA_ID, tmdbId)
            .putExtra(EXTRA_TITLE, title)
            .putExtra(EXTRA_POSTER, posterPath)
            .putExtra(EXTRA_BACKDROP, backdropPath)
            .putExtra(EXTRA_SEASON, season)
            .putExtra(EXTRA_EPISODE, episode)
            .putExtra(EXTRA_START, startSeconds)
            .putExtra(EXTRA_ANILIST, anilistId ?: -1L)
    }
}
