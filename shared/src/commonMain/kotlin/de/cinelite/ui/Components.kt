@file:OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)

package de.cinelite.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import de.cinelite.core.Media
import de.cinelite.core.PartyState
import de.cinelite.core.PersonRef
import de.cinelite.core.WatchProgress
import de.cinelite.core.fraction
import de.cinelite.core.label
import de.cinelite.core.minutesLeft
import de.cinelite.core.ratingText

import de.cinelite.core.toMedia
import kotlinx.coroutines.launch
import de.cinelite.core.Badge as News

/** Media keys with an unseen new episode. */
val LocalFresh = staticCompositionLocalOf { emptySet<String>() }

/** Icons missing from material-icons-core (Material Symbols paths, 24 dp grid). */
object Glyphs {
    private fun icon(name: String, d: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(addPathNodes(d), fill = SolidColor(Color.White)).build()

    val Pause = icon("Pause", "M6 19h4V5H6v14zm8-14v14h4V5h-4z")
    val SkipNext = icon("SkipNext", "M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z")
    val Forward = icon("Forward", "M4 18l8.5-6L4 6v12zm9-12v12l8.5-6L13 6z")
    val Rewind = icon("Rewind", "M11 18V6l-8.5 6 8.5 6zm.5-6l8.5 6V6l-8.5 6z")
    val Movie = icon("Movie", "M18 4l2 4h-3l-2-4h-2l2 4h-3l-2-4H8l2 4H7L5 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V4h-4z")
    val Tv = icon("Tv", "M21 3H3c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h5v2h8v-2h5c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2zm0 14H3V5h18v12z")
    val Grid = icon("Grid", "M4 11h5V5H4v6zm0 7h5v-6H4v6zm6 0h5v-6h-5v6zm6 0h5v-6h-5v6zm-6-7h5V5h-5v6zm6-6v6h5V5h-5z")
    val Mic = icon("Mic", "M12 14c1.7 0 3-1.3 3-3V5c0-1.7-1.3-3-3-3S9 3.3 9 5v6c0 1.7 1.3 3 3 3zm5-3c0 2.8-2.2 5-5 5s-5-2.2-5-5H5c0 3.5 2.6 6.4 6 6.9V21h2v-3.1c3.4-.5 6-3.4 6-6.9h-2z")

    /** Signs for the studio tiles, drawn for this app. */
    private val brands = mapOf(
        "b-disney" to icon("Arch", "M2 17a10 10 0 0 1 20 0h-2.2a7.8 7.8 0 0 0-15.6 0zM12 10.5l1.5 3.1 3.4.5-2.4 2.4.5 3.4-3-1.6-3 1.6.5-3.4-2.4-2.4 3.4-.5z"),
        "b-pixar" to icon("Lamp", "M5 19h11v2H5zM9.6 19v-6.2L6.2 9.2l1.5-1.4 3.9 4.1V19zM8.4 3.2l8.6 1.5 2.6 6.1-3.3 1.9-8.9-5.4z"),
        "b-marvel" to icon("Shield", "M12 2l8 3v6.2c0 5-3.4 8.8-8 10.8-4.6-2-8-5.8-8-10.8V5zM12 6.5l-1.5 3.2-3.5.5 2.5 2.4-.6 3.5 3.1-1.7 3.1 1.7-.6-3.5 2.5-2.4-3.5-.5z"),
        "b-lucas" to icon("Spark", "M12 1.5l2.2 8.3 8.3 2.2-8.3 2.2L12 22.5l-2.2-8.3L1.5 12l8.3-2.2z"),
        "b-hbo" to icon("Ring", "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zm0 3.2a5.8 5.8 0 1 1 0 11.6 5.8 5.8 0 0 1 0-11.6zM12 10a2 2 0 1 0 0 4 2 2 0 0 0 0-4z"),
        "b-a24" to Movie, "appletv" to Tv,
        "b-anime" to icon("Blossom", "M12 2.2a3.2 3.2 0 1 1 0 6.4 3.2 3.2 0 0 1 0-6.4zM18.6 7a3.2 3.2 0 1 1 0 6.4 3.2 3.2 0 0 1 0-6.4zM16 14.8a3.2 3.2 0 1 1 0 6.4 3.2 3.2 0 0 1 0-6.4zM8 14.8a3.2 3.2 0 1 1 0 6.4 3.2 3.2 0 0 1 0-6.4zM5.4 7a3.2 3.2 0 1 1 0 6.4 3.2 3.2 0 0 1 0-6.4z")
    )
    fun brand(id: String): ImageVector = brands[id] ?: Movie
}

/** A plain card in the shape of the picture that is on its way, or that does not exist. */
private class Blank(private val color: Color, private val corner: Float) : Painter() {
    private var alpha = 1f
    override val intrinsicSize get() = Size.Unspecified
    override fun applyAlpha(alpha: Float): Boolean { this.alpha = alpha; return true }
    override fun DrawScope.onDraw() = drawRoundRect(color, cornerRadius = CornerRadius(corner), alpha = alpha)
}

/** [width] x [height]: its place on the page. It comes with round corners; nothing around it has to clip it or lie behind it. */
@Composable
fun Img(url: String?, modifier: Modifier, width: Dp, height: Dp, crossfade: Int = 200, description: String? = null, corner: Dp = Tokens.Radius.corner, shade: Boolean = false) {
    val ctx = LocalPlatformContext.current
    val density = LocalDensity.current
    val p = Obsidian
    val blank = remember(p, density, corner) { Blank(p.Card, with(density) { corner.toPx() }) }
    val req = remember(url, p, density, width, height, corner) { density.cardRequest(ctx, url, width, height, corner, shade, crossfade) }
    AsyncImage(req, description, modifier, placeholder = blank, error = blank, contentScale = ContentScale.FillBounds, clipToBounds = false)
}

/**
 * Clickable surface with [lift]; remembers its place in the surrounding row for the way back. [onLong] answers a
 * long press, a held OK key and the right mouse button. It does not clip its content.
 */
@Composable
fun Tile(
    onClick: () -> Unit, modifier: Modifier = Modifier, shape: Shape = CardShape, fill: Color = Obsidian.Card,
    scaleTo: Float = LocalQuality.current.scale, onLong: (() -> Unit)? = null, content: @Composable BoxScope.() -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val group = LocalFocusGroup.current
    val long = onLong?.let { { group?.rememberCard(); it() } }
    Box(
        modifier.lift(interaction, shape, scaleTo).background(fill, shape).hoverable(interaction).rightClick(long)
            .combinedClickable(interaction, indication = null, onLongClickLabel = if (long != null) "Schnellansicht" else null, onLongClick = long) { group?.rememberCard(); onClick() },
        content = content
    )
}

/** A small target that needs no frame of its own. */
internal fun Modifier.quietClick(label: String, action: () -> Unit): Modifier = clickable(interactionSource = null, indication = null, onClickLabel = label, role = Role.Button, onClick = action)

private fun Modifier.rightClick(action: (() -> Unit)?): Modifier = if (action == null) this else pointerInput(action) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent()
            if (e.type == PointerEventType.Press && e.buttons.isSecondaryPressed) { e.changes.forEach { it.consume() }; action() }
        }
    }
}

/** Small note in the top right corner of a card; only for something the title does not say. [strong]: this one is next. */
@Composable
fun BoxScope.Badge(text: String, strong: Boolean = false) = Text(
    text, style = Txt.Meta, color = if (strong) Obsidian.Bg else Obsidian.Text, maxLines = 1,
    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).background(if (strong) LocalAccent.current else Obsidian.Bg.copy(alpha = 0.8f), RoundedCornerShape(4.dp)).padding(horizontal = 7.dp, vertical = 2.dp)
)

/** Watched. */
@Composable
fun BoxScope.SeenMark() = Icon(
    Icons.Filled.Check, "Gesehen", tint = Obsidian.Bg,
    modifier = Modifier.align(Alignment.TopStart).padding(6.dp).size(20.dp).background(Obsidian.Text, CircleShape).padding(3.dp)
)

/** Heading of a row or a group, with the way to everything in it at the right. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, onAll: (() -> Unit)? = null) =
    Row(modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(text, style = Txt.Section, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).semantics { heading() })
        if (onAll != null) Text("Alle ansehen →", style = Txt.Meta, maxLines = 1, modifier = Modifier.clip(PillShape).clickable(role = Role.Button, onClick = onAll).padding(horizontal = 8.dp, vertical = 6.dp))
    }

@Composable
fun PosterCard(m: Media, onClick: () -> Unit, modifier: Modifier = Modifier, width: Dp? = LocalUi.current.card, rank: Int? = null, note: String? = null, seen: Boolean = false, next: Boolean = false) {
    if (rank != null && width != null) {
        // Ranked rail: the number stands beside the poster and is partly covered by it, like a printed chart.
        Box(modifier.width(width * 1.62f)) {
            // It stands on the lower edge of the poster.
            Text("$rank", style = Txt.rank(width), maxLines = 1, softWrap = false, modifier = Modifier.paddingFromBaseline(top = width * 1.5f))
            PosterCard(m, onClick, Modifier.align(Alignment.CenterEnd), width, note = note)
        }
        return
    }
    val w = width ?: 160.dp
    val over = LocalOverlays.current
    Column(modifier.then(if (width != null) Modifier.width(width) else Modifier)) {
        Tile(onClick, Modifier.fillMaxWidth().aspectRatio(2f / 3f), fill = if (m.posterUrl == null) Obsidian.Card else Color.Transparent, onLong = { over.title = m }) {
            if (m.posterUrl != null) Img(m.posterUrl, Modifier.fillMaxSize(), w, w * 1.5f, description = m.title)
            else Text(m.title, style = Txt.CardTitle, textAlign = TextAlign.Center, modifier = Modifier.align(Alignment.Center).padding(10.dp), maxLines = 4)
            if (seen) SeenMark()
            if (next) Badge("Als Nächstes", strong = true) else if (m.key in LocalFresh.current) Badge(News.EPISODE.label) else if (remember(m.date) { m.isNew() }) Badge(News.NEW.label)
        }
        Spacer(Modifier.height(Tokens.Space.s))
        Text(m.title, style = Txt.CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            note ?: listOfNotNull(m.year.ifEmpty { null }, if (m.rating > 0) ratingText(m.rating) else null).joinToString("  ·  "),
            style = Txt.Meta, color = Obsidian.Dim, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

/** 16:9 card with one caption line, a small [badge] and a thin progress line; used for "Weiterschauen" and new episodes. */
@Composable
fun WideCard(
    m: Media, title: String, right: String, fraction: Float?, onClick: () -> Unit, onRemove: (() -> Unit)? = null, badge: String? = null,
    width: Dp = LocalUi.current.run { if (compact) 220.dp else if (tv) 206.dp else 264.dp }
) {
    val over = LocalOverlays.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(Modifier.hoverable(interaction).width(width)) {
        Tile(onClick, Modifier.fillMaxWidth().aspectRatio(16f / 9f), fill = Color.Transparent, onLong = { over.title = m }) {
            Img(m.backdropUrl, Modifier.fillMaxSize(), width, width * 0.5625f, description = title, shade = true)
            if (badge != null) Badge(badge)
            Row(
                Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom
            ) {
                Text(title, style = Txt.Meta, color = Obsidian.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(right, style = Txt.Meta, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = width * 0.4f))
            }
            if (fraction != null) ProgressBar(fraction, Modifier.align(Alignment.BottomStart).padding(horizontal = Tokens.Radius.corner).fillMaxWidth())
        }
        if (onRemove != null && hovered) Box(
            Modifier.align(Alignment.TopEnd).padding(6.dp).size(30.dp).clip(CircleShape).background(Color(0xB3000000)).clickable(onClick = onRemove),
            contentAlignment = Alignment.Center
        ) { Icon(Icons.Filled.Close, "Entfernen", tint = Obsidian.Text, modifier = Modifier.size(16.dp)) }
    }
}

@Composable
fun ProgressBar(fraction: Float, modifier: Modifier) {
    val accent = LocalAccent.current
    Box(modifier.height(2.dp).drawBehind {
        drawRect(Color(0x33FFFFFF))
        drawRect(accent, size = Size(size.width * fraction, size.height))
    })
}

@Composable
fun ContinueCard(p: WatchProgress, onClick: () -> Unit, onRemove: (() -> Unit)?) =
    WideCard(p.toMedia(), p.title, p.minutesLeft()?.let { "$it Min." } ?: if (p.positionSeconds == 0L) "Nächste Folge" else "Fortsetzen", p.fraction(), onClick, onRemove, badge = p.label().takeIf { p.type == "tv" })

@Composable
fun PersonCard(p: PersonRef, onClick: () -> Unit) {
    val size = if (LocalUi.current.compact) 84.dp else 104.dp
    Column(Modifier.width(size), horizontalAlignment = Alignment.CenterHorizontally) {
        Tile(onClick, Modifier.size(size), CircleShape, fill = if (p.photoUrl == null) Obsidian.Card else Color.Transparent) {
            if (p.photoUrl != null) Img(p.photoUrl, Modifier.fillMaxSize(), size, size, description = p.name, corner = size / 2)
            else Text(p.name.take(1), style = Txt.Title, color = Obsidian.Dim, modifier = Modifier.align(Alignment.Center))
        }
        Spacer(Modifier.height(Tokens.Space.s))
        Text(p.name, style = Txt.CardTitle, maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
        Text(p.character.ifBlank { p.job }, style = Txt.Meta, color = Obsidian.Dim, maxLines = 1, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Horizontal shelf. TV: the focused card stays centred and the row restores its last card. Desktop: paging
 * arrows on hover. [tag] has to be unique on the page. [onAll] is a link above the row, or its last card on TV:
 * a link there would lie in the way of every UP and DOWN.
 */
@Composable
fun <T> MediaRowView(
    title: String?, tag: String, items: List<T>, key: (T) -> Any, state: LazyListState = rememberLazyListState(),
    spacing: Dp = 14.dp, onAll: (() -> Unit)? = null, item: @Composable (Int, T) -> Unit
) {
    val ui = LocalUi.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val scope = rememberCoroutineScope()
    val group = remember(tag) { FocusGroup(tag) }
    if (ui.tv) RestoreFocus(tag, group.requester)
    Column(Modifier.fillMaxWidth().hoverable(interaction)) {
        if (title != null) SectionTitle(title, Modifier.padding(start = ui.side, end = ui.side, bottom = Tokens.Space.xs), onAll.takeIf { !ui.tv })
        Box(if (ui.tv) Modifier.clampSides() else Modifier) {
            val spec = if (ui.tv) CenterPivot else LocalBringIntoViewSpec.current
            CompositionLocalProvider(LocalFocusGroup provides group, LocalBringIntoViewSpec provides spec) {
                LazyRow(
                    state = state, contentPadding = PaddingValues(horizontal = ui.side, vertical = Tokens.Space.s),
                    horizontalArrangement = Arrangement.spacedBy(spacing),
                    modifier = Modifier.fillMaxWidth().then(if (ui.tv) Modifier.focusRequester(group.requester).focusRestorer() else Modifier)
                ) {
                    itemsIndexed(items, key = { _, it -> key(it) }, contentType = { _, _ -> "card" }) { i, it -> item(i, it) }
                    if (ui.tv && onAll != null) item("all", "all") {
                        Tile(onAll, Modifier.width(ui.card).aspectRatio(2f / 3f)) { Text("Alle ansehen →", style = Txt.Meta, modifier = Modifier.align(Alignment.Center)) }
                    }
                }
            }
            if (hovered && LocalHost.current.kind == HostKind.DESKTOP) {
                if (state.canScrollBackward) RowArrow(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Zurückblättern", Alignment.CenterStart) {
                    scope.launch { state.animateScrollBy(-state.layoutInfo.viewportSize.width * 0.8f) }
                }
                if (state.canScrollForward) RowArrow(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Weiterblättern", Alignment.CenterEnd) {
                    scope.launch { state.animateScrollBy(state.layoutInfo.viewportSize.width * 0.8f) }
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.RowArrow(icon: ImageVector, label: String, align: Alignment, onClick: () -> Unit) {
    Box(
        Modifier.align(align).padding(horizontal = 8.dp).size(44.dp).clip(CircleShape).glass(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, label, tint = Obsidian.Text) }
}

enum class PillKind { PRIMARY, GLASS }

/** PRIMARY is ivory with dark text: one per view, for the action people came for. */
@Composable
fun Pill(
    text: String?, onClick: () -> Unit, icon: ImageVector? = null, kind: PillKind = PillKind.GLASS,
    modifier: Modifier = Modifier, enabled: Boolean = true, label: String? = text
) {
    val interaction = remember { MutableInteractionSource() }
    val primary = kind == PillKind.PRIMARY
    val fg = if (primary) Obsidian.Bg else Obsidian.Text
    Row(
        modifier.lift(interaction, PillShape, gap = 3.dp).then(if (enabled) Modifier else Modifier.alpha(0.4f))
            .clip(PillShape).background(if (primary) Obsidian.Text else Quiet)
            .then(if (primary) Modifier else Modifier.border(1.dp, Obsidian.Border, PillShape))
            .hoverable(interaction).clickable(interaction, indication = null, enabled = enabled, onClick = onClick)
            .heightIn(min = if (LocalUi.current.tv) 36.dp else 44.dp).padding(horizontal = if (text == null) 13.dp else 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (icon != null) Icon(icon, if (text == null) label else null, tint = fg, modifier = Modifier.size(18.dp))
        if (text != null) Text(text, style = Txt.Button, color = fg, maxLines = 1)
    }
}

/** Fill of quiet controls; translucent, so they sit on a picture as well as on the canvas. */
private val Quiet get() = Obsidian.Card.copy(alpha = 0.72f)

/** One option out of several; the chosen one has a gold edge. */
@Composable
fun Choice(label: String, selected: Boolean, modifier: Modifier = Modifier, role: Role? = null, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier.lift(interaction, PillShape, gap = 2.dp).clip(PillShape).background(Quiet)
            .border(1.dp, if (selected) LocalAccent.current else Obsidian.Border, PillShape)
            .hoverable(interaction).selectable(selected, interaction, indication = null, role = role, onClick = onClick)
            .heightIn(min = if (LocalUi.current.compact) 44.dp else 34.dp).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) { Text(label, style = Txt.Meta, color = if (selected) Obsidian.Text else Obsidian.Sub, maxLines = 1) }
}

/** Wraps where there is room; on a phone it is one line to swipe from edge to edge, so the posters stay in view. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ChipRow(wrap: Boolean = !LocalUi.current.compact, content: @Composable () -> Unit) {
    val gap = Arrangement.spacedBy(8.dp)
    val side = LocalUi.current.side
    // Full width on TV: UP and DOWN compare rows by their middle, and that of a long row would lie behind the posters.
    if (wrap) FlowRow(if (LocalUi.current.tv) Modifier.fillMaxWidth().clampSides() else Modifier, horizontalArrangement = gap, verticalArrangement = gap, itemVerticalAlignment = Alignment.CenterVertically) { content() }
    else Row(Modifier.bleed(side).fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = side), horizontalArrangement = gap) { content() }
}

/** Takes back the margin of the parent on both sides. */
private fun Modifier.bleed(margin: Dp) = layout { m, c ->
    val by = margin.roundToPx()
    val p = m.measure(c.copy(maxWidth = c.maxWidth + 2 * by))
    layout(p.width - 2 * by, p.height) { p.place(-by, 0) }
}

@Composable
fun Stepper(label: String, value: Int, range: IntRange, step: Int, unit: String, modifier: Modifier = Modifier, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = Txt.Button, maxLines = 1)
        Pill("−", { onChange((value - step).coerceIn(range)) }, label = "$label verringern")
        Text("$value$unit", style = Txt.Button, textAlign = TextAlign.Center, modifier = Modifier.widthIn(min = 52.dp))
        Pill("+", { onChange((value + step).coerceIn(range)) }, modifier = modifier, label = "$label erhöhen")
    }
}

/** Full-width settings line: title, current value, hairline below. */
@Composable
fun SettingRow(title: String, value: String? = null, modifier: Modifier = Modifier, checked: Boolean? = null, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        modifier.fillMaxWidth().lift(interaction, CardShape, scaleTo = 1f).clip(CardShape).background(if (focused) Obsidian.CardHi else if (hovered) Obsidian.Card else Color.Transparent)
            .drawBehind { if (!focused) drawRect(Obsidian.Border, Offset(0f, size.height - 1f), Size(size.width, 1f)) }
            .hoverable(interaction).clickable(interaction, indication = null, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Txt.Button)
            if (value != null) Text(value, style = Txt.Meta, color = Obsidian.Dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        when (checked) {
            true -> Icon(Icons.Filled.Check, "An", tint = LocalAccent.current, modifier = Modifier.size(22.dp))
            false -> Text("Aus", style = Txt.Meta, color = Obsidian.Dim)
            null -> Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Obsidian.Dim, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = Obsidian.Card, unfocusedContainerColor = Obsidian.Card,
    focusedBorderColor = Obsidian.Text, unfocusedBorderColor = Obsidian.Border,
    focusedTextColor = Obsidian.Text, unfocusedTextColor = Obsidian.Text, cursorColor = Obsidian.Text
)

/** Text input. On TV it is a focusable line that opens the keyboard only when asked to. */
@Composable
fun Field(
    value: String, onChange: (String) -> Unit, placeholder: String, secret: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text, modifier: Modifier = Modifier
) {
    val input: @Composable (Modifier) -> Unit = { m ->
        OutlinedTextField(
            value, onChange, m.fillMaxWidth(),
            placeholder = { Text(placeholder, style = Txt.Body, color = Obsidian.Dim, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true, visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboard, autoCorrectEnabled = false),
            shape = CardShape, textStyle = Txt.Body.copy(color = Obsidian.Text), colors = fieldColors()
        )
    }
    if (!LocalUi.current.tv) { input(modifier); return }
    var open by remember { mutableStateOf(false) }
    SettingRow(if (value.isEmpty()) placeholder else if (secret) "•".repeat(value.length.coerceAtMost(24)) else value, modifier = modifier) { open = true }
    if (open) Sheet({ open = false }) {
        Text(placeholder, style = Txt.Section)
        input(Modifier.focusRequester(rememberAutoFocus(true)).remoteLeavesField())
        Pill("Übernehmen", { open = false }, kind = PillKind.PRIMARY)
    }
}

/** Centred dialog on a solid panel. [held]: a long press opened it, so the key is still down. */
@Composable
fun Sheet(onDismiss: () -> Unit, width: Dp = 480.dp, held: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        RingHost {
            Column(
                Modifier.then(if (held) Modifier.ignoreHeldOk() else Modifier).padding(20.dp).widthIn(max = width).fillMaxWidth()
                    .background(Obsidian.Card, PanelShape).border(1.dp, Obsidian.Border, PanelShape).verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp), content = content
            )
        }
    }
}

@Composable
fun ConfirmSheet(title: String, text: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = Sheet(onDismiss) {
    Text(title, style = Txt.Section)
    Text(text, style = Txt.Body)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Pill("Abbrechen", onDismiss, modifier = Modifier.focusRequester(rememberAutoFocus(LocalUi.current.tv)))
        Pill(action, { onConfirm(); onDismiss() }, kind = PillKind.PRIMARY)
    }
}

/** "2024 · 2 h 10 min · 7,8" as plain text. */
@Composable
fun MetaLine(parts: List<String>, modifier: Modifier = Modifier) {
    Text(parts.joinToString("  ·  "), style = Txt.Meta, modifier = modifier, maxLines = 2)
}

private val Tones = listOf(0xFF8C4A43, 0xFF3F6474, 0xFF6C6A3D, 0xFF7A5A36, 0xFF47695A, 0xFF5B5F73, 0xFF86596B, 0xFF4C5A48).map { Color(it) }
val AvatarCount: Int get() = Tones.size

@Composable
fun Avatar(name: String, tone: Int, size: Dp) {
    Box(Modifier.size(size).clip(CircleShape).background(Tones[tone.mod(Tones.size)]), contentAlignment = Alignment.Center) {
        Text(name.trim().take(1).uppercase(), style = Tokens.text((size.value * 0.42f).toInt(), FontWeight.SemiBold, leading = 1f))
    }
}

/** Watch party: one dot per person, filled once they are ready. */
@Composable
fun ReadyDots(s: PartyState, me: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(s.room, style = Txt.Button)
        s.members.forEach { m ->
            Box(
                Modifier.size(if (m.id == me) 12.dp else 9.dp).clip(CircleShape).background(if (m.ready) Obsidian.Text else Color.Transparent)
                    .border(1.5.dp, if (m.ready) Obsidian.Text else Obsidian.Dim, CircleShape)
            )
        }
    }
}

/** Evening dimmer: flat fills only, so it costs one blend. Touches pass through. */
@Composable
fun DimOverlay(dim: Int, warm: Int) {
    if (dim == 0 && warm == 0) return
    Box(Modifier.fillMaxSize().drawBehind {
        if (warm > 0) drawRect(Color(0xFFFF7814), alpha = warm.coerceAtMost(60) / 100f * 0.35f)
        if (dim > 0) drawRect(Color.Black, alpha = dim.coerceAtMost(70) / 100f)
    })
}

/** A row that is still loading: plain colour, nothing moves. */
@Composable
fun SkeletonRow() {
    val ui = LocalUi.current
    Column(Modifier.padding(horizontal = ui.side).clearAndSetSemantics { }) {
        Box(Modifier.width(160.dp).height(18.dp).background(Obsidian.Card, CardShape))
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { repeat(7) { Box(Modifier.width(ui.card).aspectRatio(2f / 3f).background(Obsidian.Card, CardShape)) } }
    }
}

/** A turning arc; only its layer moves. */
@Composable
fun Loading(modifier: Modifier = Modifier) {
    val turn = rememberInfiniteTransition(label = "loading").animateFloat(0f, 360f, infiniteRepeatable(tween(800, easing = LinearEasing)), label = "turn")
    val fade = remember { Animatable(0f) }
    LaunchedEffect(Unit) { fade.animateTo(1f, Tokens.Motion.fade) }
    val accent = LocalAccent.current
    Box(modifier.fillMaxWidth().padding(24.dp).semantics { contentDescription = "Wird geladen" }, contentAlignment = Alignment.Center) {
        Spacer(Modifier.size(28.dp).graphicsLayer { rotationZ = turn.value; alpha = fade.value }.drawBehind {
            drawArc(accent, 0f, 280f, useCenter = false, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
        })
    }
}

@Composable
fun CenterMessage(text: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically)
    ) {
        Text(text, style = Txt.Body, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 520.dp))
        if (actionLabel != null && onAction != null) Pill(actionLabel, onAction, kind = PillKind.PRIMARY, modifier = Modifier.firstFocus())
    }
}
