package de.cinelite.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import coil3.Bitmap
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.crossfade
import coil3.request.transformations
import coil3.transform.Transformation
import de.cinelite.core.CineCore
import kotlinx.coroutines.launch
import okio.Path.Companion.toPath
import coil3.size.Size as CoilSize

/** Platform image cache directory (null = memory only). */
expect fun imageCacheDir(): String?

internal expect fun Bitmap.toCompose(): ImageBitmap
internal expect fun ImageBitmap.toCoil(): Bitmap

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

/** The mean picture colour, pulled towards bronze and then far towards the canvas: it tints the room instead of glowing. */
internal fun washOf(pixels: IntArray): Color {
    var r = 0f; var g = 0f; var b = 0f
    pixels.forEach { val c = Color(it); r += c.red; g += c.green; b += c.blue }
    val max = maxOf(r, g, b).coerceAtLeast(0.05f)
    return lerp(Obsidian.Bg, lerp(Color(r / max, g / max, b / max), Tokens.Ink.Bronze, 0.6f), 0.14f)
}

/**
 * Picture, ambient tint and all scrims in one opaque bitmap, painted once on a worker thread. Live, these are
 * five full-screen blends per frame, which is what held the projector's GPU at 60 ms.
 */
internal class Dissolve(private val w: Int, private val h: Int, private val compact: Boolean) : Transformation() {
    override val cacheKey = "dissolve-$w-$h-$compact"

    override suspend fun transform(input: Bitmap, size: CoilSize): Bitmap {
        val src = input.toCompose()
        val crop = maxOf(w.toFloat() / src.width, h.toFloat() / src.height)
        val sw = (w / crop).toInt().coerceIn(1, src.width)
        val sh = (h / crop).toInt().coerceIn(1, src.height)
        fun DrawScope.picture() = drawImage(src, IntOffset((src.width - sw) / 2, (src.height - sh) / 4), IntSize(sw, sh), dstSize = IntSize(this.size.width.toInt(), this.size.height.toInt()))
        fun paint(to: ImageBitmap, block: DrawScope.() -> Unit) =
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(to), Size(to.width.toFloat(), to.height.toFloat()), block)

        val tiny = ImageBitmap(16, 9).also { paint(it) { picture() } }
        val wash = washOf(IntArray(16 * 9).also { tiny.readPixels(it) })
        val out = ImageBitmap(w, h, hasAlpha = false)
        paint(out) {
            val bg = Obsidian.Bg
            val (x, y) = this.size.width to this.size.height
            drawRect(bg)
            picture()
            if (!compact) drawRect(Brush.horizontalGradient(0f to wash.copy(alpha = 0.97f), 0.5f to wash.copy(alpha = 0.82f), 0.72f to wash.copy(alpha = 0.6f), 1f to Color.Transparent, startX = 0f, endX = x * 0.84f))
            drawRect(Brush.verticalGradient(0f to Color.Transparent, 0.55f to bg.copy(alpha = 0.86f), 0.85f to bg, startY = y * 0.34f, endY = y), Offset(0f, y * 0.34f), Size(x, y))
            drawRect(Brush.verticalGradient(listOf(wash.copy(alpha = 0.7f), Color.Transparent), endY = y * 0.24f), size = Size(x, y * 0.24f))
        }
        return out.toCoil()
    }
}

fun backdropRequest(ctx: PlatformContext, url: String, w: Int, h: Int, compact: Boolean = false): ImageRequest =
    ImageRequest.Builder(ctx).data(url).size(w, h).transformations(Dissolve(w, h, compact)).build()

private class Slides {
    var old by mutableStateOf<Painter?>(null)
    var now by mutableStateOf<Painter?>(null)
    val fade = Animatable(1f)
}

/**
 * Full-bleed picture that melts into the canvas. A change fades inside one draw call: no second layout and no
 * off-screen layer. [widthPx] x [heightPx] must have the shape of the space it fills.
 */
@Composable
fun Backdrop(url: String?, modifier: Modifier, widthPx: Int, heightPx: Int, compact: Boolean = false) {
    val ctx = LocalPlatformContext.current
    val scope = rememberCoroutineScope()
    val slides = remember { Slides() }
    LaunchedEffect(url, widthPx, heightPx, compact) {
        // No picture, or none to be had: fade to the canvas instead of keeping the previous title's.
        val image = url?.let { (SingletonImageLoader.get(ctx).execute(backdropRequest(ctx, it, widthPx, heightPx, compact)) as? SuccessResult)?.image }
        scope.launch {
            slides.fade.snapTo(0f)
            slides.old = slides.now
            slides.now = image?.asPainter(ctx)
            slides.fade.animateTo(1f, Tokens.Motion.fade)
            slides.old = null
        }
    }
    Spacer(modifier.drawBehind {
        val f = slides.fade.value
        slides.old?.run { if (f < 1f) draw(size, alpha = if (slides.now == null) 1f - f else 1f) }
        slides.now?.run { draw(size, alpha = f) }
    })
}
