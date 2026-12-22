package de.cinelite.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.Url
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val DAY = 86_400_000L
private const val PICTURES = "https://image.tmdb.org/t/p/w500"
private val film = Media(603, "movie", "Matrix", posterPath = "/m.jpg", year = "1999", rating = 8.2)

private fun tmdb(answer: String, seen: (Url) -> Unit = {}) = TmdbRepository(
    HttpClient(MockEngine { req -> seen(req.url); respond(answer, headers = headersOf("Content-Type", "application/json")) }), { "testkey" }
)

class LogoTest {
    private val all = listOf(LogoDto("/none.png", null), LogoDto("/en.svg", "en"), LogoDto("/de-old.png", "de", 1.0), LogoDto("/de.png", "de", 5.0), LogoDto("/fr.png", "fr"))
    private fun without(vararg l: String?) = ImagesDto(all.filterNot { it.language in l }).logo()

    @Test
    fun germanThenEnglishThenWithoutWordsThenNone() {
        assertEquals("$PICTURES/de.png", without())
        assertEquals("$PICTURES/en.png", without("de"), "TMDB delivers its SVG logos as PNG, too")
        assertEquals("$PICTURES/none.png", without("de", "en"))
        assertNull(without("de", "en", null), "a logo in a third language is no fallback, the name is set in type")
    }

    @Test
    fun oneDetailCallBringsLogoAndFactsAndInventsNothing() = runTest {
        var asked: Url? = null
        val info = tmdb("""{"id":603,"title":"Matrix","images":{"logos":[{"file_path":"/a.svg","iso_639_1":"en"}]}}""") { asked = it }.info(film).getOrThrow()
        val url = assertNotNull(asked)
        assertEquals("de,en,null", url.parameters["include_image_language"])
        assertTrue("images" in url.parameters["append_to_response"].orEmpty().split(','))
        assertEquals(TitleInfo(logo = "$PICTURES/a.png"), info)
        assertNull(info.badge())
    }
}

class BadgeTest {
    private val now = 1_766_000_000_000L
    private fun day(ago: Int) = isoDate(now - ago * DAY)

    /** Season [season] started [start] days ago, its episode [e] ran [aired] days ago. */
    private fun badge(season: Int, e: Int, start: Int, aired: Int, kind: String = "standard") = TvDetailDto(
        1, seasons = listOf(SeasonInfo(seasonNumber = season, episodeCount = 8, airDate = day(start))),
        lastEpisode = EpisodeDto(1, e, season, airDate = day(aired), kind = kind)
    ).info().badge(now)

    @Test
    fun aSeriesIsOnlyCalledNewForWhatReallyAired() {
        assertEquals(Badge.EPISODE, badge(3, 6, start = 40, aired = 2))
        assertEquals(Badge.SEASON, badge(3, 2, start = 9, aired = 2))
        assertEquals(Badge.NEW, badge(1, 2, start = 9, aired = 2))
        assertEquals(Badge.FINALE, badge(3, 8, start = 50, aired = 2, kind = "finale"))
        assertEquals(Badge.SEASON, badge(3, 8, start = 3, aired = 3, kind = "finale"), "all episodes on one day are a new season, not a finale")
        assertNull(badge(3, 8, start = 120, aired = 60, kind = "finale"))
        assertNull(badge(3, 1, start = -5, aired = -5), "announced is not new")
        assertNull(TvDetailDto(1).info().badge(now))
    }

    @Test
    fun aFilmIsNewForThirtyDaysAfterItsRelease() {
        fun at(date: String) = film.copy(date = date).isNew(now)
        assertTrue(at(day(0)) && at(day(29)))
        assertFalse(at(day(31)) || at(day(-1)) || at("") || at("2025"))
    }

    @Test
    fun ageRatingIsGermanThenAmericanThenMissing() {
        fun of(vararg c: Pair<String, String>) = CertsDto(c.map { (land, r) -> CountryCertDto(land, dates = listOf(CertDto(""), CertDto(r))) }).label
        assertEquals("FSK 16", of("US" to "R", "DE" to "16"))
        assertEquals("R", of("US" to "R", "FR" to "12"))
        assertEquals("", of("US" to "NR"))
        assertEquals("", of("FR" to "12"))
    }
}

class ListsTest {
    private val show = Media(7, "tv", "Dark", year = "2017", rating = 8.4)
    private val other = Media(8, "tv", "Lost", year = "2004", rating = 7.9)
    private val old = Media(604, "movie", "Alien", year = "1979", rating = 8.5)
    private val list = listOf(film, show, other, old)
    private fun keys(f: ListFilter, s: ListSort = ListSort.ADDED) =
        list.arranged(f, s, seen = setOf(film.key, "tv:7:1:1", "tv:8:6:18"), started = setOf(show.key), done = setOf(other.key)).map { it.id }

    @Test
    fun myListFiltersAndSorts() {
        assertEquals(listOf(603L, 604L), keys(ListFilter.MOVIES))
        assertEquals(listOf(7L, 8L), keys(ListFilter.SERIES))
        assertEquals(listOf(604L), keys(ListFilter.UNSEEN))
        assertEquals(listOf(603L, 8L), keys(ListFilter.DONE), "a series that has only been started is not finished")
        assertEquals(listOf(7L, 8L, 603L, 604L).toSet(), keys(ListFilter.ALL).toSet())
        assertEquals(listOf(7L, 8L, 603L, 604L), keys(ListFilter.ALL, ListSort.YEAR))
        assertEquals(listOf(604L, 7L, 603L, 8L), keys(ListFilter.ALL, ListSort.RATING))
    }

    @Test
    fun aFranchiseGoesOnWithTheFirstReleasedFilmNotSeen() {
        val parts = CollectionDto(1, parts = listOf(
            MediaDto(3, title = "C", releaseDate = isoDate(nowMillis() + 90 * DAY)), MediaDto(2, title = "B", releaseDate = "2003-05-15"),
            MediaDto(4, title = "D"), MediaDto(1, title = "A", releaseDate = "1999-03-31")
        )).chronological()
        assertEquals(listOf(1L, 2L, 3L, 4L), parts.map { it.id })
        assertEquals(1L, parts.nextUnseen(emptySet())?.id)
        assertEquals(2L, parts.nextUnseen(setOf("movie:1"))?.id)
        assertNull(parts.nextUnseen(setOf("movie:1", "movie:2")), "an announced film cannot be watched yet")
    }

    @Test
    fun theNextEpisodeHasBeenBroadcast() {
        val d = TvDetailDto(
            7, seasons = listOf(SeasonInfo(seasonNumber = 0, episodeCount = 4), SeasonInfo(seasonNumber = 1, episodeCount = 3), SeasonInfo(seasonNumber = 2, episodeCount = 8)),
            lastEpisode = EpisodeDto(1, 2, 2)
        )
        assertEquals(1 to 2, d.after(1, 1))
        assertEquals(2 to 1, d.after(1, 3))
        assertNull(d.after(2, 2), "six more are only announced")
        assertEquals(2 to 2, d.after(1, 1, seen = setOf("tv:7:1:2", "tv:7:1:3", "tv:7:2:1")))
        assertNull(d.after(9, 1))
    }

    @Test
    fun recommendationsRepeatNothing() {
        fun some(ids: IntRange) = ids.map { Media(it.toLong(), "movie", "$it", posterPath = "/p") }
        val rows = ForYou.pick(listOf(film to some(1..8), old to some(5..14)), listOf(some(1..6) + some(20..30)), known = setOf("movie:2"))
        assertEquals(3, rows.size)
        val all = rows.flatMap { it.items.map(Media::key) }
        assertEquals(all.size, all.toSet().size)
        assertFalse("movie:2" in all)
        assertTrue(ForYou.pick(listOf(film to some(1..4)), emptyList(), emptySet()).isEmpty(), "four titles are no row")
    }
}

class BrowseTest {
    private val answer = """{"page":1,"total_pages":3,"results":[
        {"id":1,"title":"A","genre_ids":[18],"vote_average":8.1,"release_date":"2021-01-01","original_language":"de"},
        {"id":2,"title":"B","genre_ids":[35],"vote_average":8.1,"release_date":"2021-01-01","original_language":"de"},
        {"id":3,"title":"C","genre_ids":[18],"vote_average":5.0,"release_date":"1994-01-01","original_language":"en"}]}"""

    @Test
    fun trendsAreFilteredHereAndEverythingElseByTmdb() = runTest {
        val urls = mutableListOf<Url>()
        val repo = tmdb(answer) { urls += it }
        val f = BrowseFilter(genres = listOf(18), decade = 2020, language = "de", minRating = 7.0, sort = SortBy.TRENDING)
        assertTrue(f.canTrend)
        assertEquals(listOf(1L), repo.browse(f).getOrThrow().first.map { it.id })
        assertTrue(urls.single().encodedPath.endsWith("/trending/movie/week"))
        repo.browse(f.copy(sort = SortBy.NEWEST)).getOrThrow()
        urls.last().run {
            assertTrue(encodedPath.endsWith("/discover/movie"))
            assertEquals(listOf("18", "2020-01-01", "de", "7.0", "primary_release_date.desc"), listOf("with_genres", "primary_release_date.gte", "with_original_language", "vote_average.gte", "sort_by").map { parameters[it] })
        }
        assertFalse(BrowseFilter(provider = 8).canTrend, "the trend list does not say who streams a title")
    }
}

class PlayerLogicTest {
    @Test
    fun aHeldKeyJumpsFurther() = assertEquals(listOf(10, 10, 30, 30, 60), listOf(0L, 1_499L, 1_500L, 3_999L, 4_000L).map(::seekStep))

    @Test
    fun aStandstillIsJudgedByTheRhythmOfThePlayer() {
        val w = StallWatch()
        assertFalse(w.stalled(60_000), "a player that never reported is not judged")
        for (s in 0..4) w.report(s.toDouble(), true, s * 1_000L)
        for (s in 5..12) w.report(4.0, true, s * 1_000L)
        assertFalse(w.stalled(12_000))
        assertTrue(w.stalled(12_001))
        w.report(4.0, false, 13_000)
        assertFalse(w.stalled(60_000), "a pause is no standstill")
        val slow = StallWatch()
        for (s in 0..3) slow.report(s * 10.0, true, s * 10_000L)
        assertFalse(slow.stalled(59_000))
        assertTrue(slow.stalled(61_000))
    }

    @Test
    fun theSourceThatWorkedLastGoesFirstUntilItFails() {
        val t = PlayTarget(film)
        val sources = listOf("a", "b", "c").map { SourceConfig(it, it, SourceKind.EMBED, "https://$it.example.org") }
        val r = SourceRouter(HttpClient(MockEngine { respond("") }), CoroutineScope(Job()), { sources }, { null }, { EmbedOptions() }) { listOf("c", "b") }
        fun first() = r.immediate(t)?.source?.id
        assertEquals("c", first())
        r.markDown("c", "steht", t)
        assertEquals("b", first())
        r.markDown("b", "steht", t)
        assertEquals("a", first())
    }
}

class QualityTest {
    @Test
    fun weakDevicesSaveUnlessAskedOtherwise() {
        fun gb(v: Double) = (v * 1024 * 1024 * 1024).toLong()
        assertTrue(Quality.isLowRam(gb(1.9), false) && Quality.isLowRam(gb(2.5), false) && Quality.isLowRam(gb(6.0), true))
        assertFalse(Quality.isLowRam(gb(2.8), false) || Quality.isLowRam(0, false))
        assertEquals(Quality.PERFORMANCE, Quality.of(null, true))
        assertEquals(Quality.BALANCED, Quality.of("gone", false))
        assertEquals(Quality.CINEMATIC, Quality.of("CINEMATIC", true))
        assertFalse(Quality.PERFORMANCE.rotate)
    }

    @Test
    fun theThemeColourAppliesUntilOneIsChosen() {
        assertEquals("4CC3D9", CineCore.accentOf(null, CineCore.DEFAULT_ACCENT, ThemeId.TEAL))
        assertEquals("86A3B8", CineCore.accentOf("86A3B8", null, ThemeId.TEAL))
    }
}
