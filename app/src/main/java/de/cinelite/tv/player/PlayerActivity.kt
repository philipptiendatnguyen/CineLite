package de.cinelite.tv.player

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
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
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import coil3.SingletonImageLoader
import de.cinelite.core.PartyAction
import de.cinelite.core.PartyDriver
import de.cinelite.core.PlayTarget
import de.cinelite.core.PlaybackSession
import de.cinelite.core.PlayerJs
import de.cinelite.core.Quality
import de.cinelite.core.Route
import de.cinelite.core.StallWatch
import de.cinelite.core.StreamProbe
import de.cinelite.core.SyncJson
import de.cinelite.core.clockText
import de.cinelite.core.maskSecrets
import de.cinelite.core.seekStep
import de.cinelite.tv.App
import de.cinelite.tv.ui.TvFrame
import de.cinelite.ui.CineTheme
import de.cinelite.ui.FilmSurface
import de.cinelite.ui.NightAudioFx
import de.cinelite.ui.PLAYER_LOG
import de.cinelite.ui.PlayerChromeClient
import de.cinelite.ui.RingHost
import de.cinelite.ui.ShieldWebClient
import de.cinelite.ui.accentColor
import de.cinelite.ui.applyPlayerSettings
import de.cinelite.ui.bridgePayload
import de.cinelite.ui.buildNativePlayer
import de.cinelite.ui.describe
import de.cinelite.ui.installBridge
import de.cinelite.ui.noRouteText
import de.cinelite.ui.tapCenter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale
import kotlin.math.abs

/**
 * Full-screen TV player with a Compose overlay on top. Web players run in a WebView that never sees the
 * remote, direct streams in Media3; only one of them exists at a time. Leaving the player (BACK, HOME,
 * standby) saves progress and frees decoder and renderer. Sources, failover, resume position, skip and
 * next-episode logic live in the shared [PlaybackSession].
 */
class PlayerActivity : ComponentActivity() {

    private val core get() = (application as App).core
    private val ui = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())

    private lateinit var session: PlaybackSession
    private lateinit var party: PartyDriver
    private lateinit var hud: HudState
    private lateinit var root: FrameLayout
    /** Holds the web view or the video surface. */
    private lateinit var stage: FrameLayout
    private lateinit var full: FrameLayout

    private var web: WebView? = null
    private var exo: ExoPlayer? = null
    private var fx: NightAudioFx? = null
    private var openJob: Job? = null
    private var route: Route? = null

    private var customView: View? = null
    private var customCb: WebChromeClient.CustomViewCallback? = null
    private var backDown = false
    private var cancelledNext: Pair<Int, Int>? = null
    private var skipFor: Pair<Int, Int>? = null
    private var skipUntil = 0L
    private var scrobbledPaused: Boolean? = null

    private val mediaKeys = setOf(
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_NEXT
    )
    private val centerKeys = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)
    private val dpadKeys = centerKeys + setOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setBackgroundDrawable(null)   // the root is opaque black already
        val target = intent.getStringExtra(EXTRA_TARGET)?.let { runCatching { SyncJson.decodeFromString(PlayTarget.serializer(), it) }.getOrNull() }
        if (target == null) { finish(); return }
        session = PlaybackSession(core, target)
        party = PartyDriver(core.party)
        hud = HudState(target.media.title)
        hud.sync(target.startSeconds, 0L, null)
        // Poster bitmaps make room for the decoder buffers.
        SingletonImageLoader.get(this).memoryCache?.clear()
        buildUi()
        immersive()
        open { session.openNow() ?: session.open() }
        main.postDelayed(stallTicker, STALL_CHECK_MS)
        ui.launch { session.loadMeta(); refreshHud() }
        ui.launch { core.settings.config.map { it.nightAudio }.distinctUntilChanged().collect { applyAudio(it) } }
    }

    private fun current() = session.target.copy(season = session.season, episode = session.episode, startSeconds = session.position)
    private fun here() = session.season to session.episode

    private fun refreshHud() {
        hud.label = session.label
        hud.next = session.nextLabel
        hud.canFailover = session.canFailover
        hud.sources = core.router.enabled()
        hud.sourceId = route?.source?.id
    }

    // ---- Sources --------------------------------------------------------------------------

    /** Opens whatever [pick] returns for the current episode. */
    private fun open(pick: suspend () -> Route?) {
        openJob?.cancel()
        hud.reset()
        hud.loading = true
        hud.sync(session.position, 0L, null)
        resetTracking()
        openJob = ui.launch {
            val switching = route != null
            val r = pick()
            route = r
            refreshHud()
            if (r == null) { hud.loading = false; hud.status = null; hud.error = noRouteText(core); return@launch }
            hud.route = r.describe()
            hud.status = null
            if (switching) hud.showToast("${hud.label}  ·  ${r.describe()}")
            party.onStart(current())
            core.trackers.scrobble("start", current(), 0.0)
            if (r.native) startNative(r.url) else startWeb(r.url)
        }
    }

    /** The current source cannot play: continue on the next one, or say what went wrong. */
    private fun fail(reason: String) {
        Log.w(PLAYER_LOG, "PLAYER error: ${maskSecrets(reason)} | ${routePath()} | ${maskSecrets(lastConsoleError.orEmpty())}")
        if (session.canFailover) { failover(reason); return }
        hud.loading = false
        hud.visible = false
        val console = lastConsoleError?.let { "\nKonsole: ${maskSecrets(it).take(160)}" }.orEmpty()
        hud.error = "PLAYER · ${routePath()}\n${maskSecrets(reason)}$console"
    }

    private fun failover(reason: String) {
        val name = route?.source?.name ?: "Quelle"
        hud.visible = false
        open { hud.status = "$name spielt nicht. Nächste Quelle wird gesucht …"; session.failover(reason) }
    }

    /** The film goes on where it is while the other source is asked for the title. */
    private fun switchTo(id: String) {
        val name = hud.sources.firstOrNull { it.id == id }?.name ?: return
        if (id == route?.source?.id) return
        hud.visible = false
        hud.status = "$name wird geöffnet …"
        ui.launch {
            val r = session.switchTo(id)
            hud.status = null
            if (r == null) hud.showToast("$name kann diesen Titel nicht abspielen") else open { r }
        }
    }

    private fun routePath() = route?.url?.let { runCatching { Uri.parse(it) }.getOrNull() }?.let { "${it.host}${it.path}" }.orEmpty()

    private fun retry() {
        // The position survives, so a retry continues where the picture stopped.
        session.jump(session.season, session.episode, session.position)
        open { session.openNow() ?: session.open() }
    }

    private fun playNext() {
        if (!session.advance()) return
        cancelledNext = null
        hud.visible = false
        ui.launch { session.onEpisodeChanged() }
        open { session.openNow() ?: session.open() }
    }

    private fun skipIntro() {
        val to = hud.skipTo ?: return
        session.onSkipped()
        hud.skipTo = null
        hud.skipPill = false
        skipUntil = 0L
        command("seekTo", to.toInt(), "Intro übersprungen")
    }

    // ---- Views ----------------------------------------------------------------------------

    private fun fill() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); keepScreenOn = true }
        stage = FrameLayout(this)
        root.addView(stage, fill())
        full = FrameLayout(this).apply { visibility = View.GONE; setBackgroundColor(Color.BLACK); descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS }
        root.addView(full, fill())
        val actions = HudActions(
            toggle = { hud.bump(); command("toggle", 0, null) },
            next = ::playNext,
            cancelNext = { cancelledNext = here(); hud.upNext = false },
            skip = { hud.bump(); skipIntro() },
            failover = { failover("übersprungen") },
            source = ::switchTo,
            retry = ::retry,
            exit = ::finish
        )
        root.addView(ComposeView(this).apply {
            setContent {
                val accent by core.accentFlow.collectAsState(core.accentHex())
                val cfg by core.settings.config.collectAsState()
                CineTheme(cfg.theme, accentColor(accent), Quality.of(cfg.quality, (application as App).lowRam)) {
                    RingHost { TvFrame(cfg.overscan, navRows = 0) { PlayerHud(core, hud, actions) } }
                }
            }
        }, fill())
        setContentView(root)
    }

    private fun startWeb(url: String) {
        releaseNative()
        val w = web ?: WebView(this).also { v ->
            // Timers are stopped for the whole process when a film is left.
            v.resumeTimers()
            // Focusable so a forwarded tap can start playback; the remote's keys never reach the page.
            v.isFocusable = true
            v.isFocusableInTouchMode = true
            v.applyPlayerSettings()
            v.addJavascriptInterface(ProgressBridge(), PlayerJs.ANDROID_NAME)
            v.installBridge(PlayerJs.bridge(PlayerJs.SEND_ANDROID))
            v.webChromeClient = PlayerChromeClient(::showCustom, ::hideCustom) { lastConsoleError = it }
            stage.addView(v, fill())
            web = v
        }
        val opened = route
        w.webViewClient = ShieldWebClient(
            lockHost = session.lockHost(),
            bridgeJs = PlayerJs.bridge(PlayerJs.SEND_ANDROID),
            onPageLoaded = { hud.loading = false; armWatchdog() },
            onMainFrameError = { reason -> fail(reason) },
            onRendererGone = ::onRendererGone
        )
        Log.i(PLAYER_LOG, "open route: ${maskSecrets(url)}")
        w.stopLoading()
        w.loadUrl(url)
        // With another source at hand a silent server is given up early.
        val limit = if (session.canFailover) SWITCH_MS else LOAD_MS
        main.postDelayed({ if (route === opened && pageLoadedAt == 0L && lastEventAt == 0L && hud.error == null) fail("Keine Antwort nach ${limit / 1000} s") }, limit)
        // An address that turns out to be a plain stream plays natively instead.
        ui.launch {
            val stream = StreamProbe.resolve(core.http, url) ?: return@launch
            if (!isDestroyed && route === opened && exo == null) startNative(stream)
        }
    }

    @OptIn(UnstableApi::class)
    private fun startNative(stream: String) {
        releaseWeb()
        Log.i(PLAYER_LOG, "direct stream -> Media3: ${maskSecrets(stream)}")
        val player = exo ?: buildNativePlayer(this).also { p ->
            stage.addView(FilmSurface(this, p), fill().apply { gravity = Gravity.CENTER })
            p.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) = fail("Stream-Fehler ${error.errorCodeName}")
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) hud.loading = false
                    hud.markPaused(!isPlaying && !p.playWhenReady)
                }
                override fun onPlaybackStateChanged(state: Int) {
                    when (state) {
                        Player.STATE_READY -> hud.loading = false
                        Player.STATE_BUFFERING -> if (!p.isPlaying) hud.loading = true
                        else -> Unit
                    }
                }
                override fun onTracksChanged(tracks: Tracks) { hud.audio = p.choices(C.TRACK_TYPE_AUDIO); hud.subs = p.choices(C.TRACK_TYPE_TEXT) }
                // shortcut: text only, subtitles that are pictures (DVD, Blu-ray) stay invisible; media3-ui's SubtitleView would draw them
                override fun onCues(cueGroup: CueGroup) { hud.cue = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n") }
            })
            p.addAnalyticsListener(object : AnalyticsListener {
                override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                    val software = decoderName.startsWith("c2.android.") || decoderName.startsWith("OMX.google.")
                    Log.i(PLAYER_LOG, "video decoder: $decoderName (${if (software) "software" else "hardware"}, $initializationDurationMs ms)")
                }
                override fun onVideoCodecError(eventTime: AnalyticsListener.EventTime, videoCodecError: Exception) { Log.e(PLAYER_LOG, "video codec error", videoCodecError) }
            })
            fx = NightAudioFx(p).also { it.apply(core.settings.value.nightAudio) }
            exo = p
        }
        player.setMediaItem(MediaItem.fromUri(stream), session.position * 1000L)
        player.prepare()
        player.playWhenReady = true
        main.removeCallbacks(nativeTicker)
        main.postDelayed(nativeTicker, 1_000)
    }

    private fun ExoPlayer.choices(type: Int): List<TrackChoice> {
        fun change(block: TrackSelectionParameters.Builder.() -> Unit) { trackSelectionParameters = trackSelectionParameters.buildUpon().apply(block).build() }
        val tracks = currentTracks.groups.filter { it.type == type && it.isSupported }.mapIndexed { i, g ->
            val f = g.getTrackFormat(0)
            val language = f.language?.let { Locale.forLanguageTag(it).getDisplayLanguage(Locale.GERMAN) }?.takeIf { it.isNotBlank() }
            TrackChoice(listOfNotNull(language, f.label).distinct().joinToString(" · ").ifEmpty { "Spur ${i + 1}" }, g.isSelected) {
                change { setTrackTypeDisabled(type, false); setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, 0)) }
            }
        }
        return if (type != C.TRACK_TYPE_TEXT || tracks.isEmpty()) tracks
        else listOf(TrackChoice("Ohne Untertitel", tracks.none { it.selected }) { change { setTrackTypeDisabled(type, true) } }) + tracks
    }

    /** Native progress takes the same way as the web bridge, once a second. */
    private val nativeTicker = object : Runnable {
        override fun run() {
            val p = exo ?: return
            if (p.playbackState == Player.STATE_READY || p.playbackState == Player.STATE_ENDED) onBridgePayload(p.bridgePayload())
            main.postDelayed(this, 1_000)
        }
    }

    private fun releaseWeb() {
        val w = web ?: return
        web = null
        hideCustom()
        w.stopLoading()
        w.removeJavascriptInterface(PlayerJs.ANDROID_NAME)
        (w.parent as? ViewGroup)?.removeView(w)
        w.loadUrl("about:blank")
        w.clearHistory()
        w.removeAllViews()
        w.destroy()
    }

    private fun releaseNative() {
        val p = exo ?: return
        exo = null
        main.removeCallbacks(nativeTicker)
        fx?.release(); fx = null
        p.release()
        stage.removeAllViews()
        web?.let { stage.addView(it, fill()) }
    }

    private fun applyAudio(mode: Int) {
        fx?.apply(mode)
        if (lastEventAt > 0) web?.evaluateJavascript(PlayerJs.control("audio", mode), null)
    }

    // ---- Remote control -------------------------------------------------------------------

    /**
     * Nothing on screen: LEFT/RIGHT jump 10 s, further while held, OK pauses (or takes what is offered), UP/DOWN
     * open the panel, BACK leaves. With a panel or card the D-pad moves in it and BACK closes it. Media keys
     * always work.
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
                    hud.error != null -> finish()
                    customView != null -> hideCustom()
                    hud.visible -> hud.visible = false
                    hud.upNext -> { cancelledNext = here(); hud.upNext = false }
                    else -> finish()
                }
            }
            return true
        }
        if (hud.error != null) return super.dispatchKeyEvent(event)
        when (code) {
            KeyEvent.KEYCODE_MEDIA_REWIND -> return wind(event, -1)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> return wind(event, 1)
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT ->
                if (!hud.takesKeys || hud.visible && hud.onBar) return wind(event, if (code == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1)
        }
        if (code in mediaKeys) {
            if (first) when (code) {
                KeyEvent.KEYCODE_MEDIA_PLAY -> command("play", 0, "Play")
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { hud.markPaused(true); command("pause", 0, null); showHud() }
                KeyEvent.KEYCODE_MEDIA_NEXT -> playNext()
                else -> { command("toggle", 0, null); showHud() }
            }
            return true
        }
        if (hud.takesKeys) { hud.bump(); return super.dispatchKeyEvent(event) }
        if (code in dpadKeys) {
            if (first) when {
                code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN -> showHud()
                hud.skipPill -> skipIntro()
                hud.okOffer != null -> failover("steht")
                else -> { command("toggle", 0, null); showHud() }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private var steppedAt = 0L

    /** Steps add up while the key is held; the film jumps once, when it is let go. */
    private fun wind(event: KeyEvent, dir: Int): Boolean {
        main.removeCallbacks(jump)
        if (event.action != KeyEvent.ACTION_DOWN) { jump.run(); return true }
        if (event.repeatCount == 0 || event.eventTime - steppedAt >= STEP_MS) {
            steppedAt = event.eventTime
            hud.pending += dir * seekStep(event.eventTime - event.downTime)
            hud.bump()
            if (!hud.visible) hud.showToast((if (hud.pending < 0) "−" else "+") + abs(hud.pending) + " s" + if (hud.duration > 0) "  ·  " + clockText(hud.position()) else "")
        }
        // A window that opens in between keeps the release of the key.
        main.postDelayed(jump, LOST_KEY_MS)
        return true
    }

    private val jump = Runnable {
        val by = hud.pending
        hud.pending = 0
        if (by != 0) command("seek", by, null)
    }

    private fun showHud() {
        refreshHud()
        hud.toast = null
        hud.visible = true
        hud.bump()
    }

    /** [label] is shown while the panel is hidden. */
    private fun command(cmd: String, value: Int, label: String?) {
        if (hud.error != null) return
        exo?.let { nativeCommand(it, cmd, value, label); return }
        val w = web ?: return
        if (cmd == "pause" || cmd == "toggle") userPausedAt = SystemClock.uptimeMillis()
        when (cmd) {
            "toggle", "play" -> w.evaluateJavascript(PlayerJs.STATE) { state ->
                if (web !== w) return@evaluateJavascript
                val playing = state?.contains("playing") == true || (state?.contains("none") == true && lastEventAt > 0 && !hud.paused)
                when {
                    playing && cmd == "toggle" -> { hud.markPaused(true); send(w, "pause", 0) }
                    // A script first: a tap may hit an advert that lies over the player, and nothing would happen.
                    !playing && lastEventAt > 0 -> { hud.markPaused(false); send(w, "play", 0); main.postDelayed({ insist(w) }, INSIST_MS) }
                    !playing -> activatePlayback()
                }
                if (!hud.visible) hud.showToast(if (playing && cmd == "toggle") "Pause" else "Play")
            }
            else -> {
                if (cmd == "seek") hud.nudge(value)
                if (!hud.visible && label != null) hud.showToast(label)
                send(w, cmd, value)
            }
        }
    }

    private fun send(w: WebView, cmd: String, value: Int) = w.evaluateJavascript(PlayerJs.control(cmd, value)) { result ->
        // The command already went down to every frame; only a page that never reported gets the tap as well.
        if (web === w && result?.contains("ok") != true && lastEventAt == 0L && cmd != "seekTo") fallbackGesture(if (cmd == "seek") value else 0)
    }

    /** Last resort for silent players: a tap in the middle toggles, a double tap at the side jumps. */
    private fun fallbackGesture(seek: Int) {
        val v = touchTarget() ?: return
        val x = v.width * when { seek > 0 -> 0.85f; seek < 0 -> 0.15f; else -> 0.5f }
        val y = v.height * 0.5f
        tap(x, y)
        if (seek != 0) main.postDelayed({ tap(x, y) }, 140)
    }

    private fun tap(x: Float, y: Float) {
        val v = touchTarget() ?: return
        val t = SystemClock.uptimeMillis()
        listOf(MotionEvent.ACTION_DOWN to t, MotionEvent.ACTION_UP to t + 60).forEach { (action, time) ->
            val ev = MotionEvent.obtain(t, time, action, x, y, 0)
            ev.source = InputDevice.SOURCE_TOUCHSCREEN
            v.dispatchTouchEvent(ev)
            ev.recycle()
        }
    }

    /** In HTML5 fullscreen the web view is hidden, so input goes to the fullscreen view. */
    private fun touchTarget(): View? = customView ?: web

    /** Some pages start for a real touch only. */
    private fun insist(w: WebView) {
        if (web === w) w.evaluateJavascript(PlayerJs.PROBE) { raw ->
            val p = parseProbe(raw)
            if (web === w && !hud.paused && p?.optBoolean("found") == true && (p.optBoolean("paused") || p.optInt("readyState") == 0)) activatePlayback()
        }
    }

    private fun activatePlayback() {
        val target = touchTarget() ?: return
        target.requestFocus()
        target.tapCenter()
        hud.markPaused(false)
    }

    private fun nativeCommand(p: ExoPlayer, cmd: String, value: Int, label: String?) {
        when (cmd) {
            "seek" -> { hud.nudge(value); p.seekTo((p.currentPosition + value * 1000L).coerceAtLeast(0L)) }
            "seekTo" -> p.seekTo(value * 1000L)
            "play" -> p.play()
            "pause" -> p.pause()
            else -> if (p.playWhenReady) p.pause() else p.play()
        }
        hud.markPaused(!p.playWhenReady)
        if (!hud.visible && (label != null || cmd != "seek")) hud.showToast(label ?: if (p.playWhenReady) "Play" else "Pause")
    }

    // ---- Playback check for web players ---------------------------------------------------

    private var pageLoadedAt = 0L
    private var lastEventAt = 0L
    private var userPausedAt = 0L
    private var hintShown = false
    /** Shown in the error card, so a failure is never just a black picture. */
    private var lastConsoleError: String? = null
    private var watch = StallWatch()

    private val stallTicker = object : Runnable {
        override fun run() {
            hud.stalled = !hud.paused && watch.stalled(SystemClock.uptimeMillis())
            main.postDelayed(this, STALL_CHECK_MS)
        }
    }

    private fun resetTracking() {
        watch = StallWatch()
        pageLoadedAt = 0L; lastEventAt = 0L
        lastConsoleError = null
        hintShown = false
    }

    /** Some time after loading, read the video state. Not started: one tap, then a second look. */
    private fun armWatchdog() {
        val loadedAt = SystemClock.uptimeMillis()
        pageLoadedAt = loadedAt
        main.postDelayed({ probe(loadedAt, activated = false) }, PROBE_MS)
    }

    private fun probe(loadedAt: Long, activated: Boolean) {
        val w = web ?: return
        if (isDestroyed || pageLoadedAt != loadedAt || hud.error != null) return
        w.evaluateJavascript(PlayerJs.PROBE) { raw ->
            if (web !== w || pageLoadedAt != loadedAt) return@evaluateJavascript
            val p = parseProbe(raw) ?: return@evaluateJavascript
            val found = p.optBoolean("found")
            val events = lastEventAt >= loadedAt
            Log.i(PLAYER_LOG, "probe(activated=$activated) found=$found ready=${p.optInt("readyState")} paused=${p.optBoolean("paused")} events=$events")
            when {
                found && p.optInt("error") > 0 -> fail("Videofehler ${p.optInt("error")} (${mediaErrorName(p.optInt("error"))}) ${p.optString("errorMsg")}")
                found && !p.optBoolean("paused") && p.optDouble("currentTime", 0.0) > 0.0 -> Unit
                userPausedAt > loadedAt || (found && p.optBoolean("ended")) -> Unit
                !found && events && !hud.paused -> Unit
                !activated -> { activatePlayback(); main.postDelayed({ probe(loadedAt, activated = true) }, REPROBE_MS) }
                found -> fail("Video startet nicht (readyState=${p.optInt("readyState")}, networkState=${p.optInt("networkState")}, ${p.optInt("width")}px)")
                // A foreign frame that stays silent: say so, but do not cover a film that may be running.
                p.optInt("iframes") > 0 -> hud.showToast(if (events) "OK drücken zum Abspielen" else "Player meldet sich nicht. OK drücken")
                else -> fail("Kein Video auf der Seite gefunden.")
            }
        }
    }

    private fun parseProbe(raw: String?): JSONObject? = runCatching { JSONObject(JSONTokener(raw ?: return null).nextValue() as? String ?: return null) }.getOrNull()

    private fun mediaErrorName(code: Int) = when (code) { 1 -> "ABORTED"; 2 -> "NETWORK"; 3 -> "DECODE"; 4 -> "SRC_NOT_SUPPORTED"; else -> "UNKNOWN" }

    // ---- HTML5 fullscreen -----------------------------------------------------------------

    private fun showCustom(v: View, cb: WebChromeClient.CustomViewCallback) {
        customView = v; customCb = cb
        full.addView(v, fill())
        full.visibility = View.VISIBLE
        web?.visibility = View.GONE
        immersive()
    }

    private fun hideCustom() {
        customView?.let { full.removeView(it) }
        full.visibility = View.GONE
        web?.visibility = View.VISIBLE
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

    // ---- Progress, offers, watch party ----------------------------------------------------

    inner class ProgressBridge {
        @JavascriptInterface
        fun onEvent(payload: String) { main.post { if (!isDestroyed) onBridgePayload(payload) } }
    }

    private fun onBridgePayload(payload: String) {
        if (PlayerJs.audioRefused(payload)) { hud.audioRefused = true; return }
        val before = here()
        val u = session.onBridgeMessage(payload) ?: return
        val now = SystemClock.uptimeMillis()
        if (lastEventAt == 0L) {
            hud.loading = false
            core.settings.value.nightAudio.let { if (it != 0) web?.evaluateJavascript(PlayerJs.control("audio", it), null) }
        }
        lastEventAt = now
        // Paused at second 0: the player waits for a key press. Say so once.
        if (u.paused == true && u.currentTime < 1.0 && !hintShown && !hud.visible) { hintShown = true; hud.showToast("OK drücken zum Abspielen") }
        hud.sync(session.position, session.duration, u.paused)
        hud.ended = u.ended
        if (before != here()) { ui.launch { session.onEpisodeChanged() }; refreshHud() }

        val offer = session.offer(u.ended)
        hud.upNext = offer.upNext && cancelledNext != here()
        hud.skipTo = offer.skipTo
        // The pill takes over OK, so it only stays for a moment; the panel keeps the button.
        if (offer.skipTo != null && skipFor != here()) { skipFor = here(); skipUntil = now + SKIP_PILL_MS }
        hud.skipPill = offer.skipTo != null && now < skipUntil

        u.paused?.let { p ->
            watch.report(u.currentTime, !p, now)
            if (p != scrobbledPaused) {
                if (scrobbledPaused != null) core.trackers.scrobble(if (p) "pause" else "start", current(), percent())
                scrobbledPaused = p
            }
        }
        party.onUpdate(u, current()).forEach { a ->
            when (a) {
                PartyAction.Play -> command("play", 0, "Play")
                PartyAction.Pause -> command("pause", 0, "Pause")
                is PartyAction.Seek -> command("seekTo", a.seconds, "Abgeglichen")
                is PartyAction.Open -> if (a.target.media.key == session.target.media.key) {
                    session.jump(a.target.season, a.target.episode, a.target.startSeconds)
                    open { session.openNow() ?: session.open() }
                } else { startActivity(newIntent(this, a.target)); finish() }
            }
        }
    }

    private fun percent() = if (session.duration > 0) session.position * 100.0 / session.duration else 0.0

    // ---- Lifecycle ------------------------------------------------------------------------

    override fun onResume() {
        super.onResume()
        web?.let { it.resumeTimers(); it.onResume() }
        immersive()
    }

    // Volume and keystone panels of projectors pause the activity for a moment; that must not stop the film.
    override fun onPause() {
        if (::session.isInitialized) session.persist()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        core.library.flush()
        if (isChangingConfigurations || !::session.isInitialized) return
        // Really left (HOME, input switch, standby): stop the media, then free decoder and renderer.
        exo?.pause()
        web?.let { it.evaluateJavascript(PlayerJs.PAUSE_ALL, null); it.onPause(); it.pauseTimers() }
        if (session.duration > 0) core.trackers.scrobble("pause", current(), percent())
        if (!isFinishing) finish()
    }

    /** The system killed the web renderer (low memory). One fresh start, then an honest message. */
    private fun onRendererGone() {
        session.persist()
        val dead = web
        web = null
        dead?.let { (it.parent as? ViewGroup)?.removeView(it); it.destroy() }
        if (intent.getBooleanExtra(EXTRA_RESTARTED, false)) fail("Der Web-Player wurde vom System beendet (zu wenig Speicher).")
        else { startActivity(newIntent(this, current()).putExtra(EXTRA_RESTARTED, true)); finish() }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        ui.cancel()
        if (::stage.isInitialized) {
            runCatching { customCb?.onCustomViewHidden() }
            full.removeAllViews()
            releaseNative()
            releaseWeb()
        }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_TARGET = "target"
        private const val EXTRA_RESTARTED = "restarted"
        private const val PROBE_MS = 12_000L
        private const val REPROBE_MS = 4_000L
        private const val LOAD_MS = 25_000L
        private const val SWITCH_MS = 8_000L
        private const val SKIP_PILL_MS = 12_000L
        private const val STALL_CHECK_MS = 2_000L
        private const val INSIST_MS = 700L
        /** A held key steps this often. */
        private const val STEP_MS = 220L
        private const val LOST_KEY_MS = 900L

        fun newIntent(ctx: Context, t: PlayTarget): Intent =
            Intent(ctx, PlayerActivity::class.java).putExtra(EXTRA_TARGET, SyncJson.encodeToString(PlayTarget.serializer(), t.copy(media = t.media.slim())))
    }
}
