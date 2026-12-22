package de.cinelite.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import de.cinelite.core.ThemeId
import kotlin.math.hypot

/**
 * The colours of one theme: a dark canvas, two raised surfaces, one hairline. The accent marks progress and the
 * current choice; focus is a light frame, because it has to stay readable from across the room without a hue.
 */
@Immutable
class Palette(
    val Bg: Color, val Card: Color, val CardHi: Color,
    /** Translucent stand-in for glass: no blur pass on a projector GPU. */
    val Glass: Color,
    val Text: Color, val Sub: Color, val Dim: Color,
    /** Pulls every ambient picture colour towards the theme. */
    val Tint: Color,
    /** Light in the lower left corner of the canvas; null = one flat colour. */
    val Glow: Color? = null
) {
    val Border = Color(0x1FFFFFFF)
    val Alert = Color(0xFFDB9184)
    internal val body = Tokens.text(14, FontWeight.Normal, Sub, leading = 1.5f)
    internal val meta = Tokens.text(12, FontWeight.Medium, Sub)

    companion object {
        private val all = mapOf(
            ThemeId.GOLD to Palette(
                Bg = Color(0xFF08090C), Card = Color(0xFF12141A), CardHi = Color(0xFF20232C), Glass = Color(0xD90C0E13),
                Text = Color(0xFFF5F1E8), Sub = Color(0xFF9E9890), Dim = Color(0xFF8A847B), Tint = Color(0xFF8A5A2B)
            ),
            ThemeId.TEAL to Palette(
                Bg = Color(0xFF051828), Card = Color(0xFF0B2A3D), CardHi = Color(0xFF154055), Glass = Color(0xD9082133),
                Text = Color(0xFFF5F7FA), Sub = Color(0xFFC3D3DC), Dim = Color(0xFFA9BECA), Tint = Color(0xFF0B6A80), Glow = Color(0xFF056877)
            )
        )

        fun of(id: ThemeId): Palette = all.getValue(id)

        /** Set by [CineTheme]; every read while composing or drawing follows a change. */
        internal var now by mutableStateOf(of(ThemeId.GOLD))
    }
}

/** The colours in use. */
val Obsidian: Palette get() = Palette.now

/** Canvas of the current theme. Costs a full-screen gradient, so it is only painted into bitmaps. */
internal fun DrawScope.paintCanvas() {
    val p = Obsidian
    drawRect(p.Bg)
    if (p.Glow != null) drawRect(Brush.radialGradient(0f to p.Glow, 0.96f to p.Bg, center = Offset(size.width * 0.2f, size.height * 0.95f), radius = hypot(size.width * 0.8f, size.height * 0.95f)))
}

/** The only place where sizes and motion are defined; TV, touch and desktop all read from here. */
object Tokens {
    /** 4 dp grid. */
    object Space {
        val xs = 4.dp
        val s = 8.dp
        val m = 12.dp
        val l = 16.dp
        val xl = 24.dp
        val xxl = 32.dp
        /** Gap between two shelves: a group has to read as a group. */
        val shelf = 32.dp
    }

    object Radius {
        val corner = 8.dp
        val card: Shape = RoundedCornerShape(corner)
        val panel: Shape = RoundedCornerShape(14.dp)
        val pill: Shape = RoundedCornerShape(50)
    }

    /** Only position, scale and opacity ever move, all of them while drawing. */
    object Motion {
        val ease = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
        val focus: TweenSpec<Float> = tween(180, easing = ease)
        val fade: TweenSpec<Float> = tween(200, easing = ease)
        /** Focus must rest this long before a title loads its details. */
        const val SETTLE_MS = 160L
        const val HERO_MS = 9_000L
        /** Buttons; cards take theirs from the quality level. */
        const val SCALE = 1.03f
        /** Focus frame. */
        val frame = 2.dp
    }

    /**
     * Size in sp; the TV frame enlarges all of them, because they are read from three metres. Without [leading] the
     * line height is that of the font (1.3): Android lays out a line with a height of its own several times slower.
     */
    fun text(size: Int, weight: FontWeight, color: Color = Color.Unspecified, leading: Float? = null, tracking: TextUnit = 0.em, family: FontFamily = Sans) =
        TextStyle(fontSize = size.sp, lineHeight = if (leading == null) TextUnit.Unspecified else (size * leading).sp, fontWeight = weight, letterSpacing = tracking, color = color, fontFamily = family)
}
