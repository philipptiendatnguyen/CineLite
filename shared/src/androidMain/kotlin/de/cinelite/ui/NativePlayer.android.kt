package de.cinelite.ui

import android.content.Context
import android.media.audiofx.AudioEffect
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.util.Log
import android.view.SurfaceView
import android.webkit.WebSettings
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import de.cinelite.core.NightAudio
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** One place that configures Media3 for both Android players. */
@OptIn(UnstableApi::class)
fun buildNativePlayer(ctx: Context): ExoPlayer {
    val http = DefaultHttpDataSource.Factory()
        .setConnectTimeoutMs(8_000).setReadTimeoutMs(12_000)
        .setAllowCrossProtocolRedirects(true)
        .setUserAgent(WebSettings.getDefaultUserAgent(ctx).replace("; wv", ""))
    return ExoPlayer.Builder(ctx).setMediaSourceFactory(DefaultMediaSourceFactory(ctx).setDataSourceFactory(http)).build()
}

/** The picture of [player]. A plain SurfaceView stretches every film to its own shape; this one takes the shape of the film. */
class FilmSurface(ctx: Context, player: ExoPlayer) : SurfaceView(ctx), Player.Listener {
    private var shape = 0f

    init {
        player.addListener(this)
        player.setVideoSurfaceView(this)
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) {
        // Nothing to go by between two films.
        if (videoSize.height == 0) return
        shape = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (shape == 0f) setMeasuredDimension(w, h)
        else if (w > h * shape) setMeasuredDimension((h * shape).roundToInt(), h)
        else setMeasuredDimension(w, (w / shape).roundToInt())
    }
}

/** Same JSON as the web bridge, so progress, skip offers and the watch party do not care who plays. */
fun ExoPlayer.bridgePayload(): String {
    val dur = duration.takeIf { it != C.TIME_UNSET && it > 0 }?.let { it / 1000.0 } ?: -1.0
    val event = when { playbackState == Player.STATE_ENDED -> "ended"; playWhenReady -> "timeupdate"; else -> "pause" }
    return """{"type":"player","data":{"event":"$event","currentTime":${currentPosition / 1000.0},"duration":$dur}}"""
}

/**
 * Night mode on the player's own audio session: compressor plus limiter from Android 9, a plain gain stage
 * before that. Many projectors ship without these effects; then playback simply stays as it is.
 */
@OptIn(UnstableApi::class)
class NightAudioFx(private val player: ExoPlayer) {
    private var effects: List<AudioEffect> = emptyList()
    private var mode = NightAudio.OFF

    private val listener = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) = rebuild()
    }

    init { player.addListener(listener) }

    fun apply(mode: Int) {
        if (mode == this.mode) return
        this.mode = mode
        rebuild()
    }

    private fun rebuild() {
        effects.forEach { e -> runCatching { e.enabled = false; e.release() } }
        effects = emptyList()
        val session = player.audioSessionId
        if (mode == NightAudio.OFF || session == C.AUDIO_SESSION_ID_UNSET) return
        val fx = (if (Build.VERSION.SDK_INT >= 28) runCatching { dynamics(session) }.onFailure { Log.w(PLAYER_LOG, "DynamicsProcessing unavailable: $it") }.getOrNull() else null)
            ?: runCatching { LoudnessEnhancer(session).apply { setTargetGain(if (mode == NightAudio.DIALOGUE) 900 else 600) } }
                .onFailure { Log.w(PLAYER_LOG, "LoudnessEnhancer unavailable: $it") }.getOrNull()
        if (fx != null) { runCatching { fx.enabled = true }; effects = listOf(fx) }
    }

    @RequiresApi(28)
    private fun dynamics(session: Int): DynamicsProcessing {
        val voice = if (mode == NightAudio.DIALOGUE) 5f else 0f
        // The only variant Android's own effect library implements; the other one is rejected.
        val cfg = DynamicsProcessing.Config.Builder(DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2, true, 3, true, 1, false, 0, true).build()
        return DynamicsProcessing(0, session, cfg).apply {
            setPreEqBandAllChannelsTo(0, DynamicsProcessing.EqBand(true, 900f, -voice / 3))
            setPreEqBandAllChannelsTo(1, DynamicsProcessing.EqBand(true, 4_000f, voice))
            setPreEqBandAllChannelsTo(2, DynamicsProcessing.EqBand(true, 20_000f, 0f))
            setMbcBandAllChannelsTo(0, DynamicsProcessing.MbcBand(true, 20_000f, 5f, 250f, 5f, -36f, 12f, -80f, 1f, 0f, 10f))
            setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -2f, 0f))
        }
    }

    fun release() {
        player.removeListener(listener)
        mode = NightAudio.OFF
        rebuild()
    }
}

/** Direct streams in the touch player: Media3, driven by the same commands as the web view. */
@Composable
internal fun NativeStreamPlayer(url: String, startSeconds: Long, controller: EmbedController, onMessage: (String) -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latest by rememberUpdatedState(onMessage)
    val player = remember { buildNativePlayer(ctx.applicationContext) }
    val fx = remember { NightAudioFx(player) }
    LaunchedEffect(url) {
        player.setMediaItem(MediaItem.fromUri(url), startSeconds * 1000)
        player.prepare()
        player.playWhenReady = true
    }
    LaunchedEffect(player) {
        while (true) {
            delay(1_000)
            if (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED) latest(player.bridgePayload())
        }
    }
    DisposableEffect(player, lifecycle) {
        controller.exec = { js ->
            val (cmd, n) = Regex("""__cineCmd\('(\w+)',(-?\d+)\)""").find(js)?.destructured?.let { (c, v) -> c to v.toLong() } ?: ("" to 0L)
            when (cmd) {
                "toggle" -> player.playWhenReady = !player.playWhenReady
                "play" -> player.play()
                "pause" -> player.pause()
                "seek" -> player.seekTo((player.currentPosition + n * 1000).coerceAtLeast(0))
                "seekTo" -> player.seekTo(n * 1000)
                "audio" -> fx.apply(n.toInt())
            }
        }
        val errors = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { controller.onFailure?.invoke("PLAYER · ${error.errorCodeName}") }
        }
        player.addListener(errors)
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) player.pause() }
        lifecycle.addObserver(obs)
        onDispose {
            lifecycle.removeObserver(obs)
            controller.exec = null
            fx.release()
            player.release()
        }
    }
    Box(modifier, Alignment.Center) { AndroidView({ c -> FilmSurface(c, player).also { it.keepScreenOn = true } }) }
}
