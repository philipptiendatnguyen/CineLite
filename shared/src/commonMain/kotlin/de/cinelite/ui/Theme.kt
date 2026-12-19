package de.cinelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em

/** Short names for the [Tokens] palette. */
object Obsidian {
    val Bg = Tokens.Ink.Canvas
    val Glass = Tokens.Ink.Veil
    val GlassHi = Tokens.Ink.High
    val Border = Tokens.Ink.Hairline
    val Card = Tokens.Ink.Raised
    val CardHi = Tokens.Ink.High
    val Text = Tokens.Ink.Text
    val Sub = Tokens.Ink.Sub
    val Dim = Tokens.Ink.Dim
    val Alert = Tokens.Ink.Alert
}

val LocalAccent = staticCompositionLocalOf { Tokens.Ink.Accent }

fun accentColor(hex: String): Color = hex.toLongOrNull(16)?.let { Color(0xFF000000 or it) } ?: Tokens.Ink.Accent

/** Light editorial serif, bundled as a 55 KB Latin subset. Only for the wordmark, hero titles and rank numbers. */
internal expect val SerifFont: FontFamily

object Txt {
    private val s = Tokens.Type
    val Wordmark = Tokens.text(17, FontWeight.Normal, leading = 1.1f, tracking = 0.24.em, family = SerifFont)
    private val heroes = listOf(40, 33, 27).map { Tokens.text(it, FontWeight.Normal, leading = 1.08f, tracking = 0.03.em, family = SerifFont) }
    val Title = Tokens.text(s.title, FontWeight.SemiBold, leading = 1.15f, tracking = (-0.01).em)
    val Section = Tokens.text(s.section, FontWeight.SemiBold, tracking = (-0.01).em)
    /** Small spaced capitals above rows and groups. */
    val Eyebrow = Tokens.text(s.meta, FontWeight.SemiBold, Obsidian.Sub, tracking = 0.16.em)
    val CardTitle = Tokens.text(s.card, FontWeight.Medium)
    val Body = Tokens.text(s.body, FontWeight.Normal, Obsidian.Sub, leading = 1.5f)
    val Meta = Tokens.text(s.meta, FontWeight.Medium, Obsidian.Sub)
    val Button = Tokens.text(s.body, FontWeight.Medium)
    val NavLabel = Tokens.text(12, FontWeight.Medium)

    /** Long titles are set smaller, so capitals stay within two lines. */
    fun hero(title: String, compact: Boolean) = heroes[((if (title.length <= 18) 0 else if (title.length <= 34) 1 else 2) + if (compact) 1 else 0).coerceAtMost(2)]
}

val CardShape: Shape = Tokens.Radius.card
val PillShape: Shape = Tokens.Radius.pill
val PanelShape: Shape = Tokens.Radius.panel

/** Space around screen content, so every shared screen fits a phone, a window and a TV with overscan. */
class UiMetrics(val side: Dp, val top: Dp, val bottom: Dp, val card: Dp, val compact: Boolean, val tv: Boolean)

val LocalUi = staticCompositionLocalOf { UiMetrics(48.dp, 84.dp, 32.dp, 148.dp, compact = false, tv = false) }

fun Modifier.glass(shape: Shape = PanelShape, fill: Color = Obsidian.Glass): Modifier =
    background(fill, shape).border(1.dp, Obsidian.Border, shape)

@Composable
fun CineTheme(accent: Color, content: @Composable () -> Unit) {
    val scheme = darkColorScheme(
        primary = accent,
        onPrimary = Obsidian.Bg,
        secondary = accent,
        background = Obsidian.Bg,
        onBackground = Obsidian.Text,
        surface = Obsidian.Card,
        onSurface = Obsidian.Text,
        surfaceVariant = Obsidian.CardHi,
        onSurfaceVariant = Obsidian.Sub,
        surfaceContainer = Obsidian.Card,
        surfaceContainerHigh = Obsidian.CardHi,
        outline = Obsidian.Border,
        error = Obsidian.Alert
    )
    CompositionLocalProvider(LocalAccent provides accent) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
