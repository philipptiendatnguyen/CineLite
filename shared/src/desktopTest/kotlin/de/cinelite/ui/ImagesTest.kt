package de.cinelite.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import coil3.PlatformContext
import coil3.asImage
import coil3.memory.MemoryCache
import de.cinelite.core.testCore
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import coil3.size.Size as CoilSize

class ImagesTest {
    @Test
    fun aWeakDeviceKeepsFewPicturesAndHardlyAnyBehindThePlayer() {
        val dir = Files.createTempDirectory("cinelite").toFile()
        val core = testCore(dir)
        try {
            val cache = assertNotNull(buildImageLoader(PlatformContext.INSTANCE, core, cacheDir = null, lowRam = true).memoryCache)
            assertEquals(48L * 1024 * 1024, cache.maxSize)
            // 40 pictures of 2 MB.
            repeat(40) { cache[MemoryCache.Key("$it")] = MemoryCache.Value(ImageBitmap(1024, 512).toCoil().asImage()) }
            assertTrue(cache.size in 40L * 1024 * 1024..LOW_RAM_CACHE, "${cache.size}")
            assertNotNull(cache[MemoryCache.Key("39")])
            cache.trimToSize(LOW_RAM_KEEP)
            assertTrue(cache.size in 1..LOW_RAM_KEEP, "${cache.size}")
        } finally { core.scope.cancel(); dir.deleteRecursively() }
    }

    @Test
    fun aCardPictureIsCutOnceAndNeverEnlarged() = runBlocking {
        val wide = ImageBitmap(150, 150).painted { drawRect(Color.Red); drawRect(Color.Blue, size = Size(25f, 150f)) }
        val out = Cut(200, 300, 40f, shade = false).transform(wide.toCoil(), CoilSize.ORIGINAL).toCompose()
        assertEquals(150 to 225, out.width to out.height)
        val px = IntArray(150 * 225).also { out.readPixels(it) }
        assertEquals(0f, Color(px[0]).alpha, "the corner is open")
        assertEquals(Color.Red, Color(px[112 * 150]), "what sticks out is gone, the middle fills the card")
        assertEquals(Color.Red, Color(px[112 * 150 + 75]))
    }

    @Test
    fun theStripsOfABackdropShowNoSeam() = runBlocking {
        val flat = ImageBitmap(64, 36).painted { drawRect(Color.Red) }
        for (full in listOf(true, false)) {
            val out = Dissolve(320, 400, compact = false, full = full).transform(flat.toCoil(), CoilSize.ORIGINAL).toCompose()
            val px = IntArray(320 * 400).also { out.readPixels(it) }
            fun red(x: Int, y: Int) = Color(px[y * 320 + x]).run { red * alpha }
            assertTrue(red(300, 130) > 0.8f, "the picture is there: ${red(300, 130)}")
            for (x in listOf(0, 160, 319)) for (y in 1 until 400) assertTrue(abs(red(x, y) - red(x, y - 1)) < 0.03f, "full=$full x=$x y=$y: ${red(x, y - 1)} next to ${red(x, y)}")
        }
    }

    @Test
    fun onlyBlackLogosAreRecoloured() {
        val black = 0xFF101010.toInt(); val ivory = 0xFFF5F1E8.toInt(); val clear = 0
        assertTrue(tooDark(IntArray(100) { if (it < 60) black else clear }))
        assertFalse(tooDark(IntArray(100) { if (it < 60) ivory else clear }))
        assertFalse(tooDark(IntArray(100) { if (it < 50) black else if (it < 60) ivory else clear }), "light words with a dark part are readable")
        assertFalse(tooDark(IntArray(100) { clear }))
    }
}
