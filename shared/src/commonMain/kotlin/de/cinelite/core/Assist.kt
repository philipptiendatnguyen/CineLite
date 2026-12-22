package de.cinelite.core

import androidx.compose.runtime.Immutable
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

/** An intro or outro in seconds. [exact] = from community data, otherwise the manual fallback. */
@Immutable
data class SkipSegment(val start: Double, val end: Double, val intro: Boolean, val exact: Boolean)

@Serializable
private class AniSkipDto(val found: Boolean = false, val results: List<Hit> = emptyList()) {
    @Serializable class Hit(val interval: Interval, val skipType: String = "")
    @Serializable class Interval(val startTime: Double = 0.0, val endTime: Double = 0.0)
}

object SkipTimes {
    suspend fun fetch(http: HttpClient, malId: Long, episode: Int): List<SkipSegment> = try {
        val r = http.get("https://api.aniskip.com/v2/skip-times/$malId/$episode?types=op&types=ed&episodeLength=0")
        if (r.status.isSuccess()) parse(r.bodyAsText()) else emptyList()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    fun parse(json: String): List<SkipSegment> =
        LenientJson.decodeFromString(AniSkipDto.serializer(), json).results
            .filter { it.interval.endTime > it.interval.startTime }
            .map { SkipSegment(it.interval.startTime, it.interval.endTime, it.skipType == "op", exact = true) }
}

/** Seconds one step jumps while LEFT or RIGHT is held: the longer, the further. */
fun seekStep(heldMs: Long): Int = if (heldMs < 1_500) 10 else if (heldMs < 4_000) 30 else 60

/**
 * Notices a film that stands still although nobody paused it. Players report every second or only now and then,
 * so the silence is measured against the rhythm this one had so far. Not judged before it has started to move.
 */
class StallWatch {
    private var at = -1.0
    private var movedAt = 0L
    private var rhythm = 0L

    fun report(position: Double, running: Boolean, now: Long) {
        if (!running) { at = -1.0; return }
        if (position == at) return
        if (at >= 0) (now - movedAt).let { rhythm = if (rhythm == 0L) it else (rhythm * 3 + it) / 4 }
        at = position
        movedAt = now
    }

    fun stalled(now: Long): Boolean = at >= 0 && rhythm > 0 && now - movedAt > maxOf(8_000L, rhythm * 3)
}

/** What the player should offer at the current position. */
@Immutable
data class Offer(val skipTo: Long? = null, val upNext: Boolean = false)

object PlaybackAssist {
    /** The pill for the manual jump is offered this long when no exact times are known. */
    private const val MANUAL_WINDOW = 180L
    private const val TAIL_SECONDS = 20L

    /**
     * [manualSkip]: seconds the fallback jumps ahead (0 = off); used for episodes without community data.
     * The next episode is offered from the start of the outro, or for the last [TAIL_SECONDS] seconds.
     */
    fun offer(position: Long, duration: Long, episodic: Boolean, hasNext: Boolean, segments: List<SkipSegment>, manualSkip: Int, ended: Boolean): Offer {
        val intro = segments.firstOrNull { it.intro && position >= it.start && position < it.end - 2 }
        val skipTo = when {
            !episodic || ended -> null
            intro != null -> intro.end.toLong()
            segments.none { it.intro } && manualSkip > 0 && position in 5..MANUAL_WINDOW -> position + manualSkip
            else -> null
        }
        val outro = segments.firstOrNull { !it.intro }
        val late = duration > 120 && position >= duration - TAIL_SECONDS
        val inOutro = outro != null && duration > 0 && position >= outro.start && outro.start > duration * 0.6
        return Offer(skipTo, upNext = hasNext && (ended || late || inOutro))
    }
}
