package de.cinelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Obsidian palette: deep blue-black, fake glass (translucent fill + hairline border, no blur shaders). */
object Obsidian {
    val Bg = Color(0xFF06080D)
    val Glass = Color(0xE6131722)
    val GlassHi = Color(0xEB1A1F2C)
    val Border = Color.White.copy(alpha = 0.14f)
    val Card = Color(0xFF131722)
    val CardHi = Color(0xFF1D2231)
    val Text = Color(0xFFF7F8FA)
    val Sub = Color(0xFFB9C1D1)
    val Dim = Color(0xFF7D8699)
    val Star = Color(0xFFFFC94D)
}

val LocalAccent = staticCompositionLocalOf { Color(0xFFFF3B4E) }

fun accentColor(hex: String): Color = hex.toLongOrNull(16)?.let { Color(0xFF000000 or it) } ?: Color(0xFFFF3B4E)

object Txt {
    val Hero = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold, lineHeight = 40.sp, letterSpacing = (-0.5).sp, color = Obsidian.Text)
    val HeroCompact = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, lineHeight = 31.sp, color = Obsidian.Text)
    val Title = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, lineHeight = 28.sp, color = Obsidian.Text)
    val Section = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Obsidian.Text)
    val CardTitle = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, lineHeight = 18.sp, color = Obsidian.Text)
    val Body = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, color = Obsidian.Sub)
    val Meta = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, color = Obsidian.Sub)
    val Button = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
}

val CardShape: Shape = RoundedCornerShape(12.dp)
val PillShape: Shape = RoundedCornerShape(50)
val PanelShape: Shape = RoundedCornerShape(18.dp)

fun Modifier.glass(shape: Shape = PanelShape, fill: Color = Obsidian.Glass): Modifier =
    background(fill, shape).border(1.dp, Obsidian.Border, shape)

@Composable
fun CineTheme(accent: Color, content: @Composable () -> Unit) {
    val scheme = darkColorScheme(
        primary = accent,
        onPrimary = Color.White,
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
        error = Color(0xFFFF6B6B)
    )
    CompositionLocalProvider(LocalAccent provides accent) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
