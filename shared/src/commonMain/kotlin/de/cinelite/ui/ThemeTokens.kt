package de.cinelite.ui

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * The only place where colours, sizes and motion are defined; TV, touch and desktop all read from here.
 * One canvas, two raised surfaces, one hairline. The accent marks progress and nothing else, because focus
 * has to stay readable from across the room without relying on a hue: white, brighter and larger.
 */
object Tokens {
    object Ink {
        val Canvas = Color(0xFF05070B)
        val Raised = Color(0xFF0F131A)
        val High = Color(0xFF191E28)
        /** Translucent stand-in for glass: no blur pass on a projector GPU. */
        val Veil = Color(0xE60C1017)
        val Hairline = Color(0x1FFFFFFF)
        val Text = Color(0xFFF4F5F7)
        val Sub = Color(0xFFAFB6C3)
        val Dim = Color(0xFF7C8594)
        val Alert = Color(0xFFE88A86)
        val Accent = Color(0xFFFF3B4E)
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
        val shelf = 36.dp
    }

    object Radius {
        val card: Shape = RoundedCornerShape(8.dp)
        val panel: Shape = RoundedCornerShape(14.dp)
        val pill: Shape = RoundedCornerShape(50)
    }

    object Motion {
        val focus: SpringSpec<Float> = spring(dampingRatio = 0.84f, stiffness = 460f)
        val fade: TweenSpec<Float> = tween(200)
        /** Focus must rest this long before a title loads its details. */
        const val SETTLE_MS = 180L
        const val HERO_MS = 9_000L
        const val SCALE = 1.06f
    }

    /** Sizes in sp for (touch, TV): type on a TV is read from three metres. */
    class Scale(val hero: Int, val title: Int, val section: Int, val card: Int, val body: Int, val meta: Int)
    val Touch = Scale(hero = 38, title = 26, section = 19, card = 14, body = 15, meta = 13)
    val Tv = Scale(hero = 40, title = 27, section = 20, card = 16, body = 16, meta = 14)

    fun text(size: Int, weight: FontWeight, color: Color = Ink.Text, leading: Float = 1.3f, tracking: TextUnit = 0.em) =
        TextStyle(fontSize = size.sp, lineHeight = (size * leading).sp, fontWeight = weight, letterSpacing = tracking, color = color)
}
