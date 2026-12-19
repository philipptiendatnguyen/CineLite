package de.cinelite.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val movie = Media(id = 603, type = "movie", title = "Matrix", year = "1999")
private val show = Media(id = 1399, type = "tv", title = "Thrones", year = "2011")

class RestoreTest {
    private fun wl(m: Media, t: Long, deleted: Boolean = false) = WatchlistEntry(m, 1, t, deleted)

    @Test
    fun restoredStateBeatsEveryOlderDevice() {
        val snap = SyncDoc(watchlist = mapOf(movie.key to wl(movie, 10)))
        val now = SyncDoc(watchlist = mapOf(movie.key to wl(movie, 20, deleted = true), show.key to wl(show, 25)))
        val back = SyncMerge.restore(now, snap, 100)
        assertFalse(back.watchlist.getValue(movie.key).deleted)
        assertTrue(back.watchlist.getValue(show.key).deleted)
        // Another device still has the state from before the restore.
        val merged = SyncMerge.merge(now, back)
        assertEquals(back.watchlist, merged.watchlist)
    }
}

class IdMapTest {
    private val rows = IdMap.parse(
        """[null,{"anilist":1,"myanimelist":11,"media":"SPECIAL","themoviedb":5,"themoviedb-season":1},
           {"anilist":2,"myanimelist":12,"media":"TV","themoviedb":5,"themoviedb-season":1},
           {"anilist":3,"media":"TV","themoviedb":5,"themoviedb-season":2},{"themoviedb":5}]"""
    )

    @Test
    fun picksTheSeriesOfTheSeason() {
        assertEquals(4, rows.size)
        assertEquals(AniIds(2, 12), IdMap.pick(rows, 1))
        assertEquals(AniIds(3, null), IdMap.pick(rows, 2))
        assertNull(IdMap.pick(rows, 3))
        assertEquals(9, IdMap.pick(listOf(IdRow(anilist = 9)), 1)?.anilist)
    }
}

class LetterboxdTest {
    private val files = mapOf(
        "watched.csv" to "Date,Name,Year,Letterboxd URI\r\n2024-01-02,\"Good, the Bad \"\"and\"\" the Ugly\",1966,https://x\r\n2024-01-03,Matrix,1999,https://y\r\n",
        "watchlist.csv" to "Date,Name,Year,Letterboxd URI\n2024-02-01,Dune,2021,https://z\n",
        "ratings.csv" to "Date,Name,Year,Letterboxd URI,Rating\n2024-01-03,Matrix,1999,https://y,4.5\n"
    )

    @Test
    fun mergesTheThreeFiles() {
        val films = Letterboxd.parse(files).associateBy { it.title }
        assertEquals(3, films.size)
        assertTrue("Good, the Bad \"and\" the Ugly" in films)
        assertEquals(LetterboxdFilm("Matrix", "1999", watched = true, watchlist = false, stars = 4.5), films["Matrix"])
        assertEquals(LetterboxdFilm("Dune", "2021", watched = false, watchlist = true, stars = null), films["Dune"])
    }

    @Test
    fun quotedLineBreaksAndForeignFiles() {
        assertEquals(listOf(listOf("a\nb", "c")), parseCsv("\"a\nb\",c"))
        assertTrue(Letterboxd.parse(mapOf("diary.csv" to "x,y\n1,2")).isEmpty())
    }

    @Test
    fun matchesByYearNotByFirstHit() {
        val f = LetterboxdFilm("Dune", "2021", watched = true, watchlist = false, stars = null)
        val old = Media(1, "movie", "Dune", year = "1984")
        val new = Media(2, "movie", "Dune", year = "2021")
        assertEquals(new, Letterboxd.choose(f, listOf(old, new)))
        assertNull(Letterboxd.choose(f, listOf(old)))
        assertEquals(3, Letterboxd.choose(f, listOf(Media(3, "movie", "Der Wüstenplanet", year = "2021")))?.id)
    }
}

class RouterTest {
    // Real time: the virtual clock of runTest would jump over the router's own time-out.
    private val scope = CoroutineScope(Job() + Dispatchers.Default)

    private fun realTime(block: suspend CoroutineScope.() -> Unit) = runTest { withContext(Dispatchers.Default, block) }

    private fun src(id: String, kind: String = SourceKind.EMBED, host: String = id) =
        SourceConfig(id, id, kind, if (kind == SourceKind.DIRECT) "https://$host.example.org/{tmdb}.mp4" else "https://$host.example.org")

    private fun http(vararg up: String) = HttpClient(MockEngine { req ->
        val host = req.url.host.substringBefore('.')
        when {
            host !in up -> respondError(HttpStatusCode.ServiceUnavailable)
            req.url.encodedPath.endsWith(".mp4") -> respond(ByteArray(64), HttpStatusCode.PartialContent, headersOf("Content-Type", "video/mp4"))
            else -> respond("<html><body>player</body></html>", headers = headersOf("Content-Type", "text/html"))
        }
    })

    @Test
    fun skipsDeadSourcesAndReportsHealth() = realTime {
        val r = SourceRouter(http("b", "c"), scope, { listOf(src("a"), src("b"), src("c")) }, { null }, { EmbedOptions() })
        val first = assertNotNull(r.pick(PlayTarget(movie)))
        assertEquals("b", first.source.id)
        assertNotNull(first.latencyMs)
        assertTrue(r.health.value["a"] is SourceHealth.Down)
        assertTrue(r.health.value["b"] is SourceHealth.Up)
        assertEquals("c", r.pick(PlayTarget(movie), skip = setOf("b"))?.source?.id)
    }

    @Test
    fun directFilesPlayNatively() = realTime {
        val r = SourceRouter(http("nas", "web"), scope, { listOf(src("nas", SourceKind.DIRECT), src("web")) }, { null }, { EmbedOptions() })
        val route = assertNotNull(r.pick(PlayTarget(movie)))
        assertTrue(route.native)
        assertEquals("https://nas.example.org/603.mp4", route.url)
    }

    @Test
    fun singleWebPlayerStartsWithoutACheck() {
        val r = SourceRouter(http(), scope, { listOf(src("a")) }, { null }, { EmbedOptions() })
        assertEquals("a", r.immediate(PlayTarget(movie))?.source?.id)
        assertNull(r.immediate(PlayTarget(movie), skip = setOf("a")))
    }

    @Test
    fun playNeverWaitsForAWebPlayerAndFailedOnesGoLast() {
        val t = PlayTarget(movie)
        val r = SourceRouter(http(), scope, { listOf(src("a"), src("b")) }, { null }, { EmbedOptions() })
        assertEquals("a", r.immediate(t)?.source?.id)
        r.markDown("a", "Zeitüberschreitung", t)
        assertEquals("b", r.immediate(t)?.source?.id)
        assertEquals("a", r.immediate(t, skip = setOf("b"))?.source?.id)
    }

    @Test
    fun warmingFindsTheStreamBeforePlay() = realTime {
        val t = PlayTarget(movie)
        val r = SourceRouter(http("nas"), scope, { listOf(src("nas", SourceKind.DIRECT), src("web")) }, { null }, { EmbedOptions() })
        assertNull(r.immediate(t))
        r.warm(t)
        r.health.first { it["nas"] is SourceHealth.Up }
        // The address is stored right after the health changes.
        withTimeout(2_000) { while (r.immediate(t) == null) delay(5) }
        assertTrue(assertNotNull(r.immediate(t)).native)
    }

    @Test
    fun fillsTemplates() {
        assertEquals(
            "http://nas/tv/Thrones/S02E05-1399", fillTemplate("http://nas/{type}/{title}/S{s2}E{e2}-{tmdb}", PlayTarget(show, 2, 5))
        )
    }
}

class LookTest {
    @Test
    fun theOldDefaultRedBecomesGoldButAChosenColourStays() {
        assertEquals(CineCore.DEFAULT_ACCENT, CineCore.accentOf(null, "FF3B4E"))
        assertEquals("86A3B8", CineCore.accentOf("#86a3b8", "FF3B4E"))
        assertEquals("86A3B8", CineCore.accentOf("FF3B4E", "86A3B8"))
    }

    @Test
    fun trailerPrefersGermanAndIgnoresOtherClips() {
        assertNull(VideosDto(listOf(VideoDto("x", "YouTube", "Teaser"), VideoDto("y", "Vimeo", "Trailer"))).trailerUrl)
        val v = VideosDto(listOf(VideoDto("en", "YouTube", "Trailer", true, "en"), VideoDto("de", "YouTube", "Trailer", false, "de")))
        assertEquals("https://www.youtube.com/watch?v=de", v.trailerUrl)
    }
}

class SecretsTest {
    @Test
    fun masksEveryKindOfKey() {
        listOf("api_key=abc123", "apikey=abc123", "access_token=abc123", "client_secret=abc123", "pin=abc123", "X-Emby-Token=abc123").forEach {
            val masked = maskSecrets("http://nas/Videos/1/stream.mp4?static=true&$it&x=1")
            assertFalse("abc123" in masked, masked)
            assertTrue(masked.endsWith("&x=1"), masked)
        }
    }

    @Test
    fun sealedConfigOpensOnlyWithItsPassword() {
        val b = ConfigBundle(tmdbKey = "k-123", secrets = mapOf("a" to "b"))
        val file = Setup.toFile(b, "richtig")
        assertFalse("k-123" in file)
        assertEquals(b, Setup.fromFile(file, "richtig"))
        assertNull(Setup.fromFile(file, "falsch"))
        assertNull(Setup.fromFile(file.dropLast(6) + "AAAAAA", "richtig"))
    }

    @Test
    fun setupLinkCarriesServerAndCode() {
        val link = LinkClient.deepLink("http://192.168.1.10:8787", "AB2CD3")
        assertEquals("http://192.168.1.10:8787" to "AB2CD3", LinkClient.parseDeepLink(link))
        assertNull(LinkClient.parseDeepLink("cinelite://setup?server=x&code=1"))
        assertNull(LinkClient.parseDeepLink("https://example.org/?server=x&code=AB2CD3"))
        assertEquals("AB2CD3", Codes.clean(" ab2-cd3 "))
    }
}

class AssistTest {
    private val intro = SkipSegment(60.0, 150.0, intro = true, exact = true)
    private val outro = SkipSegment(1300.0, 1390.0, intro = false, exact = true)

    private fun at(pos: Long, seg: List<SkipSegment> = listOf(intro, outro), manual: Int = 85, ended: Boolean = false, next: Boolean = true, episodic: Boolean = true) =
        PlaybackAssist.offer(pos, 1440, episodic, next, seg, manual, ended)

    @Test
    fun exactIntroWinsOverTheManualJump() {
        assertEquals(150L, at(70).skipTo)
        assertNull(at(20).skipTo)
        assertNull(at(200).skipTo)
        assertEquals(115L, at(30, seg = emptyList()).skipTo)
        assertNull(at(30, seg = emptyList(), manual = 0).skipTo)
        assertNull(at(30, seg = emptyList(), episodic = false).skipTo)
    }

    @Test
    fun nextEpisodeFromTheOutroOn() {
        assertFalse(at(1200).upNext)
        assertTrue(at(1310).upNext)
        assertFalse(at(1310, seg = emptyList()).upNext)
        assertTrue(at(1425, seg = emptyList()).upNext)
        assertTrue(at(0, ended = true).upNext)
        assertFalse(at(1425, next = false).upNext)
    }

    @Test
    fun readsCommunityTimes() {
        val s = SkipTimes.parse("""{"found":true,"results":[{"interval":{"startTime":60.0,"endTime":150.0},"skipType":"op"},{"interval":{"startTime":9.0,"endTime":9.0},"skipType":"ed"}]}""")
        assertEquals(listOf(intro), s)
    }
}

class PartyTest {
    private val ep = PlayTarget(show, 1, 2)
    private fun room(playing: Boolean, pos: Double, age: Long = 0) = PartyState(room = "ABCD", media = show, season = 1, episode = 2, playing = playing, position = pos, age = age)

    @Test
    fun onlyDriftAboveTwoSecondsIsCorrected() {
        assertEquals(emptyList(), PartyDriver.follow(room(true, 100.0), ep, since = 1_000, position = 99.5, paused = false))
        assertEquals(listOf<PartyAction>(PartyAction.Seek(105)), PartyDriver.follow(room(true, 100.0, age = 2_000), ep, since = 3_000, position = 99.0, paused = false))
    }

    @Test
    fun pauseAndPlayFollowTheRoom() {
        assertEquals(listOf<PartyAction>(PartyAction.Pause), PartyDriver.follow(room(false, 50.0), ep, since = 60_000, position = 50.5, paused = false))
        assertEquals(listOf<PartyAction>(PartyAction.Play), PartyDriver.follow(room(true, 50.0), ep, since = 0, position = 50.5, paused = true))
    }

    @Test
    fun anotherEpisodeOpensAtTheRoomsPosition() {
        val a = PartyDriver.follow(room(true, 100.0), ep.copy(episode = 1), since = 5_000, position = 0.0, paused = false)
        assertEquals(listOf<PartyAction>(PartyAction.Open(PlayTarget(show, 1, 2, 105))), a)
    }
}
