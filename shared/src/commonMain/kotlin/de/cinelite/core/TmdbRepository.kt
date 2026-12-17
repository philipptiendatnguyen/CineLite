package de.cinelite.core

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val staleOnly: Boolean = false
) {

    private class Entry(val at: Long, val value: Any)
    private val cache = LinkedHashMap<String, Entry>()
    private val mutex = Mutex()

    /**
     * Same API answered only from the HTTP disk cache (up to 7 days old, no network): used to paint
     * the last known catalog instantly on cold start while the network refresh runs (stale-while-revalidate).
     */
    val stale: TmdbRepository by lazy { TmdbRepository(http, key, staleOnly = true) }

    private suspend fun raw(path: String, params: List<Pair<String, String?>>): String {
        val k = key() ?: throw IllegalStateException("Kein TMDB API-Key hinterlegt.")
        suspend fun fetch(cacheOnly: Boolean) = http.get("https://api.themoviedb.org/3/$path") {
            parameter("language", "de-DE")
            parameter("include_adult", "false")
            params.forEach { (n, v) -> if (v != null) parameter(n, v) }
            if (isV4Token(k)) header(HttpHeaders.Authorization, "Bearer $k") else parameter("api_key", k)
            if (cacheOnly) header(HttpHeaders.CacheControl, "only-if-cached, max-stale=$STALE_SECONDS")
        }
        val resp = if (staleOnly) fetch(true) else try {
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

    private suspend fun <T : Any> cached(key: String, ttl: Long = 300_000L, block: suspend () -> T): Result<T> {
        val hit = mutex.withLock { cache[key] }
        if (hit != null && nowMillis() - hit.at < ttl) {
            @Suppress("UNCHECKED_CAST")
            return Result.success(hit.value as T)
        }
        return try {
            val fresh = block()
            mutex.withLock {
                cache.remove(key)
                cache[key] = Entry(nowMillis(), fresh)
                while (cache.size > 64) cache.remove(cache.keys.first())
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

    suspend fun discover(genres: String): Result<List<Media>> =
        cached("d:$genres") {
            page("discover/movie", "with_genres" to genres, "sort_by" to "popularity.desc").results.toMediaList("movie")
        }

    suspend fun search(query: String): Result<List<Media>> =
        cached("s:$query", 120_000L) { page("search/multi", "query" to query).results.toMediaList() }

    suspend fun movie(id: Long): Result<MovieDetailDto> = cached("m:$id", 600_000L) {
        get("movie/$id", emptyList(), MovieDetailDto.serializer())
    }

    suspend fun tv(id: Long): Result<TvDetailDto> = cached("t:$id", 600_000L) {
        get("tv/$id", emptyList(), TvDetailDto.serializer())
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
