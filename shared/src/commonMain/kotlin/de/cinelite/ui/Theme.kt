package de.cinelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import de.cinelite.core.Quality
import de.cinelite.core.ThemeId

val LocalAccent = staticCompositionLocalOf { Color(0xFFD4A86A) }

/** How much the interface may cost on this device. */
val LocalQuality = staticCompositionLocalOf { Quality.BALANCED }

fun accentColor(hex: String): Color = Color(0xFF000000 or (hex.toLongOrNull(16) ?: 0xD4A86A))

/** A font file from shared/src/fonts/font: Latin subsets of 33 to 43 KB, nothing is fetched at run time. */
internal expect fun bundledFont(name: String, weight: Int): Font?

private fun family(name: String, vararg weights: Int): FontFamily =
    weights.map { bundledFont("${name}_$it", it) }.filterNotNull().let { if (it.isEmpty()) FontFamily.Default else FontFamily(it) }

/** Everything people read. */
val Sans: FontFamily = family("dm_sans", 400, 500, 700)
/** Only the wordmark, rank numbers and titles without a logo. */
internal val Serif: FontFamily = family("fraunces", 600)

object Txt {
    val Wordmark = Tokens.text(18, FontWeight.SemiBold, leading = 1.1f, tracking = (-0.01).em, family = Serif)
    private val heroes = listOf(44, 36, 30, 26).map { Tokens.text(it, FontWeight.SemiBold, leading = 1.06f, tracking = (-0.02).em, family = Serif) }
    val Title = Tokens.text(24, FontWeight.Bold, leading = 1.15f, tracking = (-0.02).em)
    /** Heading of a row or a group. */
    val Section = Tokens.text(17, FontWeight.Bold, tracking = (-0.01).em)
    val CardTitle = Tokens.text(14, FontWeight.Medium)
    val Button = Tokens.text(14, FontWeight.Medium)
    val NavLabel = Tokens.text(13, FontWeight.Medium)
    val Body: TextStyle get() = Obsidian.body
    /** Years, ratings, times. All figures of the medium weight have the same width; that is built into the font. */
    val Meta: TextStyle get() = Obsidian.meta

    /** The number beside a ranked poster of this [width]. */
    fun rank(width: Dp) = Tokens.text((width.value * 1.15f).toInt(), FontWeight.SemiBold, Obsidian.Dim.copy(alpha = 0.6f), tracking = (-0.04).em, family = Serif)

    /** Long titles are set smaller, so they stay within two lines. */
    fun hero(title: String, compact: Boolean) = heroes[(if (title.length <= 18) 0 else if (title.length <= 34) 1 else 2) + if (compact) 1 else 0]
}

val CardShape: Shape = Tokens.Radius.card
val PillShape: Shape = Tokens.Radius.pill
val PanelShape: Shape = Tokens.Radius.panel

/** Space around screen content, so every shared screen fits a phone, a window and a TV with overscan. */
class UiMetrics(val side: Dp, val top: Dp, val bottom: Dp, val card: Dp, val compact: Boolean, val tv: Boolean)

val LocalUi = staticCompositionLocalOf { UiMetrics(48.dp, 84.dp, 32.dp, 148.dp, compact = false, tv = false) }

fun Modifier.glass(shape: Shape = PanelShape, fill: Color = Obsidian.Glass): Modifier =
    background(fill, shape).border(1.dp, Obsidian.Border, shape)

/**
 * The page behind everything. A theme with a glow is painted into one bitmap, not blended again in every frame.
 * [on] is asked while drawing: a page may be covered by an opaque picture.
 */
fun Modifier.canvas(on: () -> Boolean = { true }): Modifier = drawWithCache {
    val baked = if (Obsidian.Glow == null) null else ImageBitmap((size.width / 2).toInt().coerceAtLeast(1), (size.height / 2).toInt().coerceAtLeast(1), hasAlpha = false).also { b ->
        CanvasDrawScope().draw(this, layoutDirection, Canvas(b), Size(b.width.toFloat(), b.height.toFloat())) { paintCanvas() }
    }
    onDrawBehind {
        if (on()) if (baked == null) drawRect(Obsidian.Bg) else drawImage(baked, dstSize = IntSize(size.width.toInt(), size.height.toInt()))
    }
}

/** Colours and type; the focus frame of a window comes from [RingHost]. */
@Composable
fun CineTheme(theme: ThemeId, accent: Color, quality: Quality, content: @Composable () -> Unit) {
    val p = remember(theme) { Palette.of(theme).also { Palette.now = it } }
    val scheme = remember(p, accent) {
        darkColorScheme(
            primary = accent, onPrimary = p.Bg, secondary = accent, background = p.Bg, onBackground = p.Text, surface = p.Card, onSurface = p.Text,
            surfaceVariant = p.CardHi, onSurfaceVariant = p.Sub, surfaceContainer = p.Card, surfaceContainerHigh = p.CardHi, outline = p.Border, error = p.Alert
        )
    }
    CompositionLocalProvider(LocalAccent provides accent, LocalQuality provides quality) {
        MaterialTheme(colorScheme = scheme) { CompositionLocalProvider(LocalContentColor provides p.Text, content = content) }
    }
}
