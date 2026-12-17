package de.cinelite.core

import androidx.compose.runtime.Immutable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.roundToLong

@Serializable
data class PageDto(
    val page: Int = 1,
    @SerialName("total_pages") val totalPages: Int = 1,
    val results: List<MediaDto> = emptyList()
)

@Serializable
data class MediaDto(
    val id: Long,
    @SerialName("media_type") val mediaType: String? = null,
    val title: String? = null,
    val name: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    val overview: String = "",
    @SerialName("vote_average") val voteAverage: Double = 0.0,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    @SerialName("genre_ids") val genreIds: List<Int> = emptyList(),
    @SerialName("original_language") val originalLanguage: String = ""
)

@Serializable
data class GenreDto(val id: Int, val name: String)

@Serializable
data class MovieDetailDto(
    val id: Long,
    val title: String = "",
    val overview: String = "",
    val runtime: Int? = null,
    val genres: List<GenreDto> = emptyList(),
    @SerialName("vote_average") val voteAverage: Double = 0.0,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null
)

@Immutable
@Serializable
data class SeasonInfo(
    val id: Long = 0,
    @SerialName("season_number") val seasonNumber: Int,
    val name: String = "",
    @SerialName("episode_count") val episodeCount: Int = 0,
    @SerialName("air_date") val airDate: String? = null
)

@Serializable
data class TvDetailDto(
    val id: Long,
    val name: String = "",
    val overview: String = "",
    val genres: List<GenreDto> = emptyList(),
    @SerialName("vote_average") val voteAverage: Double = 0.0,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    @SerialName("number_of_seasons") val numberOfSeasons: Int = 0,
    @SerialName("episode_run_time") val episodeRunTime: List<Int> = emptyList(),
    val seasons: List<SeasonInfo> = emptyList(),
    @SerialName("original_language") val originalLanguage: String = ""
)

@Immutable
@Serializable
data class EpisodeDto(
    val id: Long,
    @SerialName("episode_number") val episodeNumber: Int,
    @SerialName("season_number") val seasonNumber: Int = 1,
    val name: String = "",
    val overview: String = "",
    @SerialName("still_path") val stillPath: String? = null,
    val runtime: Int? = null,
    @SerialName("air_date") val airDate: String? = null
) {
    // TMDB stills only offer w92/w185/w300 below original; w300 is the largest safe size.
    val stillUrl: String? get() = stillPath?.let { "https://image.tmdb.org/t/p/w300$it" }
}

@Serializable
data class SeasonDetailDto(val episodes: List<EpisodeDto> = emptyList())

/** Unified domain model. Strict image policy: posters w342, backdrops w780/w1280, never original. */
@Immutable
@Serializable
data class Media(
    val id: Long,
    val type: String,
    val title: String,
    val posterPath: String? = null,
    val backdropPath: String? = null,
    val overview: String = "",
    val year: String = "",
    val rating: Double = 0.0,
    val genreIds: List<Int> = emptyList(),
    val originalLanguage: String = ""
) {
    val key: String get() = "$type:$id"
    val posterUrl: String? get() = posterPath?.let { "https://image.tmdb.org/t/p/w342$it" }
    val backdropUrl: String? get() = backdropPath?.let { "https://image.tmdb.org/t/p/w780$it" }
    /** Full-bleed hero/detail backdrop (decoded at 1280x720, never original). */
    val backdropHiUrl: String? get() = backdropPath?.let { "https://image.tmdb.org/t/p/w1280$it" }

    /** Compact copy for the synced document (no overview/genres: keeps the Gist small). */
    fun slim(): Media = copy(overview = "", genreIds = emptyList())

    /** Japanese animation: eligible for the AniList-based anime route. */
    val isAnimeCandidate: Boolean get() = type == "tv" && originalLanguage == "ja" && 16 in genreIds
}

/** UI-facing resume entry (one per movie / per show). */
@Immutable
data class WatchProgress(
    val mediaKey: String,
    val type: String,
    val tmdbId: Long,
    val title: String,
    val posterPath: String?,
    val backdropPath: String?,
    val season: Int?,
    val episode: Int?,
    val positionSeconds: Long,
    val durationSeconds: Long,
    val updatedAt: Long
)

fun WatchProgress.toMedia() = Media(tmdbId, type, title, posterPath, backdropPath)
fun WatchProgress.label(): String = if (type == "tv") "S${season ?: 1} E${episode ?: 1}" else "Film"
fun WatchProgress.fraction(): Float =
    if (durationSeconds > 0) (positionSeconds.toFloat() / durationSeconds).coerceIn(0f, 1f) else 0f
fun WatchProgress.remainingText(): String =
    if (durationSeconds > positionSeconds && durationSeconds > 0)
        "${((durationSeconds - positionSeconds) / 60).coerceAtLeast(1)} Min. übrig"
    else "Fortsetzen"

fun yearOf(date: String?): String? = date?.takeIf { it.length >= 4 }?.take(4)

/** German decimal format with one fraction digit ("7,4"). */
fun ratingText(v: Double): String {
    val r = (v * 10).roundToLong()
    return "${r / 10},${r % 10}"
}

fun runtimeText(min: Int): String = if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"

fun clockText(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    fun two(v: Long) = if (v < 10) "0$v" else "$v"
    return if (h > 0) "$h:${two(m)}:${two(sec)}" else "$m:${two(sec)}"
}

fun MediaDto.toMedia(fallbackType: String? = null): Media? {
    val t = mediaType ?: fallbackType ?: return null
    if (t != "movie" && t != "tv") return null
    val tt = title ?: name ?: return null
    return Media(id, t, tt, posterPath, backdropPath, overview, yearOf(releaseDate ?: firstAirDate) ?: "", voteAverage, genreIds, originalLanguage)
}

/** Maps and de-duplicates (TMDB pagination shifts can repeat ids; Lazy keys must be unique). */
fun List<MediaDto>.toMediaList(fallbackType: String? = null): List<Media> =
    mapNotNull { it.toMedia(fallbackType) }.distinctBy { it.key }

fun MovieDetailDto.toMedia() = Media(id, "movie", title, posterPath, backdropPath, overview, yearOf(releaseDate) ?: "", voteAverage, genres.map { it.id })
fun TvDetailDto.toMedia() = Media(id, "tv", name, posterPath, backdropPath, overview, yearOf(firstAirDate) ?: "", voteAverage, genres.map { it.id }, originalLanguage)
