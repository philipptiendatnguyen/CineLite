package de.cinelite.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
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
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import okio.Path.Companion.toPath
import coil3.size.Precision
import coil3.size.Size as CoilSize

/** Platform image cache directory (null = memory only). */
expect fun imageCacheDir(): String?

internal expect fun Bitmap.toCompose(): ImageBitmap
internal expect fun ImageBitmap.toCoil(): Bitmap

/** Lets go of a decoded original that has been painted and is needed by nobody else. */
internal expect fun Bitmap.free()

/**
 * Paints onto the bitmap, one unit per pixel. Meant for worker threads: what is painted here costs no frame anything.
 * Never text: Compose sends all text of the process through one shared canvas, so painting any off the main thread
 * destroys memory and crashes the app.
 */
internal fun ImageBitmap.painted(block: DrawScope.() -> Unit): ImageBitmap =
    also { CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(it), Size(it.width.toFloat(), it.height.toFloat()), block) }

/** [src] fills everything; of what sticks out, the share [above] is cut off at the top. */
private fun DrawScope.cover(src: ImageBitmap, above: Float = 0.5f, blend: BlendMode = BlendMode.SrcOver) {
    val crop = maxOf(size.width / src.width, size.height / src.height)
    val sw = (size.width / crop).toInt().coerceIn(1, src.width)
    val sh = (size.height / crop).toInt().coerceIn(1, src.height)
    drawImage(src, IntOffset((src.width - sw) / 2, ((src.height - sh) * above).toInt()), IntSize(sw, sh), dstSize = IntSize(size.width.toInt(), size.height.toInt()), blendMode = blend)
}

/**
 * Cuts a picture to its place and rounds its corners, once, while it is loaded. A clip around it would be one more
 * layer for every card and more work for every pixel, in every frame. [shade]: darker towards the bottom, where
 * writing lies on it.
 */
internal class Cut(private val w: Int, private val h: Int, private val corner: Float, private val shade: Boolean) : Transformation() {
    override val cacheKey = "cut-$w-$h-$corner" + if (shade) "-${Obsidian.Bg.value}" else ""

    override suspend fun transform(input: Bitmap, size: CoilSize): Bitmap {
        val src = input.toCompose()
        val k = minOf(1f, src.width.toFloat() / w)   // never larger than what came in
        return ImageBitmap((w * k).toInt().coerceAtLeast(1), (h * k).toInt().coerceAtLeast(1)).painted {
            drawRoundRect(Color.Black, cornerRadius = CornerRadius(corner * k))
            cover(src, blend = BlendMode.SrcIn)
            if (shade) drawRect(Brush.verticalGradient(0.4f to Color.Transparent, 1f to Obsidian.Bg.copy(alpha = 0.94f)), blendMode = BlendMode.SrcAtop)
        }.also { input.free() }.toCoil()
    }
}

/** What [Img] asks for. A prefetch has to ask for exactly the same, or the card loads its picture a second time. */
fun Density.cardRequest(ctx: PlatformContext, url: String?, width: Dp, height: Dp, corner: Dp = Tokens.Radius.corner, shade: Boolean = false, crossfade: Int = 200): ImageRequest {
    val w = width.roundToPx()
    val h = height.roundToPx()
    return ImageRequest.Builder(ctx).data(url).size(w, h).precision(Precision.INEXACT).transformations(Cut(w, h, corner.toPx(), shade)).crossfade(crossfade).build()
}

private const val MB = 1024L * 1024

/** Most the picture cache may hold with 2.5 GB of memory or less, and what stays of it behind the player. */
const val LOW_RAM_CACHE = 48 * MB
const val LOW_RAM_KEEP = 12 * MB

/** One image pipeline per process: sized requests, shared HTTP pool. [lowRam] caps the memory cache at 48 MB. */
fun buildImageLoader(
    ctx: PlatformContext,
    core: CineCore,
    cacheDir: String? = imageCacheDir(),
    lowRam: Boolean = false,
    diskMb: Long = 250,
    tweak: ImageLoader.Builder.() -> ImageLoader.Builder = { this }
): ImageLoader = ImageLoader.Builder(ctx)
    .components { add(KtorNetworkFetcherFactory(core.http)) }
    .memoryCache { MemoryCache.Builder().apply { if (lowRam) maxSizeBytes(LOW_RAM_CACHE) else maxSizePercent(ctx, 0.25) }.build() }
    .diskCache { cacheDir?.let { DiskCache.Builder().directory(it.toPath()).maxSizeBytes(diskMb * MB).build() } }
    .crossfade(200)
    .tweak()
    .build()

/** The mean picture colour, pulled towards the theme and then far towards the canvas: it tints the room instead of glowing. */
internal fun washOf(pixels: IntArray): Color {
    var r = 0f; var g = 0f; var b = 0f
    pixels.forEach { val c = Color(it); r += c.red; g += c.green; b += c.blue }
    val max = maxOf(r, g, b).coerceAtLeast(0.05f)
    return lerp(Obsidian.Bg, lerp(Color(r / max, g / max, b / max), Obsidian.Tint, 0.6f), 0.14f)
}

private const val STRIP = 90

/**
 * Picture, ambient tint and all scrims in one bitmap, painted once on a worker thread. Live, these are five
 * full-screen blends per frame, which is what held the projector's GPU at 60 ms. The picture fades out towards the
 * bottom: [full] pictures (TV) have the canvas painted in and are opaque, the others let the page shine through.
 */
internal class Dissolve(private val w: Int, private val h: Int, private val compact: Boolean, private val full: Boolean) : Transformation() {
    override val cacheKey = "dissolve-$w-$h-$compact-$full-${Obsidian.Bg.value}"

    override suspend fun transform(input: Bitmap, size: CoilSize): Bitmap {
        val src = input.toCompose()
        val tiny = ImageBitmap(16, 9).painted { cover(src, above = 0.25f) }
        val wash = washOf(IntArray(16 * 9).also { tiny.readPixels(it) })
        return ImageBitmap(w, h, hasAlpha = !full).painted {
            val (x, y) = this.size.width to this.size.height
            if (full) paintCanvas()
            // One layer, so that the picture and its tints fade out together, whatever lies behind them. Strip by strip:
            // a layer for all of it would need as much memory as the picture itself.
            for (top in 0 until h step STRIP) {
                val strip = Rect(0f, top.toFloat(), x, minOf(top + STRIP, h).toFloat())
                clipRect(strip.left, strip.top, strip.right, strip.bottom) {
                    drawContext.canvas.saveLayer(strip, Paint())
                    cover(src, above = 0.25f)
                    if (!compact) drawRect(
                        Brush.radialGradient(0.3f to Color.Transparent, 0.66f to wash.copy(alpha = 0.72f), 1f to wash.copy(alpha = 0.97f), center = Offset(x * 0.82f, y * 0.3f), radius = x * 0.76f)
                    )
                    // Behind the bar: the names of the pages have to be readable on a bright picture too.
                    drawRect(Brush.verticalGradient(0f to wash.copy(alpha = 0.86f), 0.6f to wash.copy(alpha = 0.62f), 1f to Color.Transparent, endY = y * 0.3f), size = Size(x, y * 0.3f))
                    drawRect(
                        Brush.verticalGradient(0f to Color.Black, 0.55f to Color.Black.copy(alpha = 0.14f), 0.85f to Color.Transparent, startY = y * 0.34f, endY = y),
                        blendMode = BlendMode.DstIn
                    )
                    drawContext.canvas.restore()
                }
            }
        }.also { input.free() }.toCoil()
    }
}

fun backdropRequest(ctx: PlatformContext, url: String, w: Int, h: Int, compact: Boolean = false, full: Boolean = false): ImageRequest =
    ImageRequest.Builder(ctx).data(url).size(w, h).transformations(Dissolve(w, h, compact, full)).build()

/** Whether a logo was made for a bright background: next to nothing of what is visible in it is light. */
internal fun tooDark(pixels: IntArray): Boolean {
    var visible = 0; var light = 0
    pixels.forEach { val c = Color(it); if (c.alpha > 0.4f) { visible++; if (0.3f * c.red + 0.59f * c.green + 0.11f * c.blue > 0.4f) light++ } }
    return visible > 0 && light * 12 < visible
}

/** Black title logos turn ivory; all others stay as they are. */
private object Legible : Transformation() {
    override val cacheKey = "legible"
    override suspend fun transform(input: Bitmap, size: CoilSize): Bitmap {
        val src = input.toCompose()
        fun ImageBitmap.logo(filter: ColorFilter?) = painted { drawImage(src, dstSize = IntSize(width, height), colorFilter = filter) }
        val sample = ImageBitmap(64, 24).logo(null)
        // Handed on through [toCoil] even when unchanged: it puts the pixels into graphics memory here, not in the first frame that shows them.
        if (!tooDark(IntArray(64 * 24).also { sample.readPixels(it) })) return src.toCoil()
        return ImageBitmap(src.width, src.height).logo(ColorFilter.tint(Color(0xFFF5F1E8))).also { input.free() }.toCoil()
    }
}

fun logoRequest(ctx: PlatformContext, url: String): ImageRequest =
    ImageRequest.Builder(ctx).data(url).size(500, 280).precision(Precision.INEXACT).transformations(Legible).build()

private class Slides {
    var old by mutableStateOf<Painter?>(null)
    var now by mutableStateOf<Painter?>(null)
    val fade = Animatable(1f)

    suspend fun show(p: Painter?) {
        if (p == null && now == null) return
        fade.snapTo(0f)
        old = now
        now = p
        fade.animateTo(1f, Tokens.Motion.fade)
        old = null
    }
}

/** A new title may wait this long for its picture before the previous one is taken away. */
private const val STALE_MS = 80L

/**
 * Full-bleed picture that melts into the canvas. A change fades inside one draw call: no second layout and no
 * off-screen layer. [widthPx] x [heightPx] must have the shape of the space it fills. [full]: it is the whole screen
 * (TV) and paints the canvas itself wherever there is no picture, so no pixel is painted twice.
 */
@Composable
fun Backdrop(url: String?, modifier: Modifier, widthPx: Int, heightPx: Int, compact: Boolean = false, full: Boolean = false) {
    val ctx = LocalPlatformContext.current
    val slides = remember { Slides() }
    val palette = Obsidian
    LaunchedEffect(url, widthPx, heightPx, compact, palette) {
        val next = async { url?.let { (SingletonImageLoader.get(ctx).execute(backdropRequest(ctx, it, widthPx, heightPx, compact, full)) as? SuccessResult)?.image?.asPainter(ctx) } }
        // The picture of one title never stands behind the name of another.
        if (withTimeoutOrNull(STALE_MS) { next.join() } == null) slides.show(null)
        slides.show(next.await())
    }
    Spacer(modifier.then(if (full) Modifier.canvas { slides.fade.value < 1f && (slides.old == null || slides.now == null) || slides.now == null } else Modifier).drawBehind {
        val f = slides.fade.value
        slides.old?.run { if (f < 1f) draw(size, alpha = if (slides.now == null) 1f - f else 1f) }
        slides.now?.run { draw(size, alpha = f) }
    })
}
