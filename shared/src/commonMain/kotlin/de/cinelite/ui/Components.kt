package de.cinelite.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import de.cinelite.core.Media
import de.cinelite.core.WatchProgress
import de.cinelite.core.fraction
import de.cinelite.core.label
import de.cinelite.core.ratingText
import de.cinelite.core.remainingText
import kotlinx.coroutines.launch

@Composable
fun Img(url: String?, modifier: Modifier, widthPx: Int, heightPx: Int, crossfade: Int = 150) {
    val ctx = LocalPlatformContext.current
    val req = remember(url, widthPx, heightPx) {
        ImageRequest.Builder(ctx).data(url).size(widthPx, heightPx).precision(Precision.INEXACT).crossfade(crossfade).build()
    }
    AsyncImage(model = req, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
}

/** Hover (mouse), press (touch) and focus (keyboard) lift: spring scale + accent ring, no shadows. */
@Composable
fun Modifier.lift(interaction: MutableInteractionSource, shape: Shape, scaleTo: Float = 1.05f): Modifier {
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val accent = LocalAccent.current
    val active = hovered || focused
    val s by animateFloatAsState(
        when { pressed -> 0.97f; active -> scaleTo; else -> 1f },
        spring(dampingRatio = 0.82f, stiffness = 450f), label = "lift"
    )
    val ring by animateFloatAsState(if (active) 1f else 0f, tween(150), label = "ring")
    return this
        .graphicsLayer { scaleX = s; scaleY = s }
        .border(2.dp, accent.copy(alpha = ring), shape)
}

@Composable
fun PosterCard(m: Media, onClick: () -> Unit, modifier: Modifier = Modifier, width: Dp? = 132.dp) {
    val interaction = remember { MutableInteractionSource() }
    val density = LocalDensity.current
    val w = with(density) { (width ?: 160.dp).roundToPx() }
    Column(modifier.then(if (width != null) Modifier.width(width) else Modifier)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(2f / 3f)
                .lift(interaction, CardShape)
                .clip(CardShape)
                .background(Obsidian.Card)
                .hoverable(interaction)
                .clickable(interaction, indication = null, onClick = onClick)
        ) {
            if (m.posterUrl != null) {
                Img(m.posterUrl, Modifier.fillMaxSize(), w, w * 3 / 2)
            } else {
                Text(m.title, style = Txt.CardTitle, modifier = Modifier.align(Alignment.Center).padding(10.dp), maxLines = 4)
            }
            if (m.rating > 0) {
                Text(
                    "★ " + ratingText(m.rating), style = Txt.Meta.copy(color = Obsidian.Text),
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
                        .background(Color(0xB3000000), PillShape).padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(m.title, style = Txt.CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (m.year.isNotEmpty()) Text(m.year, style = Txt.Meta.copy(color = Obsidian.Dim), maxLines = 1)
    }
}

@Composable
fun ContinueCard(p: WatchProgress, onClick: () -> Unit, onRemove: (() -> Unit)?, width: Dp = 248.dp) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val accent = LocalAccent.current
    val density = LocalDensity.current
    val wPx = with(density) { width.roundToPx() }
    Column(Modifier.width(width)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                .lift(interaction, CardShape, 1.04f)
                .clip(CardShape)
                .background(Obsidian.Card)
                .hoverable(interaction)
                .clickable(interaction, indication = null, onClick = onClick)
        ) {
            val url = p.backdropPath?.let { "https://image.tmdb.org/t/p/w780$it" }
            Img(url, Modifier.fillMaxSize(), wPx, wPx * 9 / 16)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Color(0xD9000000))))
            Text(
                p.label() + " · " + p.remainingText(), style = Txt.Meta.copy(color = Obsidian.Text),
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 12.dp)
            )
            val f = p.fraction()
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.18f)))
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(f).height(3.dp).background(accent))
            if (onRemove != null && hovered) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(6.dp).size(28.dp).clip(CircleShape)
                        .background(Color(0xB3000000)).clickable(onClick = onRemove),
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Filled.Close, "Entfernen", tint = Obsidian.Text, modifier = Modifier.size(16.dp)) }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(p.title, style = Txt.CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun <T> MediaRowView(
    title: String,
    items: List<T>,
    key: (T) -> Any,
    contentPadding: PaddingValues,
    state: LazyListState = rememberLazyListState(),
    item: @Composable (T) -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth().hoverable(interaction)) {
        Text(title, style = Txt.Section, modifier = Modifier.padding(contentPadding).padding(bottom = 10.dp))
        Box {
            LazyRow(
                state = state,
                contentPadding = PaddingValues(
                    start = contentPadding.calculateLeftPadding(androidx.compose.ui.unit.LayoutDirection.Ltr),
                    end = contentPadding.calculateRightPadding(androidx.compose.ui.unit.LayoutDirection.Ltr)
                ),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(items, key = key, contentType = { "card" }) { item(it) }
            }
            // Desktop affordance: paging arrows appear on hover.
            if (hovered && LocalHost.current.kind == HostKind.DESKTOP) {
                if (state.canScrollBackward) RowArrow(Icons.AutoMirrored.Filled.KeyboardArrowLeft, Alignment.CenterStart) {
                    scope.launch { state.animateScrollBy(-state.layoutInfo.viewportSize.width * 0.8f) }
                }
                if (state.canScrollForward) RowArrow(Icons.AutoMirrored.Filled.KeyboardArrowRight, Alignment.CenterEnd) {
                    scope.launch { state.animateScrollBy(state.layoutInfo.viewportSize.width * 0.8f) }
                }
            }
        }
    }
}

@Composable
private fun BoxScope.RowArrow(icon: ImageVector, align: Alignment, onClick: () -> Unit) {
    Box(
        Modifier.align(align).padding(horizontal = 8.dp).size(44.dp).clip(CircleShape)
            .glass(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, null, tint = Obsidian.Text) }
}

enum class PillKind { PRIMARY, GLASS }

@Composable
fun Pill(
    text: String?,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    kind: PillKind = PillKind.GLASS,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val interaction = remember { MutableInteractionSource() }
    val accent = LocalAccent.current
    val fill = if (kind == PillKind.PRIMARY) accent else Obsidian.GlassHi
    Row(
        modifier
            .lift(interaction, PillShape, 1.04f)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .clip(PillShape)
            .background(fill, PillShape)
            .then(if (kind == PillKind.GLASS) Modifier.border(1.dp, Obsidian.Border, PillShape) else Modifier)
            .hoverable(interaction)
            .clickable(interaction, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = if (text == null) 12.dp else 20.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (icon != null) Icon(icon, text, tint = Color.White, modifier = Modifier.size(20.dp))
        if (text != null) Text(text, style = Txt.Button.copy(color = Color.White), maxLines = 1)
    }
}

@Composable
fun Badge(text: String, accent: Boolean = false) {
    Text(
        text, style = Txt.Meta.copy(color = if (accent) Color.White else Obsidian.Text), maxLines = 1,
        modifier = Modifier
            .background(if (accent) LocalAccent.current else Color.White.copy(alpha = 0.10f), PillShape)
            .border(1.dp, Obsidian.Border, PillShape)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    )
}

@Composable
fun rememberPulse(): Float {
    val t = rememberInfiniteTransition(label = "pulse")
    val a by t.animateFloat(0.35f, 0.75f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "a")
    return a
}

fun Modifier.skeleton(alpha: () -> Float, shape: Shape = CardShape): Modifier =
    clip(shape).drawWithContent { drawRect(Obsidian.CardHi.copy(alpha = alpha())) }

@Composable
fun SkeletonRow(padding: PaddingValues, cardWidth: Dp = 132.dp) {
    val a = rememberPulse()
    Column(Modifier.padding(padding)) {
        Box(Modifier.width(160.dp).height(18.dp).skeleton({ a }, PillShape))
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(8) { Box(Modifier.width(cardWidth).aspectRatio(2f / 3f).skeleton({ a })) }
        }
    }
}

@Composable
fun CenterMessage(text: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(text, style = Txt.Body.copy(color = Obsidian.Sub))
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            Pill(actionLabel, onAction, kind = PillKind.PRIMARY)
        }
    }
}

/** Full-bleed scrims so text over backdrops stays legible (explicit gradient ranges, no banding). */
fun Modifier.backdropScrims(): Modifier = drawWithContent {
    drawContent()
    val w = size.width
    val h = size.height
    drawRect(
        Brush.horizontalGradient(0f to Obsidian.Bg.copy(alpha = 0.92f), 0.55f to Obsidian.Bg.copy(alpha = 0.55f), 1f to Color.Transparent, startX = 0f, endX = w * 0.75f),
        size = androidx.compose.ui.geometry.Size(w * 0.75f, h)
    )
    drawRect(
        Brush.verticalGradient(0f to Color.Transparent, 0.6f to Obsidian.Bg.copy(alpha = 0.8f), 1f to Obsidian.Bg, startY = h * 0.45f, endY = h),
        topLeft = Offset(0f, h * 0.45f), size = androidx.compose.ui.geometry.Size(w, h * 0.55f)
    )
    drawRect(
        Brush.verticalGradient(listOf(Obsidian.Bg.copy(alpha = 0.65f), Color.Transparent), startY = 0f, endY = h * 0.22f),
        size = androidx.compose.ui.geometry.Size(w, h * 0.22f)
    )
}
