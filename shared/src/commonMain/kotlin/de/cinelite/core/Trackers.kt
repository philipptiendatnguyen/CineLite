package de.cinelite.core

import androidx.compose.runtime.Immutable
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

@Immutable
@Serializable
data class TraktCode(
    @SerialName("device_code") val deviceCode: String,
    @SerialName("user_code") val userCode: String,
    @SerialName("verification_url") val url: String,
    @SerialName("expires_in") val expiresIn: Int,
    val interval: Int = 5
)

@Serializable
private class TraktToken(
    @SerialName("access_token") val access: String,
    @SerialName("refresh_token") val refresh: String,
    @SerialName("expires_in") val expiresIn: Long = 0,
    @SerialName("created_at") val createdAt: Long = 0
)

@Serializable class TraktIds(val tmdb: Long? = null)
@Serializable class TraktTitle(val title: String = "", val year: Int? = null, val ids: TraktIds = TraktIds())
@Serializable class TraktSeason(val number: Int = 0, val episodes: List<TraktEpisode> = emptyList())
@Serializable class TraktEpisode(val number: Int = 0)
@Serializable class TraktItem(val type: String = "", val movie: TraktTitle? = null, val show: TraktTitle? = null, val seasons: List<TraktSeason> = emptyList())

/**
 * Trakt with the user's own API app (client id + secret from trakt.tv/oauth/applications).
 * Device login, watchlist and history in both directions, live scrobbling.
 */
class TraktClient(private val http: HttpClient, private val secrets: SecureStore) {
    val ready: Boolean get() = secrets.get(Secrets.TRAKT_ID) != null && secrets.get(Secrets.TRAKT_SECRET) != null
    val linked: Boolean get() = secrets.get(Secrets.TRAKT_TOKEN) != null

    private fun id() = secrets.get(Secrets.TRAKT_ID) ?: throw SyncException("Trakt: zuerst Client-ID und Secret eintragen.")

    private fun HttpRequestBuilder.api(token: String?) {
        header("trakt-api-version", "2")
        header("trakt-api-key", id())
        header(HttpHeaders.UserAgent, "CineLite")
        token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
        contentType(ContentType.Application.Json)
    }

    private suspend fun post(path: String, body: JsonObject, token: String? = null) = http.post("$API/$path") { api(token); setBody(body.toString()) }

    suspend fun startLogin(): TraktCode {
        val r = post("oauth/device/code", buildJsonObject { put("client_id", id()) })
        if (!r.status.isSuccess()) throw SyncException(if (r.status.value == 403) "Trakt kennt diese Client-ID nicht." else "Trakt: HTTP ${r.status.value}.")
        return LenientJson.decodeFromString(TraktCode.serializer(), r.bodyAsText())
    }

    /** Polls until the code was entered at trakt.tv/activate. Returns an error text, or null on success. */
    suspend fun finishLogin(code: TraktCode): String? {
        var wait = code.interval.coerceAtLeast(1)
        val end = nowMillis() + code.expiresIn * 1000L
        while (nowMillis() < end) {
            delay(wait * 1000L)
            val r = post("oauth/device/token", buildJsonObject { put("code", code.deviceCode); put("client_id", id()); put("client_secret", secrets.get(Secrets.TRAKT_SECRET)) })
            when (r.status.value) {
                200 -> { store(r.bodyAsText()); return null }
                400 -> Unit // still waiting for the user
                429 -> wait++
                418 -> return "Die Anmeldung wurde bei Trakt abgelehnt."
                401, 403 -> return "Das Trakt-Secret passt nicht zur Client-ID."
                else -> return "Trakt: HTTP ${r.status.value}."
            }
        }
        return "Der Code ist abgelaufen."
    }

    private fun store(json: String) {
        val t = LenientJson.decodeFromString(TraktToken.serializer(), json)
        secrets.set(Secrets.TRAKT_TOKEN, t.access)
        secrets.set(Secrets.TRAKT_REFRESH, t.refresh)
        secrets.set(Secrets.TRAKT_EXPIRES, "${(t.createdAt.takeIf { it > 0 } ?: (nowMillis() / 1000)) + t.expiresIn}")
    }

    fun logout() = listOf(Secrets.TRAKT_TOKEN, Secrets.TRAKT_REFRESH, Secrets.TRAKT_EXPIRES).forEach { secrets.set(it, null) }

    private suspend fun token(): String {
        val t = secrets.get(Secrets.TRAKT_TOKEN) ?: throw SyncException("Trakt ist nicht verbunden.")
        val expires = secrets.get(Secrets.TRAKT_EXPIRES)?.toLongOrNull() ?: 0
        if (expires == 0L || expires - nowMillis() / 1000 > 600) return t
        val r = post("oauth/token", buildJsonObject {
            put("refresh_token", secrets.get(Secrets.TRAKT_REFRESH)); put("client_id", id()); put("client_secret", secrets.get(Secrets.TRAKT_SECRET))
            put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob"); put("grant_type", "refresh_token")
        })
        if (!r.status.isSuccess()) throw SyncException("Trakt-Anmeldung abgelaufen. Bitte neu verbinden.")
        store(r.bodyAsText())
        return secrets.get(Secrets.TRAKT_TOKEN)!!
    }

    private suspend fun items(path: String): List<TraktItem> {
        val t = token()
        val r = http.get("$API/$path") { api(t) }
        if (!r.status.isSuccess()) throw SyncException("Trakt: HTTP ${r.status.value}.")
        return LenientJson.decodeFromString(ListSerializer(TraktItem.serializer()), r.bodyAsText())
    }

    suspend fun watchlist(): List<TraktItem> = items("sync/watchlist")
    suspend fun watched(): List<TraktItem> = items("sync/watched/movies") + items("sync/watched/shows")

    private suspend fun send(path: String, body: JsonObject) {
        val r = post(path, body, token())
        // 409: Trakt already counted this play a moment ago.
        if (!r.status.isSuccess() && r.status.value != 409) throw SyncException("Trakt: HTTP ${r.status.value}.")
    }

    suspend fun setWatchlist(m: Media, add: Boolean) = send("sync/watchlist" + if (add) "" else "/remove", listBody(listOf(Triple(m, null, null))))
    suspend fun addHistory(list: List<Triple<Media, Int?, Int?>>) { if (list.isNotEmpty()) send("sync/history", listBody(list)) }

    /** [action]: start, pause or stop; Trakt itself marks the title as watched when stop arrives past 80 %. */
    suspend fun scrobble(action: String, t: PlayTarget, percent: Double) = send("scrobble/$action", scrobbleBody(t, percent))

    companion object {
        const val API = "https://api.trakt.tv"

        fun scrobbleBody(t: PlayTarget, percent: Double): JsonObject = buildJsonObject {
            val tv = t.media.type == "tv"
            putJsonObject(if (tv) "show" else "movie") { putJsonObject("ids") { put("tmdb", t.media.id) } }
            if (tv) putJsonObject("episode") { put("season", t.season); put("number", t.episode) }
            put("progress", percent.coerceIn(0.0, 100.0))
        }

        /** Titles with optional season/episode, grouped the way Trakt's sync endpoints expect them. */
        fun listBody(list: List<Triple<Media, Int?, Int?>>): JsonObject = buildJsonObject {
            putJsonArray("movies") {
                list.filter { it.first.type == "movie" }.forEach { (m) -> addJsonObject { putJsonObject("ids") { put("tmdb", m.id) } } }
            }
            putJsonArray("shows") {
                list.filter { it.first.type == "tv" }.groupBy { it.first.id }.forEach { (id, eps) ->
                    addJsonObject {
                        putJsonObject("ids") { put("tmdb", id) }
                        val bySeason = eps.filter { it.second != null }.groupBy { it.second!! }
                        if (bySeason.isNotEmpty()) putJsonArray("seasons") {
                            bySeason.forEach { (s, e) ->
                                addJsonObject { put("number", s); putJsonArray("episodes") { e.forEach { x -> addJsonObject { put("number", x.third ?: 1) } } } }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** AniList list access with a token from the user's own AniList API client. */
class AniListTracker(private val http: HttpClient, private val secrets: SecureStore) {
    val linked: Boolean get() = secrets.get(Secrets.ANILIST_TOKEN) != null

    /** AniList shows the token on its own page after the login, ready to copy. */
    fun loginUrl(): String? = secrets.get(Secrets.ANILIST_ID)?.let { "https://anilist.co/api/v2/oauth/authorize?client_id=$it&response_type=token" }

    private suspend fun query(q: String, vars: JsonObject = JsonObject(emptyMap())): JsonObject {
        val token = secrets.get(Secrets.ANILIST_TOKEN) ?: throw SyncException("AniList ist nicht verbunden.")
        val r = http.post("https://graphql.anilist.co") {
            header(HttpHeaders.Authorization, "Bearer $token")
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject { put("query", q); put("variables", vars) }.toString())
        }
        if (!r.status.isSuccess()) throw SyncException(if (r.status.value == 400 || r.status.value == 401) "AniList-Token ungültig oder abgelaufen." else "AniList: HTTP ${r.status.value}.")
        return LenientJson.parseToJsonElement(r.bodyAsText()).jsonObject["data"] as? JsonObject ?: JsonObject(emptyMap())
    }

    suspend fun userName(): String = viewer().second
    private suspend fun viewer(): Pair<Long, String> = (query("{Viewer{id name}}")["Viewer"] as? JsonObject)
        ?.let { ((it["id"] as? JsonPrimitive)?.longOrNull ?: 0L) to ((it["name"] as? JsonPrimitive)?.content.orEmpty()) }
        ?: throw SyncException("AniList: kein Profil gefunden.")

    suspend fun save(mediaId: Long, episode: Int?, done: Boolean, planning: Boolean = false) {
        val status = if (planning) "PLANNING" else if (done) "COMPLETED" else "CURRENT"
        query(
            "mutation(\$m:Int,\$p:Int,\$s:MediaListStatus){SaveMediaListEntry(mediaId:\$m,progress:\$p,status:\$s){id}}",
            buildJsonObject { put("m", mediaId); episode?.let { put("p", it) }; put("s", status) }
        )
    }

    class Entry(val mediaId: Long, val status: String, val progress: Int)

    suspend fun list(): List<Entry> {
        val (id) = viewer()
        val d = query(
            "query(\$u:Int){MediaListCollection(userId:\$u,type:ANIME){lists{entries{mediaId status progress}}}}",
            buildJsonObject { put("u", id) }
        )
        return parse(d)
    }

    companion object {
        fun parse(data: JsonObject): List<Entry> =
            ((data["MediaListCollection"] as? JsonObject)?.get("lists") as? JsonArray).orEmpty()
                .flatMap { ((it as? JsonObject)?.get("entries") as? JsonArray).orEmpty() }
                .mapNotNull { e ->
                    val o = e as? JsonObject ?: return@mapNotNull null
                    Entry((o["mediaId"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null, (o["status"] as? JsonPrimitive)?.content.orEmpty(), (o["progress"] as? JsonPrimitive)?.intOrNull ?: 0)
                }.distinctBy { it.mediaId }
    }
}

/** Keeps the linked Trakt/AniList accounts and one local profile in step, in both directions. */
class TrackerSync(private val core: CineCore, private val scope: CoroutineScope) {
    val trakt = TraktClient(core.http, core.secrets)
    val aniList = AniListTracker(core.http, core.secrets)

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()
    private var lastPull = 0L
    private var lastScrobble = ""

    init {
        scope.launch { core.library.events.collect { e -> if (e.profile == core.settings.value.trackerProfile) guarded { push(e) } } }
    }

    private suspend fun guarded(block: suspend () -> Unit) = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        _message.value = maskSecrets(e.message ?: "Verbindung fehlgeschlagen.")
    }

    private suspend fun push(e: LibraryEvent) = when (e) {
        is LibraryEvent.Watchlist -> {
            if (trakt.linked) trakt.setWatchlist(e.media, e.added)
            if (aniList.linked && e.added && e.media.isAnimeCandidate)
                core.idMap.resolve(e.media.id, 1, e.media.title)?.let { aniList.save(it.anilist, null, done = false, planning = true) }
            Unit
        }
        is LibraryEvent.Seen -> {
            if (trakt.linked) trakt.addHistory(listOf(Triple(e.media, e.season, e.episode)))
            if (aniList.linked && e.media.type == "tv") pushEpisode(e.media, e.season ?: 1, e.episode ?: 1)
            Unit
        }
    }

    private suspend fun pushEpisode(m: Media, season: Int, episode: Int) {
        val show = core.repo.tv(m.id).getOrNull() ?: return
        if (!show.toMedia().isAnimeCandidate) return
        val ids = core.idMap.resolve(m.id, season, show.name) ?: return
        aniList.save(ids.anilist, episode, done = core.aniList.episodeTotal(ids.anilist) == episode)
    }

    /** Live "watching now" state on Trakt; repeated reports of the same state are dropped. */
    fun scrobble(action: String, t: PlayTarget, percent: Double) {
        if (!trakt.linked || core.library.active.value != core.settings.value.trackerProfile) return
        val key = "$action|${seenKey(t.media, t.season, t.episode)}"
        if (key == lastScrobble) return
        lastScrobble = key
        scope.launch { guarded { trakt.scrobble(action, t, percent) } }
    }

    fun onAppResume() {
        if (nowMillis() - lastPull < 30 * 60_000L) return
        if (trakt.linked || aniList.linked) scope.launch { pull() }
    }

    /** Brings in what is new on the linked accounts, then sends up what they are missing. */
    suspend fun pull() {
        lastPull = nowMillis()
        _message.value = "Abgleich läuft …"
        val pid = core.settings.value.trackerProfile
        var added = 0
        guarded {
            if (trakt.linked) added += pullTrakt(pid)
            if (aniList.linked) added += pullAniList(pid)
            _message.value = if (added == 0) "Alles auf dem neuesten Stand." else "$added Einträge übernommen."
        }
    }

    private suspend fun media(type: String, tmdb: Long, title: String, year: Int?): Media =
        (if (type == "tv") core.repo.tv(tmdb).getOrNull()?.toMedia() else core.repo.movie(tmdb).getOrNull()?.toMedia())
            ?: Media(tmdb, type, title, year = year?.toString().orEmpty())

    private suspend fun pullTrakt(pid: String): Int {
        val have = core.library.watchlistNow(pid).mapTo(HashSet()) { it.key }
        val remote = trakt.watchlist()
        val wish = remote.mapNotNull { i ->
            val tv = i.show != null
            val x = i.show ?: i.movie ?: return@mapNotNull null
            val id = x.ids.tmdb ?: return@mapNotNull null
            val type = if (tv) "tv" else "movie"
            if ("$type:$id" in have) null else media(type, id, x.title, x.year)
        }
        val now = nowMillis()
        val watched = trakt.watched()
        val seen = HashMap<String, Long>()
        watched.forEach { w ->
            w.movie?.ids?.tmdb?.let { seen["movie:$it"] = now }
            w.show?.ids?.tmdb?.let { id -> w.seasons.forEach { s -> s.episodes.forEach { e -> seen["tv:$id:${s.number}:${e.number}"] = now } } }
        }
        val missing = core.library.seenOfProfile(pid).filter { it !in seen }.mapNotNull(::fromSeenKey)
        val added = core.library.importItems(pid, wish, seen)
        trakt.addHistory(missing)
        val remoteKeys = remote.mapNotNullTo(HashSet()) { i -> (i.show?.ids?.tmdb?.let { "tv:$it" }) ?: i.movie?.ids?.tmdb?.let { "movie:$it" } }
        core.library.watchlistNow(pid).filter { it.key in have && it.key !in remoteKeys }.take(100).forEach { trakt.setWatchlist(it, true) }
        return added
    }

    private suspend fun pullAniList(pid: String): Int {
        val entries = aniList.list()
        val ids = core.idMap.toTmdb(entries.map { it.mediaId })
        val have = core.library.watchlistNow(pid).mapTo(HashSet()) { it.key }
        val seen = HashMap<String, Long>()
        val wish = ArrayList<Media>()
        val now = nowMillis()
        entries.forEach { e ->
            val row = ids[e.mediaId] ?: return@forEach
            val type = if (row.media == "MOVIE") "movie" else "tv"
            val key = "$type:${row.themoviedb}"
            when {
                e.status == "PLANNING" -> if (key !in have) { have += key; wish += media(type, row.themoviedb!!, "", null) }
                type == "movie" -> if (e.status == "COMPLETED") seen[key] = now
                else -> for (n in 1..e.progress) seen["$key:${row.season ?: 1}:$n"] = now
            }
        }
        return core.library.importItems(pid, wish.filter { it.title.isNotBlank() }, seen)
    }

    companion object {
        fun fromSeenKey(k: String): Triple<Media, Int?, Int?>? {
            val p = k.split(':')
            val id = p.getOrNull(1)?.toLongOrNull() ?: return null
            return Triple(Media(id, p[0], ""), p.getOrNull(2)?.toIntOrNull(), p.getOrNull(3)?.toIntOrNull())
        }
    }
}
