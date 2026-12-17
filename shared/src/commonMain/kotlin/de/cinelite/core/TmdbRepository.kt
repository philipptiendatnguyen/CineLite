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
import kotlinx.serialization.json.Json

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
class TmdbRepository(private val http: HttpClient, private val key: () -> String?) {

    private class Entry(val at: Long, val value: Any)
    private val cache = LinkedHashMap<String, Entry>()
    private val mutex = Mutex()

    private suspend fun raw(path: String, params: List<Pair<String, String?>>): String {
        val k = key() ?: throw IllegalStateException("Kein TMDB API-Key hinterlegt.")
        val resp = http.get("https://api.themoviedb.org/3/$path") {
            parameter("language", "de-DE")
            parameter("include_adult", "false")
            params.forEach { (n, v) -> if (v != null) parameter(n, v) }
            if (isV4Token(k)) header(HttpHeaders.Authorization, "Bearer $k") else parameter("api_key", k)
        }
        if (!resp.status.isSuccess()) throw TmdbException(resp.status.value)
        return resp.bodyAsText()
    }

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

    private suspend fun page(path: String, vararg p: Pair<String, String?>): PageDto =
        LenientJson.decodeFromString(PageDto.serializer(), raw(path, p.toList()))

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
        LenientJson.decodeFromString(MovieDetailDto.serializer(), raw("movie/$id", emptyList()))
    }

    suspend fun tv(id: Long): Result<TvDetailDto> = cached("t:$id", 600_000L) {
        LenientJson.decodeFromString(TvDetailDto.serializer(), raw("tv/$id", emptyList()))
    }

    suspend fun season(id: Long, n: Int): Result<SeasonDetailDto> = cached("t:$id:$n", 600_000L) {
        LenientJson.decodeFromString(SeasonDetailDto.serializer(), raw("tv/$id/season/$n", emptyList()))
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
