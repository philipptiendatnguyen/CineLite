package de.cinelite.core

import androidx.compose.runtime.Immutable
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * Reads a server-sent-event stream until it ends. [onEvent] gets the event name and its data line.
 * The server writes a comment line every few seconds, so a silent connection is a dead one.
 */
suspend fun HttpClient.readEvents(url: String, token: String, device: String, onEvent: suspend (String, String) -> Unit): Int =
    prepareGet(url) {
        if (token.isNotBlank()) header(HttpHeaders.Authorization, "Bearer $token")
        header("X-Device", device)
        header(HttpHeaders.Accept, "text/event-stream")
        timeout { requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS; socketTimeoutMillis = 45_000 }
    }.execute { r ->
        if (!r.status.isSuccess()) return@execute r.status.value
        val ch = r.bodyAsChannel()
        var name = "message"
        while (true) {
            val line = ch.readUTF8Line() ?: break
            when {
                line.startsWith("event:") -> name = line.substring(6).trim()
                line.startsWith("data:") -> { onEvent(name, line.substring(5).trim()); name = "message" }
            }
        }
        200
    }

@Immutable
@Serializable
data class PartyMember(val id: String, val name: String = "", val ready: Boolean = false)

/** The room as the server sees it. [position] was true [age] milliseconds before it was sent. */
@Immutable
@Serializable
data class PartyState(
    val room: String = "",
    val rev: Long = 0,
    val by: String = "",
    val media: Media? = null,
    val season: Int = 1,
    val episode: Int = 1,
    val playing: Boolean = false,
    val position: Double = 0.0,
    val age: Long = 0,
    val members: List<PartyMember> = emptyList()
)

object PartySync {
    const val MAX_DRIFT = 2.0

    /** Where playback should be now, [sinceReceived] ms after the state arrived. */
    fun expected(s: PartyState, sinceReceived: Long): Double =
        if (s.playing) s.position + (s.age + sinceReceived) / 1000.0 else s.position

    /** Seconds to jump, or null while this device is close enough to the others. */
    fun correction(s: PartyState, sinceReceived: Long, local: Double): Int? {
        val d = expected(s, sinceReceived) - local
        return if (abs(d) > MAX_DRIFT) d.toInt() else null
    }
}

/** Client of one watch-party room on the sync server: no chat, just who is ready and what is playing. */
class PartyClient(
    private val http: HttpClient,
    private val scope: CoroutineScope,
    private val server: () -> String,
    private val token: () -> String,
    val device: String
) {
    private val _state = MutableStateFlow<PartyState?>(null)
    val state: StateFlow<PartyState?> = _state.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    var receivedAt = 0L
        private set
    private var job: Job? = null
    private var name = ""

    val active: Boolean get() = _state.value != null

    private fun base() = server().trim().trimEnd('/').removeSuffix("/sync").ifBlank { throw SyncException("Für eine Watch Party wird der eigene Sync-Server gebraucht.") }

    private suspend fun post(path: String, json: String): String {
        val r = http.post("${base()}/party$path") {
            token().takeIf { it.isNotBlank() }?.let { header(HttpHeaders.Authorization, "Bearer $it") }
            header("X-Device", device)
            contentType(ContentType.Application.Json)
            setBody(json)
        }
        if (r.status.value == 404) throw SyncException(if (path.isEmpty()) "Der Sync-Server ist zu alt. Bitte auf 1.1.0 aktualisieren." else "Diesen Raum gibt es nicht (mehr).")
        if (!r.status.isSuccess()) throw SyncException("Sync-Server: HTTP ${r.status.value}.")
        return r.bodyAsText()
    }

    private suspend fun guarded(block: suspend () -> Unit) = try {
        _error.value = null
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        _error.value = maskSecrets(e.message ?: "Verbindung fehlgeschlagen.")
    }

    suspend fun create(memberName: String) = guarded {
        val s = SyncJson.decodeFromString(PartyState.serializer(), post("", "{}"))
        enter(s.room, memberName)
    }

    suspend fun join(code: String, memberName: String) = guarded {
        val c = Codes.clean(code)
        if (c.length != 4) throw SyncException("Der Raumcode hat 4 Zeichen.")
        enter(c, memberName)
    }

    private suspend fun enter(room: String, memberName: String) {
        name = memberName
        accept(post("/$room/join", encode(PartyMember(device, memberName))))
        job?.cancel()
        job = scope.launch {
            while (isActive) {
                val code = try {
                    http.readEvents("${base()}/party/$room/events", token(), device) { event, data -> if (event == "party") accept(data) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    0
                }
                if (code == 404) { _state.value = null; _error.value = "Der Raum wurde geschlossen."; return@launch }
                delay(1_500)
            }
        }
    }

    private fun encode(m: PartyMember) = SyncJson.encodeToString(PartyMember.serializer(), m)

    private fun accept(json: String) {
        val s = runCatching { SyncJson.decodeFromString(PartyState.serializer(), json) }.getOrNull() ?: return
        val old = _state.value
        if (old != null && old.room == s.room && s.rev < old.rev) return
        receivedAt = nowMillis()
        _state.value = s
    }

    fun ready(on: Boolean) { val s = _state.value ?: return; scope.launch { guarded { accept(post("/${s.room}/ready", encode(PartyMember(device, name, on)))) } } }

    /** Reports a user action on this device; everyone else follows. */
    fun publish(t: PlayTarget, playing: Boolean, position: Double) {
        val s = _state.value ?: return
        val body = SyncJson.encodeToString(
            PartyState.serializer(), PartyState(s.room, media = t.media.slim(), season = t.season, episode = t.episode, playing = playing, position = position)
        )
        scope.launch { guarded { accept(post("/${s.room}/state", body)) } }
    }

    fun leave() {
        val s = _state.value ?: return
        job?.cancel(); job = null
        _state.value = null
        scope.launch { runCatching { post("/${s.room}/leave", encode(PartyMember(device))) } }
    }
}

/** What a player has to do to match the room. */
sealed interface PartyAction {
    data object Play : PartyAction
    data object Pause : PartyAction
    data class Seek(val seconds: Int) : PartyAction
    data class Open(val target: PlayTarget) : PartyAction
}

/**
 * Connects one player with the room. Every position report goes through [onUpdate]: a pause, a resume or a
 * jump made on this device is sent to the others, everything else is compared with the room and corrected.
 */
class PartyDriver(private val party: PartyClient, private val now: () -> Long = ::nowMillis) {
    private var lastPos = -1.0
    private var lastPaused = false
    private var quietUntil = 0L

    /** Call when a title starts: whoever opens something new moves the whole room there. */
    fun onStart(t: PlayTarget) {
        lastPos = -1.0
        quietUntil = now() + SETTLE_MS
        val s = party.state.value ?: return
        if (!s.shows(t)) party.publish(t, playing = true, position = t.startSeconds.toDouble())
    }

    fun onUpdate(u: PlayerUpdate, t: PlayTarget): List<PartyAction> {
        val s = party.state.value ?: return emptyList()
        val paused = u.paused ?: lastPaused
        val acted = lastPos >= 0 && (paused != lastPaused || u.currentTime > lastPos + JUMP || u.currentTime < lastPos - 1.5)
        lastPos = u.currentTime
        lastPaused = paused
        if (now() < quietUntil) return emptyList()
        if (acted && s.shows(t)) {
            party.publish(t, !paused, u.currentTime)
            quietUntil = now() + 1_000
            return emptyList()
        }
        return follow(s, t, now() - party.receivedAt, u.currentTime, paused).also { if (it.isNotEmpty()) quietUntil = now() + SETTLE_MS }
    }

    companion object {
        private const val SETTLE_MS = 3_000L
        private const val JUMP = 4.0

        fun PartyState.shows(t: PlayTarget): Boolean =
            media?.key == t.media.key && (t.media.type != "tv" || (season == t.season && episode == t.episode))

        fun follow(s: PartyState, t: PlayTarget, since: Long, position: Double, paused: Boolean): List<PartyAction> {
            val m = s.media ?: return emptyList()
            if (!s.shows(t)) return listOf(PartyAction.Open(PlayTarget(m, s.season, s.episode, PartySync.expected(s, since).toLong())))
            return buildList {
                if (s.playing == paused) add(if (s.playing) PartyAction.Play else PartyAction.Pause)
                if (PartySync.correction(s, since, position) != null) add(PartyAction.Seek(PartySync.expected(s, since).toInt()))
            }
        }
    }
}