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
    @SerialName("original_language") val originalLanguage: String = "",
    @SerialName("profile_path") val profilePath: String? = null,
    @SerialName("known_for_department") val department: String = ""
)

@Serializable
data class GenreDto(val id: Int, val name: String)

@Serializable
data class LogoDto(@SerialName("file_path") val filePath: String = "", @SerialName("iso_639_1") val language: String? = null, @SerialName("vote_average") val voteAverage: Double = 0.0)

@Serializable
data class ImagesDto(val logos: List<LogoDto> = emptyList()) {
    /** Title treatment in the first language of [order] that has one; null in there stands for "without words". */
    fun logo(order: List<String?> = listOf("de", "en", null)): String? = order.firstNotNullOfOrNull { l ->
        logos.filter { it.language == l && it.filePath.isNotBlank() }.maxByOrNull { it.voteAverage }
    }?.let { "https://image.tmdb.org/t/p/w500" + it.filePath.removeSuffix(".svg").removeSuffix(".png") + ".png" } // TMDB draws its SVG logos as PNG, too.
}

@Serializable
data class CertDto(val certification: String = "")

@Serializable
data class CountryCertDto(@SerialName("iso_3166_1") val country: String = "", val rating: String = "", @SerialName("release_dates") val dates: List<CertDto> = emptyList())

@Serializable
data class CertsDto(val results: List<CountryCertDto> = emptyList()) {
    private fun of(country: String): String = results.firstOrNull { it.country == country }
        ?.let { c -> (listOf(c.rating) + c.dates.map { it.certification }).firstOrNull { it.isNotBlank() } }?.trim().orEmpty()

    /** "FSK 16", else the American rating, else nothing. */
    val label: String get() = of("DE").removePrefix("FSK").trim().let { if (it.isNotEmpty()) "FSK $it" else of("US").takeIf { us -> us != "NR" }.orEmpty() }
}

@Immutable
@Serializable
data class PersonRef(
    val id: Long,
    val name: String = "",
    @SerialName("profile_path") val profilePath: String? = null,
    val character: String = "",
    val job: String = "",
    val order: Int = 999
) {
    val photoUrl: String? get() = profilePath?.let { "https://image.tmdb.org/t/p/w185$it" }
}

@Serializable
data class CreditsDto(val cast: List<PersonRef> = emptyList(), val crew: List<PersonRef> = emptyList())

@Immutable
@Serializable
data class CollectionRef(val id: Long, val name: String = "", @SerialName("backdrop_path") val backdropPath: String? = null)

@Serializable
data class CollectionDto(val id: Long, val name: String = "", val overview: String = "", val parts: List<MediaDto> = emptyList(), @SerialName("backdrop_path") val backdropPath: String? = null)

@Serializable
data class PersonCreditDto(
    val id: Long,
    @SerialName("media_type") val mediaType: String? = null,
    val title: String? = null,
    val name: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    val overview: String = "",
    @SerialName("vote_average") val voteAverage: Double = 0.0,
    @SerialName("vote_count") val voteCount: Int = 0,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    @SerialName("genre_ids") val genreIds: List<Int> = emptyList(),
    val job: String = ""
)

@Serializable
data class PersonCreditsDto(val cast: List<PersonCreditDto> = emptyList(), val crew: List<PersonCreditDto> = emptyList())

@Serializable
data class PersonDto(
    val id: Long,
    val name: String = "",
    val biography: String = "",
    val birthday: String? = null,
    @SerialName("known_for_department") val department: String = "",
    @SerialName("profile_path") val profilePath: String? = null,
    @SerialName("combined_credits") val credits: PersonCreditsDto = PersonCreditsDto()
) {
    val photoUrl: String? get() = profilePath?.let { "https://image.tmdb.org/t/p/h632$it" }
}

@Serializable
data class VideoDto(val key: String = "", val site: String = "", val type: String = "", val official: Boolean = false, @SerialName("iso_639_1") val language: String? = null)

@Serializable
data class VideosDto(val results: List<VideoDto> = emptyList()) {
    /** German before English, official before fan uploads. */
    val trailerUrl: String? get() = results.filter { it.site == "YouTube" && it.type == "Trailer" && it.key.isNotEmpty() }
        .maxByOrNull { (if (it.language == "de") 2 else 0) + (if (it.official) 1 else 0) }?.let { "https://www.youtube.com/watch?v=${it.key}" }
}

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
    @SerialName("backdrop_path") val backdropPath: String? = null,
    @SerialName("belongs_to_collection") val collection: CollectionRef? = null,
    @SerialName("original_language") val originalLanguage: String = "",
    val credits: CreditsDto = CreditsDto(),
    val recommendations: PageDto = PageDto(),
    val videos: VideosDto = VideosDto(),
    val images: ImagesDto = ImagesDto(),
    @SerialName("release_dates") val certs: CertsDto = CertsDto()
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
    @SerialName("original_language") val originalLanguage: String = "",
    @SerialName("last_episode_to_air") val lastEpisode: EpisodeDto? = null,
    @SerialName("next_episode_to_air") val nextEpisode: EpisodeDto? = null,
    @SerialName("created_by") val createdBy: List<PersonRef> = emptyList(),
    val credits: CreditsDto = CreditsDto(),
    val recommendations: PageDto = PageDto(),
    val videos: VideosDto = VideosDto(),
    val images: ImagesDto = ImagesDto(),
    @SerialName("content_ratings") val certs: CertsDto = CertsDto()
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
    @SerialName("air_date") val airDate: String? = null,
    /** "standard", "mid_season" or "finale". */
    @SerialName("episode_type") val kind: String = ""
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
    val originalLanguage: String = "",
    /** Minutes; 0 = unknown (list endpoints do not carry it). */
    val runtime: Int = 0,
    /** First release or broadcast, `yyyy-MM-dd`. */
    val date: String = ""
) {
    val key: String get() = "$type:$id"
    val posterUrl: String? get() = posterPath?.let { "https://image.tmdb.org/t/p/w342$it" }
    val backdropUrl: String? get() = backdropPath?.let { "https://image.tmdb.org/t/p/w780$it" }
    /** Full-bleed hero/detail backdrop (decoded at 1280x720, never original). */
    val backdropHiUrl: String? get() = backdropPath?.let { "https://image.tmdb.org/t/p/w1280$it" }

    /** Compact copy for the synced document (no overview: keeps the Gist small). */
    fun slim(): Media = copy(overview = "")

    fun isNew(now: Long = nowMillis()): Boolean = Badge.NEW.covers(date, now)

    /** Japanese animation: eligible for the AniList-based anime route. */
    val isAnimeCandidate: Boolean get() = type == "tv" && originalLanguage == "ja" && 16 in genreIds
}

/** What is really new about a title, and how many days it counts as new. */
enum class Badge(val label: String, private val days: Int) {
    NEW("Neu", 30), SEASON("Neue Staffel", 21), FINALE("Staffelfinale", 14), EPISODE("Neue Folge", 14);

    fun covers(date: String, now: Long): Boolean = date.length == 10 && date <= isoDate(now) && date >= isoDate(now - days * 86_400_000L)
}

/** What the detail call adds to a title of a list. A blank field means that TMDB has nothing, and nothing is shown. */
@Immutable
@Serializable
data class TitleInfo(
    val logo: String? = null, val cert: String = "", val length: String = "", val genre: String = "",
    /** Candidates with their dates, the most telling one first; whether one still holds is decided when it is shown. */
    val news: List<Pair<Badge, String>> = emptyList()
) {
    fun badge(now: Long = nowMillis()): Badge? = news.firstOrNull { (b, date) -> b.covers(date, now) }?.first
}

fun MovieDetailDto.info(logos: List<String?> = listOf("de", "en", null)) = TitleInfo(
    images.logo(logos), certs.label, runtime?.takeIf { it > 0 }?.let(::runtimeText).orEmpty(), genres.firstOrNull()?.name.orEmpty(),
    listOfNotNull(releaseDate?.let { Badge.NEW to it })
)

fun TvDetailDto.info(logos: List<String?> = listOf("de", "en", null)): TitleInfo {
    val e = lastEpisode?.takeIf { it.seasonNumber > 0 }
    val aired = e?.airDate.orEmpty()
    val start = seasons.firstOrNull { it.seasonNumber == e?.seasonNumber }?.airDate.orEmpty()
    return TitleInfo(
        images.logo(logos), certs.label, seasonsText(numberOfSeasons), genres.firstOrNull()?.name.orEmpty(),
        if (e == null) emptyList() else listOfNotNull(
            // A season that came out in one go is a new season, not a finale.
            if (e.kind == "finale" && aired != start) Badge.FINALE to aired else null,
            (if (e.seasonNumber == 1) Badge.NEW else Badge.SEASON) to start,
            Badge.EPISODE to aired
        )
    )
}

/**
 * The first episode after [e] of season [s] that is not in [seen]. Null after the last one broadcast: TMDB also lists
 * episodes that are only announced.
 */
fun TvDetailDto.after(s: Int, e: Int, seen: Set<String> = emptySet()): Pair<Int, Int>? {
    val real = seasons.filter { it.seasonNumber > 0 && it.episodeCount > 0 }.sortedBy { it.seasonNumber }
    val last = lastEpisode?.takeIf { it.seasonNumber > 0 }
    if (real.none { it.seasonNumber == s }) return null
    return real.asSequence().filter { it.seasonNumber >= s }
        .flatMap { n -> ((if (n.seasonNumber == s) e + 1 else 1)..n.episodeCount).asSequence().map { n.seasonNumber to it } }
        .takeWhile { (a, b) -> last == null || a < last.seasonNumber || a == last.seasonNumber && b <= last.episodeNumber }
        .firstOrNull { (a, b) -> "tv:$id:$a:$b" !in seen }
}

fun seasonsText(n: Int): String = if (n <= 0) "" else if (n == 1) "1 Staffel" else "$n Staffeln"

/** Titles and people of one search; [best] is the kind of the first hit ("movie", "tv" or "person"). */
@Immutable
class Hits(val titles: List<Media> = emptyList(), val people: List<PersonRef> = emptyList(), val best: String = "movie")

fun departmentText(d: String?): String? = when (d) { "Acting" -> "Schauspiel"; "Directing" -> "Regie"; "Writing" -> "Drehbuch"; "Production" -> "Produktion"; else -> null }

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
fun WatchProgress.label(): String = if (type == "tv") "S${season ?: 1}:E${episode ?: 1}" else "Film"
fun WatchProgress.fraction(): Float =
    if (durationSeconds > 0) (positionSeconds.toFloat() / durationSeconds).coerceIn(0f, 1f) else 0f
/** Null for an episode that is only next in line, and where the player never told the length. */
fun WatchProgress.minutesLeft(): Long? =
    if (positionSeconds > 0 && durationSeconds > positionSeconds) ((durationSeconds - positionSeconds) / 60).coerceAtLeast(1) else null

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
    return Media(id, t, tt, posterPath, backdropPath, overview, yearOf(releaseDate ?: firstAirDate) ?: "", voteAverage, genreIds, originalLanguage, date = releaseDate ?: firstAirDate ?: "")
}

/** Maps and de-duplicates (TMDB pagination shifts can repeat ids; Lazy keys must be unique). */
fun List<MediaDto>.toMediaList(fallbackType: String? = null): List<Media> =
    mapNotNull { it.toMedia(fallbackType) }.distinctBy { it.key }

fun MovieDetailDto.toMedia() = Media(id, "movie", title, posterPath, backdropPath, overview, yearOf(releaseDate) ?: "", voteAverage, genres.map { it.id }, originalLanguage, runtime ?: 0, releaseDate ?: "")
fun TvDetailDto.toMedia() = Media(id, "tv", name, posterPath, backdropPath, overview, yearOf(firstAirDate) ?: "", voteAverage, genres.map { it.id }, originalLanguage, episodeRunTime.firstOrNull() ?: 0, firstAirDate ?: "")

/** A person's films and series, best known first; unrated clips, talk shows and news (10763, 10767) are left out. */
fun PersonDto.filmography(): List<Media> = (credits.cast + credits.crew.filter { it.job == "Director" || it.job == "Creator" || it.job == "Writer" })
    .filter { it.posterPath != null && it.genreIds.none { g -> g == 10763 || g == 10767 } }
    .sortedByDescending { it.voteCount }
    .mapNotNull { c ->
        val t = c.mediaType ?: return@mapNotNull null
        if (t != "movie" && t != "tv") return@mapNotNull null
        Media(c.id, t, c.title ?: c.name ?: return@mapNotNull null, c.posterPath, c.backdropPath, c.overview, yearOf(c.releaseDate ?: c.firstAirDate) ?: "", c.voteAverage, c.genreIds)
    }.distinctBy { it.key }

/** The film to go on with; one that is only announced cannot be next. */
fun List<Media>.nextUnseen(seen: Set<String>): Media? = firstOrNull { it.key !in seen && it.date.isNotEmpty() && it.date <= isoDate(nowMillis()) }

/** Films of a franchise in release order; announced films without a date come last. */
fun CollectionDto.chronological(): List<Media> =
    parts.sortedBy { it.releaseDate?.takeIf { d -> d.isNotBlank() } ?: "9999" }.toMediaList("movie")
