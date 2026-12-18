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
