package de.cinelite.core

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import de.cinelite.ui.edgeProfileDir
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The real core on an empty folder; without a TMDB key it asks nobody anything. */
internal fun testCore(dir: File) = CineCore(dir.path, object : SecureStore {
    private val m = HashMap<String, String>()
    override fun get(name: String) = m[name]
    override fun set(name: String, value: String?) { if (value == null) m.remove(name) else m[name] = value }
})

class LibraryTest {
    private val dir = Files.createTempDirectory("cinelite").toFile()
    private val scope = CoroutineScope(Job() + Dispatchers.Default)
    private val movie = Media(603, "movie", "Matrix")
    private val other = Media(604, "movie", "Matrix 2")

    @AfterTest
    fun clean() { scope.cancel(); dir.deleteRecursively() }

    @Test
    fun profilesAreSeparateAndOverlapCanBeFound() {
        val lib = LibraryStore(dir.path, scope)
        lib.saveProfile("p2", "Haushalt", 1, null, null)
        lib.upsertWatchlist(movie)
        lib.upsertWatchlist(other)
        lib.selectProfile("p2")
        assertTrue(lib.watchlistNow().isEmpty())
        lib.upsertWatchlist(movie)
        val both = lib.watchlistNow(Profiles.MAIN).map { it.key }.intersect(lib.watchlistNow("p2").map { it.key }.toSet())
        assertEquals(setOf(movie.key), both)
    }

    @Test
    fun marksByHandMoveTheOpenEpisode() {
        val lib = LibraryStore(dir.path, scope)
        val show = TvDetailDto(7, "Dark", seasons = listOf(SeasonInfo(seasonNumber = 1, episodeCount = 3), SeasonInfo(seasonNumber = 2, episodeCount = 8)), lastEpisode = EpisodeDto(1, 2, 2))
        fun open() = lib.progressByKey("tv:7")?.let { it.season to it.episode }
        lib.setSeen(show, 1, listOf(1, 2), true)
        assertEquals(1 to 3, open())
        lib.setSeen(show, 1, listOf(3), true)
        assertEquals(2 to 1, open())
        lib.setSeen(show, 1, listOf(3), false)
        assertEquals(1 to 3, open())
        lib.saveProgress(show.toMedia(), 1, 3, 500, 2_000)
        lib.setSeen(show, 2, listOf(1, 2), true)
        assertEquals(1 to 3, open(), "an episode someone has started stays open")
        lib.setSeen(show, 1, listOf(3), true)
        assertNull(open(), "everything broadcast so far is seen")
        lib.setSeen(show, 1, listOf(1, 2, 3), false)
        lib.setSeen(show, 2, listOf(1, 2), false)
        assertNull(open(), "nothing is seen any more")
        lib.saveProgress(movie, null, null, 500, 7_000)
        lib.setSeen(movie, true)
        assertTrue(lib.progressNow().isEmpty() && movie.key in lib.seenNow())
    }

    @Test
    fun takingARemovalBackInventsNoHistory() {
        val lib = LibraryStore(dir.path, scope)
        lib.saveProgress(movie, null, null, 500, 7_000)
        lib.removeHistory(movie.key)
        lib.deleteProgress(movie.key)
        assertNull(lib.progressByKey(movie.key))
        lib.restoreProgress(movie.key)
        assertEquals(500L, lib.progressByKey(movie.key)?.positionSeconds)
        assertTrue(lib.historyNow().isEmpty())
    }

    @Test
    fun snapshotBringsDeletedTitlesBackAndSurvivesARestart() {
        val lib = LibraryStore(dir.path, scope)
        lib.upsertWatchlist(movie)
        lib.snapshots.take(lib.doc.value, SnapshotStore.IMPORT)
        lib.removeWatchlist(movie.key)
        assertTrue(lib.watchlistNow().isEmpty())
        lib.restore(assertNotNull(lib.snapshots.read(lib.snapshots.list.value.first())))
        assertEquals(listOf(movie.key), lib.watchlistNow().map { it.key })
        lib.flush()
        assertEquals(listOf(movie.key), LibraryStore(dir.path, scope).watchlistNow().map { it.key })
    }

    @Test
    fun keepsFifteenSnapshots() {
        val s = SnapshotStore(dir.path + "/snap")
        val doc = SyncDoc(prefs = mapOf("a" to PrefEntry("b", 1)))
        repeat(20) { s.take(doc, SnapshotStore.IMPORT, now = 1_000L + it) }
        assertEquals(15, s.list.value.size)
        assertEquals(15, java.io.File(dir, "snap").listFiles()!!.count { it.extension == "json" })
        s.take(doc, SnapshotStore.AUTO, now = 1_100L)
        assertEquals(15, SnapshotStore(dir.path + "/snap").list.value.size)
    }
}

class ProfileTest {
    private val dir = Files.createTempDirectory("cinelite").toFile()
    private val core = testCore(dir)
    private val movie = Media(603, "movie", "Matrix")
    private val show = Media(1399, "tv", "Thrones")

    @AfterTest
    fun clean() { core.scope.cancel(); dir.deleteRecursively() }

    private fun traces() = core.library.run { watchlistNow().size + progressNow().size + historyNow().size + seenNow().size } + core.settings.value.run { searches[activeProfile].orEmpty().size }

    @Test
    fun nothingOfOneProfileShowsUpInAnother() {
        val lib = core.library
        lib.upsertWatchlist(movie); lib.saveProgress(show, 1, 2, 300, 2_400); lib.setSeen(movie, true)
        core.settings.update { c -> c.copy(themes = mapOf(c.activeProfile to "TEAL"), langs = mapOf(c.activeProfile to "EN"), searches = mapOf(c.activeProfile to listOf("dune"))) }
        assertEquals(5, traces())
        core.selectProfile("home")
        assertEquals(0, traces())
        assertEquals(ThemeId.GOLD to Lang.DE, core.settings.value.run { theme to lang })
        lib.upsertWatchlist(show); lib.saveProgress(show, 3, 1, 60, 2_400)
        core.selectProfile(Profiles.MAIN)
        assertEquals(listOf(movie.key), lib.watchlistNow().map { it.key })
        assertEquals(1, lib.progressByKey(show.key)?.season)
        assertEquals(ThemeId.TEAL to Lang.EN, core.settings.value.run { theme to lang })
        lib.flush()
        assertEquals("home", LibraryStore(dir.path, core.scope, "home").run { active.value.also { assertEquals(listOf(show.key), watchlistNow().map { it.key }) } })
    }

    @Test
    fun deletingTheOpenProfileTakesThePinOfTheMainOne() {
        core.library.saveProfile(Profiles.MAIN, "Ich", 0, null, "1234")
        core.selectProfile("home")
        assertFalse(core.deleteProfile("home"))
        assertFalse(core.deleteProfile("home", "0000"))
        assertEquals("home", core.library.active.value)
        assertTrue(core.deleteProfile("guest"), "that opens nothing")
        assertTrue(core.deleteProfile("home", "1234"))
        assertEquals(Profiles.MAIN to listOf(Profiles.MAIN), core.library.active.value to Profiles.list(core.library.doc.value).map { it.id })
    }

    @Test
    fun recommendationsBelongToTheProfileTheyWereMadeFor() = runBlocking {
        val list = (1..15).joinToString(",") { """{"id":$it,"title":"T$it","poster_path":"/p$it.jpg"}""" }
        val http = HttpClient(MockEngine { respond("""{"id":603,"title":"Matrix","recommendations":{"results":[$list]}}""", headers = headersOf("Content-Type", "application/json")) })
        val forYou = ForYou(dir.path, core.library, TmdbRepository(http, { "testkey" }), core.scope) { Lang.DE }
        core.library.saveProgress(movie, null, null, 300, 7_000)
        forYou.refresh()
        val mine = withTimeout(10_000) { forYou.shelves.first { it.isNotEmpty() } }
        assertEquals("Weil du „Matrix“ gesehen hast", mine.single().title)
        assertEquals(mine, forYou.now(), "there at once for whoever comes back to the page")
        core.library.selectProfile("home")
        assertTrue(forYou.shelves.first().isEmpty() && forYou.now().isEmpty())
        forYou.refresh()
        delay(200)
        assertTrue(forYou.shelves.first().isEmpty())
    }
}

class SessionTest {
    private val dir = Files.createTempDirectory("cinelite").toFile()
    private val core = testCore(dir)
    private val show = Media(1399, "tv", "Thrones")

    @AfterTest
    fun clean() { core.scope.cancel(); dir.deleteRecursively() }

    private fun PlaybackSession.report(sec: Int, age: Int? = null) = onBridgeMessage("""{"type":"player","data":{"event":"timeupdate","currentTime":$sec,"duration":1440},"age":$age}""")
    private fun PlaybackSession.at(sec: Int) = assertNotNull(report(sec))

    @Test
    fun theFixedJumpIsOfferedOncePerEpisode() {
        val s = PlaybackSession(core, PlayTarget(show, 1, 1))
        s.at(30)
        assertEquals(115L, s.offer(false).skipTo)
        s.onSkipped(); s.at(115)
        assertNull(s.offer(false).skipTo)
        s.jump(1, 2, 0); s.at(30)
        assertEquals(115L, s.offer(false).skipTo)
    }

    @Test
    fun theFilmThatIsBeingReplacedDoesNotReportForTheNextEpisode() {
        val s = PlaybackSession(core, PlayTarget(show, 1, 1))
        s.at(1400)
        s.jump(1, 2, 0)
        assertNull(s.report(1400))
        assertNull(s.report(1401))
        s.persist()
        assertEquals(0L, s.position)
        assertFalse(seenKey(show, 1, 2) in core.library.seenNow())
        s.at(1); s.at(1400)
        assertEquals(1400L, s.position, "the next one may get there, too")
    }

    @Test
    fun aPauseLastsUntilThePlayerSaysOtherwise() {
        core.sources.put(SourceConfig("a", "a", SourceKind.EMBED, "https://a.example.org"))
        val s = PlaybackSession(core, PlayTarget(show, 1, 1))
        s.openNow()
        fun say(event: String, sec: Int) = assertNotNull(s.onBridgeMessage("""{"type":"player","data":{"event":"$event","currentTime":$sec,"duration":1440}}"""))
        fun store(episode: Int) = assertNotNull(s.onBridgeMessage("""{"type":"media","data":{"tv-1399":{"progress":{"watched":60,"duration":1440},"last_episode_watched":$episode}}}"""))
        assertEquals(false, say("timeupdate", 59).paused, "nothing said yet")
        assertEquals(true, say("pause", 60).paused)
        assertEquals(true, store(1).paused, "the page repeats its store every second")
        assertEquals(true, say("timeupdate", 70).paused, "a jump in the pause")
        assertEquals(false, say("playing", 71).paused)
        say("ended", 1440)
        assertTrue(store(1).ended)
        assertFalse(store(2).ended, "the page went on by itself")
        say("ended", 1440)
        s.jump(1, 3, 0); s.openNow()
        assertEquals(false to false, say("timeupdate", 1).run { paused to ended })
    }

    @Test
    fun aPageFromBeforeTheChangeDoesNotReportForWhatComesAfterIt() = runBlocking {
        listOf("a", "b").forEach { core.sources.put(SourceConfig(it, it, SourceKind.EMBED, "https://$it.example.org")) }
        val s = PlaybackSession(core, PlayTarget(show, 1, 1))
        s.openNow()
        delay(50)
        assertNotNull(s.report(60, age = 20))
        assertNotNull(s.switchTo("b"))
        assertNull(s.report(61, age = 60_000), "the page of a is still on screen")
        assertNull(core.settings.value.source, "b has not played yet")
        assertNotNull(s.report(62, age = 0))
        assertEquals("b", core.settings.value.source)
        s.jump(1, 2, 0)
        assertNull(s.report(1_400, age = 60_000), "at double speed the position alone says nothing")
        assertEquals(0L, s.position)
        assertFalse(seenKey(show, 1, 2) in core.library.seenNow())
    }

    @Test
    fun ninetyPercentCountsAsWatched() {
        val s = PlaybackSession(core, PlayTarget(show, 1, 1))
        s.at(700); s.persist()
        assertEquals(700L, core.library.progressByKey(show.key)?.positionSeconds)
        assertFalse(seenKey(show, 1, 1) in core.library.seenNow())
        s.at(1300); s.persist()
        assertTrue(seenKey(show, 1, 1) in core.library.seenNow())
    }

    @Test
    fun theSourceThatPlayedIsRememberedAndOneChosenByHandForAll() = runBlocking {
        listOf("a", "b", "c").forEach { core.sources.put(SourceConfig(it, it, SourceKind.EMBED, "https://$it.example.org")) }
        val film = PlayTarget(Media(603, "movie", "Matrix"))
        val s = PlaybackSession(core, film)
        assertEquals("a", s.openNow()?.source?.id)
        assertEquals("b", s.failover("steht")?.source?.id)
        s.at(60)
        assertEquals(mapOf("movie:603" to "b") to null, core.settings.value.run { sourceOf to source })
        val picked = assertNotNull(s.switchTo("c"))
        assertEquals("c" to 60L, picked.source.id to s.target.startSeconds)
        assertNull(core.settings.value.source, "it has not played yet")
        s.at(65)
        assertEquals("c", core.settings.value.source)
        assertEquals("c", PlaybackSession(core, PlayTarget(show, 1, 1)).openNow()?.source?.id)
        core.moveSource("c", -1)
        assertEquals(listOf("a", "c", "b"), core.sources.list().map { it.id })
        assertTrue(core.settings.value.run { source == null && sourceOf.isEmpty() }, "an order set by hand counts more")
    }
}

class PlayerProfileTest {
    @Test
    fun survivesAnUpdateThatEmptiesTheProgramFolder() {
        val base = Files.createTempDirectory("local").toFile()
        try {
            File(base, "CineLite/WebView2").mkdirs()
            File(base, "CineLite/WebView2/cookies").writeText("old")
            val dir = edgeProfileDir(base)
            assertEquals("old", File(dir, "cookies").readText())
            File(base, "CineLite").deleteRecursively()
            assertEquals(dir, edgeProfileDir(base))
            assertTrue(File(dir, "cookies").exists())
        } finally { base.deleteRecursively() }
    }
}

class QrTest {
    private fun read(q: QrCode): String {
        val scale = 6
        val border = 4
        val n = (q.size + 2 * border) * scale
        val px = IntArray(n * n) { i -> val x = i % n / scale - border; val y = i / n / scale - border; if (x in 0 until q.size && y in 0 until q.size && q[x, y]) 0 else 0xFFFFFF }
        val hints = mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))
        return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(n, n, px))), hints).text
    }

    @Test
    fun otherReadersUnderstandOurCodes() {
        listOf("http://192.168.1.141:49152?pin=4821", "x", LinkClient.deepLink("http://192.168.178.100:8787", "AB2CD3"), "https://example.org/" + "a".repeat(180))
            .forEach { assertEquals(it, read(QrCode.encode(it))) }
    }
}

class SetupHostTest {
    private fun call(url: String, method: String, body: String? = null): Pair<Int, String> {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 3000; c.readTimeout = 5000
        if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", "application/json"); c.outputStream.use { it.write(body.encodeToByteArray()) } }
        val code = c.responseCode
        return code to ((if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().decodeToString() } ?: "")
    }

    @Test
    fun onlyTheRightPinMaySubmitAndOnlyOnce() {
        var got: SetupForm? = null
        val host = startSetupHost { got = it; null } ?: return   // no network on this machine
        try {
            val root = host.url.substringBefore('?').trimEnd('/')
            assertTrue("<form" in call(host.url, "GET").second)
            val form = """{"bundle":{"embedUrl":"https://player.example.org"}}"""
            val wrong = if (host.pin == "0000") "0001" else "0000"
            assertTrue(call("$root/save?pin=$wrong", "POST", form).first in 400..499)
            assertEquals(413, call("$root/save?pin=${host.pin}", "POST", "x".repeat(17 * 1024 * 1024)).first, "the phone must learn that the files are too big")
            assertNull(got)
            assertEquals(200, call("$root/save?pin=${host.pin}", "POST", form).first)
            assertEquals("https://player.example.org", got?.bundle?.embedUrl)
            val again = runCatching { call("$root/save?pin=${host.pin}", "POST", form).first }
            assertFalse(again.getOrNull() == 200, "the page must close after one use")
        } finally { host.stop() }
    }
}
