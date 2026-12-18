package de.cinelite.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.crossfade
import de.cinelite.core.CineCore
import okio.Path.Companion.toPath

/** Platform image cache directory (null = memory only). */
expect fun imageCacheDir(): String?

/** Mean colour (ARGB) of a small decoded image. */
internal expect fun coil3.Image.meanColor(): Int

/**
 * One image pipeline per process: sized requests, shared HTTP pool. The defaults fit 1-2 GB projectors
 * (15 % memory, 50 MB disk); desktop and iOS pass higher caps.
 */
fun buildImageLoader(
    ctx: PlatformContext,
    core: CineCore,
    cacheDir: String? = imageCacheDir(),
    memory: Double = 0.15,
    diskMb: Long = 50,
    tweak: ImageLoader.Builder.() -> ImageLoader.Builder = { this }
): ImageLoader = ImageLoader.Builder(ctx)
    .components { add(KtorNetworkFetcherFactory(core.http)) }
    .memoryCache { MemoryCache.Builder().maxSizePercent(ctx, memory).build() }
    .diskCache { cacheDir?.let { DiskCache.Builder().directory(it.toPath()).maxSizeBytes(diskMb * 1024 * 1024).build() } }
    .crossfade(150)
    .tweak()
    .build()

private val washes = HashMap<String, Color>()

/** A poster colour pulled far towards the canvas, so it tints the room instead of glowing. */
internal fun washOf(argb: Int): Color {
    val c = Color(argb)
    val max = maxOf(c.red, c.green, c.blue).coerceAtLeast(0.05f)
    return lerp(Obsidian.Bg, Color(c.red / max, c.green / max, c.blue / max), 0.16f)
}

/** Ambient colour for a page: decoded once from a thumbnail, then reused. No live blur. */
@Composable
fun rememberWash(posterPath: String?): State<Color> {
    val ctx = LocalPlatformContext.current
    return produceState(washes[posterPath] ?: Obsidian.Bg, posterPath) {
        val path = posterPath ?: return@produceState
        val known = washes[path]
        if (known != null) { value = known; return@produceState }
        val req = ImageRequest.Builder(ctx).data("https://image.tmdb.org/t/p/w92$path").size(16, 24).build()
        val img = (SingletonImageLoader.get(ctx).execute(req) as? SuccessResult)?.image ?: return@produceState
        val c = runCatching { washOf(img.meanColor()) }.getOrNull() ?: return@produceState
        washes[path] = c
        value = c
    }
}

/** Paints [wash] from the top down into the canvas. */
fun Modifier.ambient(wash: State<Color>): Modifier = drawWithCache {
    val h = 620.dp.toPx().coerceAtMost(size.height)
    val brush = Brush.verticalGradient(listOf(wash.value, Obsidian.Bg), endY = h)
    onDrawBehind { drawRect(brush, size = Size(size.width, h)) }
}
