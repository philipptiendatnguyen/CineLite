package de.cinelite.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncMergeTest {
    private val movie = Media(id = 603, type = "movie", title = "Matrix")
    private val show = Media(id = 1399, type = "tv", title = "GoT")

    private fun wl(m: Media, t: Long, deleted: Boolean = false) = WatchlistEntry(m, addedAt = 1, updatedAt = t, deleted = deleted)

    @Test
    fun newerWins() {
        val a = SyncDoc(prefs = mapOf("accentColor" to PrefEntry("FF3B4E", 10)))
        val b = SyncDoc(prefs = mapOf("accentColor" to PrefEntry("0A84FF", 20)))
        assertEquals("0A84FF", SyncMerge.merge(a, b).prefs.getValue("accentColor").value)
        assertEquals("0A84FF", SyncMerge.merge(b, a).prefs.getValue("accentColor").value)
    }

    @Test
    fun tombstoneWinsTieAndBlocksResurrection() {
        val a = SyncDoc(watchlist = mapOf(movie.key to wl(movie, 50)))
        val b = SyncDoc(watchlist = mapOf(movie.key to wl(movie, 50, deleted = true)))
        assertTrue(SyncMerge.merge(a, b).watchlist.getValue(movie.key).deleted)
        val stale = SyncDoc(watchlist = mapOf(movie.key to wl(movie, 40)))
        assertTrue(SyncMerge.merge(SyncMerge.merge(a, b), stale).watchlist.getValue(movie.key).deleted)
    }

    @Test
    fun commutativeAssociativeIdempotent() {
        val a = SyncDoc(
            watchlist = mapOf(movie.key to wl(movie, 5)),
            progress = mapOf(show.key to ProgressEntry(show, 1, 2, 300.0, 3000.0, updatedAt = 7))
        )
        val b = SyncDoc(
            watchlist = mapOf(show.key to wl(show, 6)),
            progress = mapOf(show.key to ProgressEntry(show, 1, 3, 10.0, 3000.0, updatedAt = 9))
        )
        val c = SyncDoc(prefs = mapOf("embedBaseUrl" to PrefEntry("https://player.example.org", 3)))
        val ab = SyncMerge.merge(a, b)
        assertEquals(ab, SyncMerge.merge(b, a))
        assertEquals(SyncMerge.merge(ab, c), SyncMerge.merge(a, SyncMerge.merge(b, c)))
        assertEquals(ab, SyncMerge.merge(ab, ab))
        assertEquals(3, ab.progress.getValue(show.key).episode)
        assertEquals(9, ab.updatedAt)
    }

    @Test
    fun roundTripsAndIgnoresUnknownKeys() {
        val d = SyncDoc(updatedAt = 1, prefs = mapOf("accentColor" to PrefEntry("FF3B4E", 1)))
        assertEquals(d, SyncMerge.decode(SyncMerge.encode(d)))
        val future = """{"schema":2,"updatedAt":1,"newField":true,"prefs":{"accentColor":{"value":"FF3B4E","updatedAt":1}}}"""
        assertEquals("FF3B4E", SyncMerge.decode(future).prefs.getValue("accentColor").value)
        assertTrue(SyncMerge.encode(d).contains("\"schema\":1"))
    }
}

class EmbedTest {
    private val base = "https://player.example.org/de"
    private val opts = EmbedOptions(color = "#ff3b4e", progress = 120)

    @Test
    fun movieRoute() {
        val u = Embed.url(base, PlayTarget(Media(603, "movie", "Matrix")), opts)
        assertTrue(u.startsWith("https://player.example.org/de/movie/603?"), u)
        assertTrue("color=FF3B4E" in u && "autoplay=true" in u && "progress=120" in u, u)
        assertFalse("nextEpisode" in u, u)
    }

    @Test
    fun tvAndAnimeRoutes() {
        val tv = Embed.url(base, PlayTarget(Media(1399, "tv", "GoT"), season = 2, episode = 5), opts.copy(progress = 3))
        assertTrue(tv.startsWith("https://player.example.org/de/tv/1399/2/5?"), tv)
        assertTrue("nextEpisode=true" in tv && "episodeSelector=true" in tv && "autoplayNextEpisode=true" in tv, tv)
        assertFalse("progress=" in tv, tv)
        val anime = Embed.url(base, PlayTarget(Media(1, "tv", "X"), episode = 7, anilistId = 21), opts)
        assertTrue(anime.startsWith("https://player.example.org/de/anime/21/7?"), anime)
    }

    @Test
    fun normalizesAndLocksHost() {
        assertEquals("https://player.example.org/de", Embed.normalizeBase(" player.example.org/de/ "))
        assertNull(Embed.normalizeBase("ftp://x.org"))
        assertNull(Embed.normalizeBase("localhost"))
        assertEquals("player.example.org", Embed.lockHost("https://www.player.example.org/de"))
        assertTrue(Embed.hostAllowed("cdn.player.example.org", "player.example.org"))
        assertFalse(Embed.hostAllowed("evil.com", "player.example.org"))
        assertTrue(AdShield.hostBlocked("securepubads.g.doubleclick.net"))
    }
}

class PlayerEventsTest {
    @Test
    fun parsesPlayerEvent() {
        val p = """{"type":"player","data":{"event":"timeupdate","currentTime":61.5,"duration":3600,"season":1,"episode":4}}"""
        val u = assertNotNull(PlayerEvents.parse(p, 1399))
        assertEquals(61.5, u.currentTime)
        assertEquals(4, u.episode)
        assertNull(u.paused, "a jump in a paused film sends this, too")
    }

    @Test
    fun parsesMediaData() {
        val p = """{"type":"media","data":{"tv-1399":{"id":1399,"progress":{"watched":900,"duration":3000},"last_season_watched":"2","last_episode_watched":"3"}}}"""
        val u = assertNotNull(PlayerEvents.parse(p, 1399))
        assertEquals(900.0, u.currentTime)
        assertEquals(2, u.season)
        assertEquals(3, u.episode)
        assertNull(PlayerEvents.parse(p, 42))
    }

    @Test
    fun rejectsGarbage() {
        assertNull(PlayerEvents.parse("not json", 1))
        assertNull(PlayerEvents.parse("""{"type":"player","data":{"event":"play"}}""", 1))
    }
}

class DiagnosticsTest {
    @Test
    fun httpFailureShowsStagePathAndCode() {
        val d = TmdbCallException("trending/all/week", TmdbException(401)).diagnostic("CATALOG")
        assertEquals("CATALOG · api.themoviedb.org/3/trending/all/week · HTTP 401 – TMDB-Key ungültig (401).", d)
    }

    @Test
    fun networkFailureNeverLeaksTheKey() {
        val cause = IllegalStateException("Request timeout [url=https://api.themoviedb.org/3/movie/603?language=de-DE&api_key=abcdef0123456789]")
        val d = TmdbCallException("movie/603", cause).diagnostic("DETAILS")
        assertTrue(d.startsWith("DETAILS · api.themoviedb.org/3/movie/603 · IllegalStateException: "), d)
        assertFalse(d.contains("abcdef0123456789"), d)
        assertTrue(d.contains("api_key=***"), d)
    }

    @Test
    fun masksBearerTokens() {
        assertEquals("Authorization: Bearer ***", maskSecrets("Authorization: Bearer eyJhbGciOi.xyz"))
    }
}
