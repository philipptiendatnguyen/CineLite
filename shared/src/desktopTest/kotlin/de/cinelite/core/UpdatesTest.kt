package de.cinelite.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.toByteString
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val APK = "CineLite-android-universal.apk"
private val FILES = listOf(APK, "CineLite-windows-x64.msi", "CineLite-macos-arm64.dmg", "CineLite-macos-x64.dmg", "CineLite-ios-unsigned.ipa")

class UpdatesTest {
    private val dir = Files.createTempDirectory("cinelite").toFile()
    private val cache = File(dir, "update")
    private val scope = CoroutineScope(Job() + Dispatchers.Default)
    private val bytes = ByteArray(300_000) { (it * 7).toByte() }
    private val sum = bytes.toByteString().sha256().hex()
    private val asked = mutableListOf<String>()
    private val settings = DeviceSettings(dir.path)

    private var status = HttpStatusCode.OK
    private var offline = false
    private var served = bytes
    private var release = json("v1.3.0")

    @AfterTest
    fun clean() { scope.cancel(); dir.deleteRecursively() }

    private fun json(tag: String, digest: String? = "sha256:$sum", base: String = "${Updater.RELEASES}/download/$tag", more: String = "") =
        """{"tag_name":"$tag","draft":false,"prerelease":false,"body":"x"$more,"assets":[${FILES.joinToString(",") { """{"name":"$it","size":${bytes.size},"digest":${digest?.let { d -> "\"$d\"" }},"browser_download_url":"$base/$it"}""" }}]}"""

    private val http = HttpClient(MockEngine { r ->
        asked += r.url.toString()
        when {
            offline -> throw IOException("offline")
            r.url.host != "api.github.com" -> respond(served)
            status != HttpStatusCode.OK -> respondError(status)
            else -> respond(release)
        }
    }) { install(HttpTimeout) }

    private fun updater(version: String = "1.2.0", to: String? = cache.path) = Updater(UpdateTarget(version, APK, to), http, settings, scope)
    private fun Updater.offered() = runBlocking { offer.first() }
    private fun Updater.settled() = runBlocking { withTimeout(10_000) { state.first { it != UpdateState.Idle && it != UpdateState.Checking && it !is UpdateState.Loading } } }
    private fun files() = cache.list().orEmpty().sorted()

    @Test
    fun versionsAreComparedByTheirMeaning() {
        fun newer(a: String, b: String) = assertTrue(compareVersions(a, b)!! > 0 && compareVersions(b, a)!! < 0, "$a > $b")
        newer("v1.2.1", "1.2.0"); newer("1.10.0", "1.9.9"); newer("2.0.0", "1.99.99")
        newer("1.3.0", "1.3.0-beta"); newer("1.3.0-beta.11", "1.3.0-beta.2"); newer("1.3.0-rc", "1.3.0-beta"); newer("1.3.0-beta.1", "1.3.0-beta")
        assertEquals(0, compareVersions("v1.2.0", "1.2.0"))
        assertEquals(0, compareVersions("1.2.0+7", "1.2.0"))
        listOf("nightly", "1.2", "1.2.0/../x", "", "v1.2.0 ").forEach { assertNull(compareVersions(it, "1.0.0"), it) }
    }

    @Test
    fun everyDeviceGetsItsOwnFile() {
        fun pick(json: String, file: String) = LenientJson.decodeFromString(GhRelease.serializer(), json).update(file)
        FILES.forEach { f -> assertEquals(Update("1.3.0", "${Updater.RELEASES}/download/v1.3.0/$f", sum, bytes.size.toLong()), pick(json("v1.3.0"), f)) }
        assertNull(pick(json("v1.3.0"), "CineLite-linux.deb"))
        assertNull(pick(json("v1.3.0", digest = null), APK), "no checksum")
        assertNull(pick(json("v1.3.0", digest = "md5:12"), APK), "another checksum")
        assertNull(pick(json("v1.3.0", base = "https://github.com/someone/CineLite/releases/download/v1.3.0"), APK), "another repository")
    }

    @Test
    fun loadsChecksAndAsksOnce() = runBlocking {
        val u = updater()
        u.auto()
        val ready = assertIs<UpdateState.Ready>(u.state.value).update
        assertEquals(listOf("1.3.0-$APK"), files())
        assertEquals(ready, u.offered())
        assertEquals(File(cache, "1.3.0-$APK").path, u.installer(ready))
        u.answered(ready)
        assertNull(u.offered(), "asked once is enough")
        // The next start neither asks GitHub nor loads again, and the settings still have it.
        val requests = asked.size
        val next = Updater(UpdateTarget("1.2.0", APK, cache.path), http, DeviceSettings(dir.path), scope)
        next.auto()
        assertIs<UpdateState.Ready>(next.state.value)
        assertNull(next.offered())
        assertEquals(requests, asked.size)
    }

    @Test
    fun aFileThatDoesNotMatchIsDeleted() = runBlocking {
        served = bytes.copyOf().also { it[5]++ }
        val u = updater()
        u.auto()
        assertEquals(emptyList(), files())
        assertEquals(UpdateState.Idle, u.state.value)
        assertNull(settings.value.update)
        u.check()
        assertIs<UpdateState.Failed>(u.settled())
        assertEquals(emptyList(), files())
        served = bytes + 1
        val longer = updater()
        longer.check()
        assertIs<UpdateState.Failed>(longer.settled())
        assertEquals(emptyList(), files())
    }

    @Test
    fun aFileChangedAfterTheDownloadIsNotInstalled() = runBlocking {
        val u = updater()
        u.auto()
        val ready = assertIs<UpdateState.Ready>(u.state.value).update
        File(cache, "1.3.0-$APK").appendBytes(byteArrayOf(1))
        assertNull(u.installer(ready))
        assertEquals(emptyList(), files())
        assertIs<UpdateState.Failed>(u.state.value)
        assertNull(u.offered())
    }

    @Test
    fun byItselfItIsQuietAndRare() = runBlocking {
        offline = true
        val u = updater()
        u.auto()
        assertEquals(UpdateState.Idle, u.state.value)
        assertEquals(0, settings.value.updateCheckedAt, "nobody answered, so the next start may try again")
        offline = false
        for (refusal in listOf(HttpStatusCode.Forbidden, HttpStatusCode.TooManyRequests)) {
            status = refusal
            settings.update { it.copy(updateCheckedAt = 0) }
            asked.clear()
            u.auto(); u.auto()
            assertEquals(UpdateState.Idle, u.state.value)
            assertEquals(1, asked.size, "no second request after $refusal")
        }
        status = HttpStatusCode.OK
        settings.update { it.copy(updateCheckedAt = nowMillis() - Updater.EVERY_MS - 1) }
        u.auto()
        assertIs<UpdateState.Ready>(u.state.value)
        settings.update { it.copy(updateCheckedAt = nowMillis() + 1_000_000) }
        asked.clear()
        u.auto()
        assertEquals(1, asked.size, "the clock was set back")
    }

    @Test
    fun byHandItSaysWhatHappened() {
        val u = updater()
        status = HttpStatusCode.TooManyRequests
        u.check()
        assertIs<UpdateState.Failed>(u.settled())
        status = HttpStatusCode.OK
        for (old in listOf(json("v1.2.0"), json("v1.1.9"), json("nightly"), json("v1.3.0").replace("\"prerelease\":false", "\"prerelease\":true"), json("v1.3.0").replace("\"draft\":false", "\"draft\":true"))) {
            release = old
            val v = updater()
            v.check()
            assertEquals(UpdateState.Current, v.settled())
        }
        assertEquals(emptyList(), files())
    }

    @Test
    fun switchedOffItWaitsForTheUser() = runBlocking {
        settings.update { it.copy(autoUpdate = false) }
        val u = updater()
        u.auto()
        assertEquals(emptyList(), asked)
        u.check()
        val found = assertIs<UpdateState.Found>(u.settled()).update
        assertEquals(emptyList(), files())
        u.load(found)
        withTimeout(10_000) { u.state.first { it is UpdateState.Ready } }
        assertNull(u.offered())
    }

    @Test
    fun aSkippedVersionStaysAwayUntilTheNextOne() = runBlocking {
        val u = updater()
        u.auto()
        u.answered(assertNotNull(u.offered()), skip = true)
        assertEquals(emptyList(), files())
        settings.update { it.copy(updateCheckedAt = 0) }
        u.auto()
        assertEquals(UpdateState.Idle, u.state.value)
        assertEquals(emptyList(), files())
        release = json("v1.3.1")
        settings.update { it.copy(updateCheckedAt = 0) }
        u.auto()
        assertEquals("1.3.1", u.offered()?.version)
    }

    @Test
    fun installersOfInstalledVersionsGoAtTheNextStart() = runBlocking {
        updater().auto()
        File(cache, "1.2.5-$APK").writeText("old")
        File(cache, "1.3.0-$APK.part").writeText("half")
        updater().auto()
        assertEquals(listOf("1.3.0-$APK"), files())
        updater("1.3.0").auto()
        assertEquals(emptyList(), files())
        assertNull(settings.value.update)
    }

    @Test
    fun anIphoneIsOnlyTold() = runBlocking {
        val u = updater(to = null)
        u.auto()
        assertEquals("${Updater.RELEASES}/tag/v1.3.0", assertNotNull(u.offered()).page)
        assertEquals(1, asked.size)
        assertFalse(u.installs)
    }
}
