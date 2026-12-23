package de.cinelite.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.dp
import de.cinelite.core.CineCore
import de.cinelite.core.SecureStore
import de.cinelite.core.Update
import de.cinelite.core.UpdateTarget
import de.cinelite.core.nowMillis
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The card on phones and computers: it blocks nothing beside it, and no tap on it reaches the page behind. */
class UpdatePromptTest {
    private val dir = Files.createTempDirectory("cinelite").toFile()

    private class Host : PlatformHost {
        override val kind = HostKind.DESKTOP
        override val versionName = "1.2.0"
        override fun setFullscreen(on: Boolean) = Unit
        override fun isFullscreen() = false
        override fun setPlayerMode(on: Boolean) = Unit
        override fun openExternal(url: String) = Unit
    }

    @Test
    fun theCardCatchesItsOwnTapsAndStaysAwayFromFilms() {
        val cache = File(dir, "update")
        val core = CineCore(dir.path, object : SecureStore {
            override fun get(name: String): String? = null
            override fun set(name: String, value: String?) = Unit
        }, UpdateTarget("1.2.0", "x.msi", cache.path))
        // Already loaded, and GitHub was asked just now: nothing goes over the network.
        cache.mkdirs()
        File(cache, "1.3.0-x.msi").writeText("x")
        core.settings.update { it.copy(updateCheckedAt = nowMillis(), update = Update("1.3.0", "", "", 1)) }
        runBlocking { core.updates.auto(); assertNotNull(core.updates.offer.first()) }

        val nav = Navigator()
        var behind = 0
        val scene = ImageComposeScene(1000, 800) {
            CompositionLocalProvider(LocalHost provides Host(), LocalUi provides UiMetrics(48.dp, 0.dp, 40.dp, 152.dp, compact = false, tv = false)) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().clickable { behind++ })
                    UpdatePrompt(core, nav, OverlayState(), Modifier.align(Alignment.BottomCenter))
                }
            }
        }
        var time = 0L
        fun settle() = repeat(20) { scene.render(time); Thread.sleep(5); time += 16_000_000 }
        fun tap(x: Float, y: Float) {
            for (e in listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)) { scene.sendPointerEvent(e, Offset(x, y), timeMillis = time / 1_000_000); settle() }
        }
        try {
            settle()
            tap(500f, 100f)
            assertEquals(1, behind, "the page stays usable")
            // The upper edge of the card, right of its title.
            tap(700f, 640f)
            assertEquals(1, behind, "a tap on the card went through it")
            nav.push(Screen.Settings)
            settle()
            tap(700f, 640f)
            assertEquals(2, behind, "no card anywhere but on the main pages")
            nav.back()
            settle()
            tap(700f, 640f)
            assertEquals(2, behind)
            core.updates.answered(Update("1.3.0", "", "", 1))
            settle()
            tap(700f, 640f)
            assertEquals(3, behind, "answered, so it is gone")
            assertNull(runBlocking { core.updates.offer.first() })
            assertTrue(File(cache, "1.3.0-x.msi").exists(), "later means later, the file stays")
        } finally { scene.close(); dir.deleteRecursively() }
    }
}
