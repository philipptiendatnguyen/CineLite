package de.cinelite.core

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/** A failed TMDB call: [path] is the API path (never the key), [cause] the HTTP/network/JSON error. */
class TmdbCallException(val path: String, cause: Throwable) : Exception(cause.message, cause)

class TmdbException(val code: Int) : Exception(
    when (code) {
        401 -> "TMDB-Key ungültig (401)."
        404 -> "Titel nicht gefunden (404)."
        429 -> "TMDB-Limit erreicht, bitte kurz warten."
        else -> "TMDB-Fehler $code."
    }
)

internal val LenientJson = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }

/** TMDB client with a small TTL+LRU cache so tab switches never re-hit a weak Wi-Fi link. */
class TmdbRepository(
    private val http: HttpClient,
    private val key: () -> String?,
    private val lang: () -> Lang = { Lang.DE }
) {

    private class Entry(val at: Long, val value: Any)
    private val cache = LinkedHashMap<String, Entry>()
    private val mutex = Mutex()
    private val running = HashMap<String, Mutex>()

    private suspend fun raw(path: String, params: List<Pair<String, String?>>): String {
        val k = key() ?: throw IllegalStateException("Kein TMDB API-Key hinterlegt.")
        suspend fun fetch(cacheOnly: Boolean) = http.get("https://api.themoviedb.org/3/$path") {
            parameter("language", lang().code)
            parameter("include_adult", "false")
            params.forEach { (n, v) -> if (v != null) parameter(n, v) }
            if (isV4Token(k)) header(HttpHeaders.Authorization, "Bearer $k") else parameter("api_key", k)
            if (cacheOnly) header(HttpHeaders.CacheControl, "only-if-cached, max-stale=$STALE_SECONDS")
        }
        val resp = try {
            fetch(false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Offline / timeout: fall back to the last cached answer (stale-if-error).
            fetch(true).takeIf { it.status.isSuccess() } ?: throw e
        }
        if (!resp.status.isSuccess()) throw TmdbException(resp.status.value)
        return resp.bodyAsText()
    }

    private companion object { const val STALE_SECONDS = 7 * 24 * 3600 }

    /** A page that asks for something a prefetch is already loading waits for that answer instead of asking twice. */
    private suspend fun <T : Any> cached(name: String, ttl: Long = 300_000L, block: suspend () -> T): Result<T> {
        val key = lang().name + name
        hit<T>(key, ttl)?.let { return Result.success(it) }
        val turn = mutex.withLock { if (running.size > 100) running.clear(); running.getOrPut(key) { Mutex() } }
        return turn.withLock { hit<T>(key, ttl)?.let { Result.success(it) } ?: fetch(key, block) }
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T : Any> hit(key: String, ttl: Long): T? = mutex.withLock { cache[key] }?.takeIf { nowMillis() - it.at < ttl }?.value as T?

    /** Off the main thread, whoever asks: reading the JSON of one title takes a projector 10 ms. */
    private suspend fun <T : Any> fetch(key: String, block: suspend () -> T): Result<T> = withContext(Dispatchers.Default) {
        try {
            val fresh = block()
            mutex.withLock {
                cache.remove(key)
                cache[key] = Entry(nowMillis(), fresh)
                while (cache.size > 200) cache.remove(cache.keys.first())
            }
            Result.success(fresh)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** GET + decode; any failure is tagged with its API path so the UI can show where it broke. */
    private suspend fun <T> get(path: String, params: List<Pair<String, String?>>, ser: KSerializer<T>): T = try {
        LenientJson.decodeFromString(ser, raw(path, params))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw TmdbCallException(path, e)
    }

    private suspend fun page(path: String, vararg p: Pair<String, String?>): PageDto = get(path, p.toList(), PageDto.serializer())

    suspend fun clearCache() = mutex.withLock { cache.clear() }

    suspend fun trending(): Result<List<Media>> =
        cached("trending") { page("trending/all/week").results.toMediaList() }

    suspend fun popularMovies(page: Int): Result<Pair<List<Media>, Int>> =
        cached("pm:$page") { page("movie/popular", "page" to "$page") }
            .map { p -> p.results.toMediaList("movie") to p.totalPages }

    suspend fun popularSeries(page: Int): Result<Pair<List<Media>, Int>> =
        cached("ps:$page") { page("tv/popular", "page" to "$page") }
            .map { p -> p.results.toMediaList("tv") to p.totalPages }

    /** Japanese animated series (TMDB genre 16 + original language ja), most popular first. */
    suspend fun anime(page: Int): Result<Pair<List<Media>, Int>> =
        cached("an:$page") {
            page("discover/tv", "with_genres" to "16", "with_original_language" to "ja", "page" to "$page", "sort_by" to "popularity.desc")
        }.map { p -> p.results.toMediaList("tv") to p.totalPages }

    /** One page of a filtered category grid. The trend list knows no filters, so a page of it may come back empty. */
    suspend fun browse(f: BrowseFilter, page: Int = 1): Result<Pair<List<Media>, Int>> =
        if (f.sort == SortBy.TRENDING) cached("trend:${f.type}:week:$page", 900_000L) { page("trending/${f.type}/week", "page" to "$page") }
            .map { p -> p.results.toMediaList(f.type).filter(f::matches) to p.totalPages }
        else cached("b:${f.type}:${f.params()}:$page", 900_000L) {
            get("discover/${f.type}", f.params() + ("page" to "$page"), PageDto.serializer())
        }.map { p -> p.results.toMediaList(f.type) to p.totalPages }

    suspend fun topRated(type: String): Result<List<Media>> =
        cached("top:$type", 900_000L) { page("$type/top_rated").results.toMediaList(type) }

    suspend fun trendingDay(type: String): Result<List<Media>> =
        cached("trend:$type", 900_000L) { page("trending/$type/day").results.toMediaList(type) }

    suspend fun collection(id: Long): Result<CollectionDto> = cached("c:$id", 600_000L) {
        get("collection/$id", emptyList(), CollectionDto.serializer())
    }

    suspend fun person(id: Long): Result<PersonDto> = cached("p:$id", 600_000L) {
        get("person/$id", listOf("append_to_response" to "combined_credits"), PersonDto.serializer())
    }

    /** Film search narrowed to a release year (Letterboxd import). */
    suspend fun searchMovie(title: String, year: String?): Result<List<Media>> = cached("sm:$title:$year", 600_000L) {
        page("search/movie", "query" to title, "year" to year).results.toMediaList("movie")
    }

    suspend fun search(query: String): Result<Hits> = cached("s:$query", 120_000L) {
        val found = page("search/multi", "query" to query).results
        Hits(
            found.toMediaList(),
            found.filter { it.mediaType == "person" && it.name != null }.distinctBy { it.id }.map { PersonRef(it.id, it.name.orEmpty(), it.profilePath, job = departmentText(it.department).orEmpty()) },
            found.firstNotNullOfOrNull { it.mediaType } ?: "movie"
        )
    }

    suspend fun similar(m: Media): Result<List<Media>> = cached("sim:${m.key}", 900_000L) { page("${m.type}/${m.id}/similar").results.toMediaList(m.type) }

    /** Languages of pictures with words on them, best first; null = without words. */
    private fun words(): List<String?> = if (lang() == Lang.DE) listOf("de", "en", null) else listOf("en", "de", null)

    private fun extras(certs: String) = listOf(
        "append_to_response" to "credits,recommendations,videos,images,$certs", "include_video_language" to "de,en",
        "include_image_language" to words().joinToString(",") { it ?: "null" }
    )

    suspend fun movie(id: Long): Result<MovieDetailDto> = cached("m:$id", 600_000L) {
        get("movie/$id", extras("release_dates"), MovieDetailDto.serializer())
    }

    suspend fun tv(id: Long): Result<TvDetailDto> = cached("t:$id", 600_000L) {
        get("tv/$id", extras("content_ratings"), TvDetailDto.serializer())
    }

    suspend fun info(m: Media): Result<TitleInfo> = if (m.type == "movie") movie(m.id).map { it.info(words()) } else tv(m.id).map { it.info(words()) }

    /** Keys of the series in [list] whose newest episode is in [seen]. Asked anew, because a season may have come out since. */
    suspend fun finished(list: List<Media>, seen: Set<String>): Set<String> = coroutineScope {
        list.filter { m -> m.type == "tv" && seen.any { it.startsWith(m.key + ":") } }
            .map { m -> async { m.key.takeIf { tv(m.id).getOrNull()?.lastEpisode?.let { seenKey(m, it.seasonNumber, it.episodeNumber) in seen } == true } } }
            .awaitAll().filterNotNull().toSet()
    }

    suspend fun season(id: Long, n: Int): Result<SeasonDetailDto> = cached("t:$id:$n", 600_000L) {
        get("tv/$id/season/$n", emptyList(), SeasonDetailDto.serializer())
    }

    /** Checks a candidate key against /configuration without storing it. */
    suspend fun validate(raw: String): Boolean {
        val k = raw.trim()
        if (k.isEmpty()) return false
        return try {
            http.get("https://api.themoviedb.org/3/configuration") {
                if (isV4Token(k)) header(HttpHeaders.Authorization, "Bearer $k") else parameter("api_key", k)
            }.status.isSuccess()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }
}
