package de.cinelite.core

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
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

class SessionTest {
    private val dir = Files.createTempDirectory("cinelite").toFile()
    private val core = CineCore(dir.path, object : SecureStore {
        private val m = HashMap<String, String>()
        override fun get(name: String) = m[name]
        override fun set(name: String, value: String?) { if (value == null) m.remove(name) else m[name] = value }
    })
    private val show = Media(1399, "tv", "Thrones")

    @AfterTest
    fun clean() { core.scope.cancel(); dir.deleteRecursively() }

    private fun PlaybackSession.at(sec: Int, ended: Boolean = false) =
        assertNotNull(onBridgeMessage("""{"type":"player","data":{"event":"${if (ended) "ended" else "timeupdate"}","currentTime":$sec,"duration":1440}}"""))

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
    fun ninetyPercentCountsAsWatched() {
        val s = PlaybackSession(core, PlayTarget(show, 1, 1))
        s.at(700); s.persist()
        assertEquals(700L, core.library.progressByKey(show.key)?.positionSeconds)
        assertFalse(seenKey(show, 1, 1) in core.library.seenNow())
        s.at(1300); s.persist()
        assertTrue(seenKey(show, 1, 1) in core.library.seenNow())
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
            assertNull(got)
            assertEquals(200, call("$root/save?pin=${host.pin}", "POST", form).first)
            assertEquals("https://player.example.org", got?.bundle?.embedUrl)
            val again = runCatching { call("$root/save?pin=${host.pin}", "POST", form).first }
            assertFalse(again.getOrNull() == 200, "the page must close after one use")
        } finally { host.stop() }
    }
}
