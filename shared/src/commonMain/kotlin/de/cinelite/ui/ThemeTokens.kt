package de.cinelite.ui

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * The only place where colours, sizes and motion are defined; TV, touch and desktop all read from here.
 * One warm canvas, two raised surfaces, one hairline. Gold marks progress and the current choice; focus is an
 * ivory frame, because it has to stay readable from across the room without relying on a hue.
 */
object Tokens {
    object Ink {
        val Canvas = Color(0xFF0B0A09)
        val Raised = Color(0xFF151311)
        val High = Color(0xFF231F1B)
        /** Translucent stand-in for glass: no blur pass on a projector GPU. */
        val Veil = Color(0xD9121010)
        val Hairline = Color(0x1FFFFFFF)
        val Text = Color(0xFFF5F1E8)
        val Sub = Color(0xFF9E9890)
        val Dim = Color(0xFF8A847B)
        val Alert = Color(0xFFDB9184)
        val Accent = Color(0xFFD4A86A)
        /** Pulls every ambient picture colour towards amber, so no page ever turns purple or cyan. */
        val Bronze = Color(0xFF8A5A2B)
    }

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
        val card: Shape = RoundedCornerShape(8.dp)
        val panel: Shape = RoundedCornerShape(14.dp)
        val pill: Shape = RoundedCornerShape(50)
    }

    object Motion {
        val focus: SpringSpec<Float> = spring(dampingRatio = 0.9f, stiffness = 700f)
        val fade: TweenSpec<Float> = tween(200)
        /** Focus must rest this long before a title loads its details. */
        const val SETTLE_MS = 160L
        const val HERO_MS = 9_000L
        const val SCALE = 1.03f
        /** Focus frame. */
        val frame = 1.5.dp
    }

    /** Sizes in sp; the TV frame enlarges all of them, because they are read from three metres. */
    class Scale(val title: Int, val section: Int, val card: Int, val body: Int, val meta: Int)
    val Type = Scale(title = 24, section = 18, card = 14, body = 14, meta = 12)

    fun text(size: Int, weight: FontWeight, color: Color = Ink.Text, leading: Float = 1.3f, tracking: TextUnit = 0.em, family: FontFamily? = null) =
        TextStyle(fontSize = size.sp, lineHeight = (size * leading).sp, fontWeight = weight, letterSpacing = tracking, color = color, fontFamily = family)
}
