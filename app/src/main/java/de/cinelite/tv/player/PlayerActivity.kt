package de.cinelite.tv.player

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.view.SurfaceView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import de.cinelite.core.StreamProbe
import org.json.JSONObject
import android.net.Uri
import de.cinelite.core.maskSecrets
import org.json.JSONTokener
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
import de.cinelite.ui.PLAYER_LOG
import de.cinelite.ui.PlayerChromeClient
import de.cinelite.ui.ShieldWebClient
import de.cinelite.ui.tapCenter
import de.cinelite.ui.installBridge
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
            openRoute(u)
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

    /**
     * Opens the canonical route. Direct streams (by extension, or detected by a parallel header probe
     * of the route) go to Media3; everything else plays as the WebView's top-level document.
     */
    private fun openRoute(u: String) {
        if (StreamProbe.looksLikeStream(u)) { startNative(u); return }
        Log.i(PLAYER_LOG, "open route: $u")
        web.loadUrl(u)
        io.launch {
            val stream = StreamProbe.resolve(container.core.http, u) ?: return@launch
            main.post { if (!isDestroyed && exo == null && currentUrl == u) startNative(stream) }
        }
    }

    /** Restarts the player activity on the current episode/position (fresh WebView or native player). */
    private fun restartPlayer() {
        session.persist()
        val t = session.target
        startActivity(
            newIntent(
                this, t.media.type, t.media.id, t.media.title, t.media.posterPath, t.media.backdropPath,
                session.season, session.episode, session.position, t.anilistId
            ).putExtra(EXTRA_RESTARTS, intent.getIntExtra(EXTRA_RESTARTS, 0) + 1)
        )
        finish()
    }

    private fun playNext() {
        if (exo != null) {
            // Native mode: the next route must be resolved again (it may be HTML) -> fresh player.
            if (session.advance() != null) restartPlayer()
            return
        }
        if (!webAlive) return
        val u = session.advance() ?: return
        hud.reset()
        hud.visible = false
        refreshHudMeta()
        hud.showToast(hud.label)
        currentUrl = u
        errorView.visibility = View.GONE
        loading.visibility = View.VISIBLE
        resetPlaybackTracking()
        web.stopLoading()
        openRoute(u)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); keepScreenOn = true }
        web = WebView(this).apply {
            // Focusable so a forwarded tap can activate playback; D-Pad keys are still consumed in
            // dispatchKeyEvent (HUD), so the page never gets a virtual-mouse pointer.
            isFocusable = true
            isFocusableInTouchMode = true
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
        web.installBridge(PlayerJs.bridge(PlayerJs.SEND_ANDROID))
        web.webViewClient = ShieldWebClient(
            lockHost = session.lockHost(),
            bridgeJs = PlayerJs.bridge(PlayerJs.SEND_ANDROID),
            onPageLoaded = { loading.visibility = View.GONE; armWatchdog() },
            onMainFrameError = { reason -> showError("Wiedergabe konnte nicht geladen werden ($reason).") },
            onRendererGone = ::onRendererGone
        )
        web.webChromeClient = PlayerChromeClient(::showCustom, ::hideCustom) { lastConsoleError = it }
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
        if (errorView.visibility == View.VISIBLE) return
        exo?.let { p -> nativeCommand(p, cmd, delta, label); return }
        if (!webAlive) return
        if (cmd == "pause" || cmd == "toggle") userPausedAt = SystemClock.uptimeMillis()
        if (cmd == "toggle" || cmd == "play") {
            // Starting needs real user activation (a scripted play() can be refused by the page):
            // forward a genuine tap; only pausing a running video goes through script.
            web.evaluateJavascript(PlayerJs.STATE) { state ->
                if (!webAlive) return@evaluateJavascript
                if (state?.contains("playing") == true) {
                    if (cmd == "toggle") { hud.markPaused(true); web.evaluateJavascript(PlayerJs.control("pause", 0), null) }
                    if (!hud.visible) hud.showToast(if (cmd == "toggle") "Pause" else "Play")
                } else {
                    activatePlayback()
                    if (!hud.visible) hud.showToast("Play")
                }
            }
            return
        }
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
            seek > 0 -> touchTarget().width * 0.85f
            seek < 0 -> touchTarget().width * 0.15f
            else -> touchTarget().width * 0.5f
        }
        val y = touchTarget().height * 0.5f
        if (seek == 0) tap(x, y) else { tap(x, y); main.postDelayed({ if (webAlive) tap(x, y) }, 140) }
    }

    private fun tap(x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        listOf(MotionEvent.ACTION_DOWN to t, MotionEvent.ACTION_UP to t + 60).forEach { (action, time) ->
            val ev = MotionEvent.obtain(t, time, action, x, y, 0)
            ev.source = InputDevice.SOURCE_TOUCHSCREEN
            touchTarget().dispatchTouchEvent(ev)
            ev.recycle()
        }
    }

    /** In HTML5 fullscreen the WebView is hidden: input must go to the fullscreen view instead. */
    private fun touchTarget(): View = customView ?: web

    /** Focus + genuine centre tap on the player: starts videos waiting for user activation, with sound. */
    private fun activatePlayback() {
        if (!webAlive) return
        val target = touchTarget()
        target.requestFocus()
        target.tapCenter()
        hud.markPaused(false)
    }

    /** Retry: stop whatever is loading and re-open the canonical route (never reload() an error page). */
    private fun reload() {
        val u = currentUrl ?: return
        errorView.visibility = View.GONE
        exo?.let { p ->
            Log.i(PLAYER_LOG, "retry (native)")
            loading.visibility = View.VISIBLE
            p.prepare(); p.play()
            return
        }
        if (!webAlive) { restartPlayer(); return }
        loading.visibility = View.VISIBLE
        Log.i(PLAYER_LOG, "retry: $u")
        resetPlaybackTracking()
        web.stopLoading()
        openRoute(u)
    }

    // ---- Playback probe (12 s) ------------------------------------------------------------

    private var pageLoadedAt = 0L
    private var lastEventAt = 0L
    private var lastBridgePaused: Boolean? = null
    private var userPausedAt = 0L
    private var activationHintShown = false

    private fun resetPlaybackTracking() {
        pageLoadedAt = 0L
        lastBridgePaused = null
        activationHintShown = false
    }

    /**
     * [PROBE_MS] after the page loaded, read the <video> state (non-destructively). Paused/not started ->
     * one automatic activation tap, re-checked after [REPROBE_MS]. Still not playing -> exact state on screen.
     */
    private fun armWatchdog() {
        val loadedAt = SystemClock.uptimeMillis()
        pageLoadedAt = loadedAt
        main.postDelayed({ probe(loadedAt, activated = false) }, PROBE_MS)
    }

    private fun probe(loadedAt: Long, activated: Boolean) {
        if (!webAlive || isDestroyed || pageLoadedAt != loadedAt || errorView.visibility == View.VISIBLE) return
        web.evaluateJavascript(PlayerJs.PROBE) { raw ->
            if (!webAlive || isDestroyed || pageLoadedAt != loadedAt) return@evaluateJavascript
            val p = parseProbe(raw)
            val userPaused = userPausedAt > loadedAt
            val eventsSeen = lastEventAt >= loadedAt
            Log.i(PLAYER_LOG, "probe(activated=$activated) $p events=$eventsSeen url=${web.url}")
            when {
                p == null -> Unit
                p.optBoolean("found") && p.optInt("error") > 0 -> showError(
                    "Videofehler ${p.optInt("error")} (${mediaErrorName(p.optInt("error"))}) ${p.optString("errorMsg")}\n" +
                        p.optString("src").take(120)
                )
                p.optBoolean("found") && !p.optBoolean("paused") && p.optDouble("currentTime", 0.0) > 0.0 -> Unit // playing
                userPaused -> Unit
                p.optBoolean("found") && p.optBoolean("ended") -> Unit
                // Cross-origin player that reports through the bridge and is running.
                !p.optBoolean("found") && eventsSeen && lastBridgePaused == false -> Unit
                !activated -> {
                    activatePlayback()
                    main.postDelayed({ probe(loadedAt, activated = true) }, REPROBE_MS)
                }
                p.optBoolean("found") -> showError(
                    "Video startet nicht (readyState=${p.optInt("readyState")}, networkState=${p.optInt("networkState")}, " +
                        "paused=${p.optBoolean("paused")}, ${p.optInt("width")}px)\n" + p.optString("src").take(120)
                )
                p.optInt("iframes") > 0 ->
                    // Cross-origin iframe without a readable <video>: report, but do not cover the player.
                    hud.showToast(if (eventsSeen) "OK drücken zum Abspielen" else "Player-Status unbekannt – OK drücken")
                else -> showError("Kein Video auf der Seite gefunden.\n${web.url.orEmpty().take(120)}")
            }
        }
    }

    private fun parseProbe(raw: String?): JSONObject? = runCatching {
        val s = JSONTokener(raw ?: return null).nextValue() as? String ?: return null
        JSONObject(s)
    }.getOrNull()

    private fun mediaErrorName(code: Int) = when (code) {
        1 -> "ABORTED"; 2 -> "NETWORK"; 3 -> "DECODE"; 4 -> "SRC_NOT_SUPPORTED"; else -> "UNKNOWN"
    }

    // ---- Native fast path (Media3) --------------------------------------------------------

    private var exo: ExoPlayer? = null

    /** Direct .m3u8/.mp4 stream: ExoPlayer on a SurfaceView, WebView released to free its renderer RAM. */
    private fun startNative(stream: String) {
        if (exo != null) return
        Log.i(PLAYER_LOG, "direct stream -> Media3: $stream")
        releaseWeb()
        val surface = SurfaceView(this)
        root.addView(surface, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val http = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(12_000)
            .setAllowCrossProtocolRedirects(true)
            .setUserAgent(WebSettings.getDefaultUserAgent(this).replace("; wv", ""))
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(http))
            .build()
        exo = player
        player.setVideoSurfaceView(surface)
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Log.e(PLAYER_LOG, "Media3 error ${error.errorCodeName}", error)
                showError("Stream-Fehler ${error.errorCodeName}\n${stream.take(120)}")
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) loading.visibility = View.GONE
                hud.markPaused(!isPlaying && !player.playWhenReady)
            }
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> loading.visibility = View.GONE
                    Player.STATE_BUFFERING -> if (!player.isPlaying) loading.visibility = View.VISIBLE
                    Player.STATE_ENDED -> if (session.target.isEpisodic) scheduleAutoNext()
                }
            }
        })
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime, decoderName: String,
                initializedTimestampMs: Long, initializationDurationMs: Long
            ) {
                val sw = decoderName.startsWith("c2.android.") || decoderName.startsWith("OMX.google.")
                Log.i(PLAYER_LOG, "video decoder: $decoderName (${if (sw) "software" else "hardware"}, ${initializationDurationMs} ms)")
            }
            override fun onVideoCodecError(eventTime: AnalyticsListener.EventTime, videoCodecError: Exception) {
                Log.e(PLAYER_LOG, "video codec error", videoCodecError)
            }
        })
        player.setMediaItem(MediaItem.fromUri(stream), session.position * 1000L)
        player.prepare()
        player.playWhenReady = true
        main.post(nativeTicker)
    }

    /** Feeds native progress through the same session/HUD path as the web bridge (1 s cadence). */
    private val nativeTicker = object : Runnable {
        override fun run() {
            val p = exo ?: return
            val dur = p.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.let { it / 1000.0 } ?: -1.0
            val event = if (p.isPlaying || p.playWhenReady) "timeupdate" else "pause"
            onBridgePayload("""{"type":"player","data":{"event":"$event","currentTime":${p.currentPosition / 1000.0},"duration":$dur}}""")
            main.postDelayed(this, 1_000)
        }
    }

    private fun nativeCommand(p: ExoPlayer, cmd: String, delta: Int, label: String?) {
        when (cmd) {
            "seek" -> { hud.nudge(delta); p.seekTo((p.currentPosition + delta * 1000L).coerceAtLeast(0L)) }
            "play" -> p.play()
            "pause" -> p.pause()
            else -> if (p.playWhenReady) p.pause() else p.play()
        }
        hud.markPaused(!p.playWhenReady)
        if (!hud.visible) hud.showToast(label ?: if (p.playWhenReady) "Play" else "Pause")
    }

    private fun releaseWeb() {
        if (!webAlive) return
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

    /** Last page console error (shown in the error box, so a failure is never a silent black screen). */
    private var lastConsoleError: String? = null

    private fun showError(reason: String) {
        loading.visibility = View.GONE
        val route = currentUrl?.let { runCatching { Uri.parse(it) }.getOrNull() }?.let { "${it.host}${it.path}" }.orEmpty()
        val console = lastConsoleError?.let { "\nKonsole: ${maskSecrets(it).take(160)}" }.orEmpty()
        Log.w(PLAYER_LOG, "PLAYER error: $reason | $route | ${lastConsoleError.orEmpty()}")
        errorView.text = "PLAYER · $route\n$reason$console\nOK = Erneut versuchen · Zurück = Beenden"
        errorView.visibility = View.VISIBLE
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
        fun onEvent(payload: String) = onBridgePayload(payload)
    }

    /** Any thread: web bridge (all frames) and native ticker share session + HUD updates. */
    private fun onBridgePayload(payload: String) {
            val u = session.onBridgeMessage(payload) ?: return
            val pos = session.position
            val dur = session.duration
            main.post {
                if (isDestroyed) return@post
                lastEventAt = SystemClock.uptimeMillis()
                lastBridgePaused = u.paused
                // Paused at 0 s: the player waits for user activation -> hint once.
                if (u.paused == true && u.currentTime < 1.0 && !activationHintShown && !hud.visible) {
                    activationHintShown = true
                    hud.showToast("OK drücken zum Abspielen")
                }
                hud.sync(pos, dur, u.paused)
                if (hud.label != session.label) refreshHudMeta()
                if (u.event == "ended" && session.target.isEpisodic) scheduleAutoNext()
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
            if ((webAlive || exo != null) && !isDestroyed && session.season to session.episode == before) playNext()
        }, 4_000)
    }

    // ---- Lifecycle / RAM hygiene ----------------------------------------------------------

    override fun onResume() {
        super.onResume()
        if (webAlive) { web.resumeTimers(); web.onResume() }
        immersive()
    }

    // onPause only persists: projector overlays (input/keystone/volume panels), permission prompts and
    // fullscreen transitions pause the activity briefly and must never stop the video.
    override fun onPause() {
        session.persist()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        container.core.library.flush()
        if (isChangingConfigurations) return
        // Really left (HOME / input switch / standby): stop media, then release decoder + renderer.
        exo?.pause()
        if (webAlive) {
            web.evaluateJavascript(PlayerJs.PAUSE_ALL, null)
            web.onPause()
            web.pauseTimers()
        }
        if (!isFinishing) finish()
    }

    /** Low-memory renderer kill: drop the dead WebView (else the process dies) and restart once. */
    private fun onRendererGone() {
        session.persist()
        webAlive = false
        (web.parent as? ViewGroup)?.removeView(web)
        web.destroy()
        if (intent.getIntExtra(EXTRA_RESTARTS, 0) < 1) restartPlayer()
        else showError("Der Web-Player wurde vom System beendet (zu wenig Speicher).")
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        io.cancel()
        runCatching { customCb?.onCustomViewHidden() }
        full.removeAllViews()
        exo?.let { it.release(); exo = null }
        releaseWeb()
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
        private const val EXTRA_RESTARTS = "restarts"
        private const val PROBE_MS = 12_000L
        private const val REPROBE_MS = 4_000L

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
