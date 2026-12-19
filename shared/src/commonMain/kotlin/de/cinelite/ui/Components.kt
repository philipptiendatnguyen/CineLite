@file:OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)

package de.cinelite.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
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
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import de.cinelite.core.Media
import de.cinelite.core.PartyState
import de.cinelite.core.PersonRef
import de.cinelite.core.WatchProgress
import de.cinelite.core.fraction
import de.cinelite.core.label
import de.cinelite.core.ratingText
import de.cinelite.core.remainingText
import de.cinelite.core.toMedia
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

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
    val Bookmark = icon("Bookmark", "M17 3H7c-1.1 0-2 .9-2 2v16l7-3 7 3V5c0-1.1-.9-2-2-2z")
}

@Composable
fun Img(url: String?, modifier: Modifier, widthPx: Int, heightPx: Int, crossfade: Int = 150, description: String? = null) {
    val ctx = LocalPlatformContext.current
    // A fade per poster would keep the whole screen redrawing while rows scroll in.
    val fade = if (LocalUi.current.tv) 0 else crossfade
    val req = remember(url, widthPx, heightPx) {
        ImageRequest.Builder(ctx).data(url).size(widthPx, heightPx).precision(Precision.INEXACT).crossfade(fade).build()
    }
    AsyncImage(model = req, contentDescription = description, contentScale = ContentScale.Crop, modifier = modifier)
}

/**
 * Hover, press and focus share one answer: a slight scale and a thin ivory frame, [gap] outside the shape. It
 * all happens while drawing, so moving through a row recomposes nothing and adds no layer.
 */
fun Modifier.lift(interaction: InteractionSource, shape: Shape, scaleTo: Float = Tokens.Motion.SCALE, gap: Dp = 0.dp): Modifier =
    this then LiftElement(interaction, shape, scaleTo, gap)

private data class LiftElement(val source: InteractionSource, val shape: Shape, val scaleTo: Float, val gap: Dp) : ModifierNodeElement<LiftNode>() {
    override fun create() = LiftNode(source, shape, scaleTo, gap)
    override fun update(node: LiftNode) = node.change(source, shape, scaleTo, gap)
    override fun InspectorInfo.inspectableProperties() { name = "lift" }
}

private class LiftNode(private var source: InteractionSource, private var shape: Shape, private var scaleTo: Float, private var gap: Dp) : Modifier.Node(), DrawModifierNode {
    private val scale = Animatable(1f)
    private val ring = Animatable(0f)
    private var job: Job? = null
    private var outline: Outline? = null
    private var outlineFor = Size.Unspecified

    override fun onAttach() = listen()

    fun change(s: InteractionSource, sh: Shape, to: Float, g: Dp) {
        val moved = s != source
        source = s; shape = sh; scaleTo = to; gap = g
        outline = null
        if (moved) listen()
        invalidateDraw()
    }

    private fun listen() {
        job?.cancel()
        job = coroutineScope.launch {
            var focus = 0; var hover = 0; var press = 0
            scale.snapTo(1f); ring.snapTo(0f)
            source.interactions.collect { i ->
                when (i) {
                    is FocusInteraction.Focus -> focus++
                    is FocusInteraction.Unfocus -> focus--
                    is HoverInteraction.Enter -> hover++
                    is HoverInteraction.Exit -> hover--
                    is PressInteraction.Press -> press++
                    is PressInteraction.Release, is PressInteraction.Cancel -> press--
                }
                launch { scale.animateTo(if (press > 0) 0.98f else if (focus > 0 || hover > 0) scaleTo else 1f, Tokens.Motion.focus) }
                launch { ring.animateTo(if (focus > 0) 1f else if (hover > 0) 0.4f else 0f, tween(110)) }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val s = scale.value
        if (s == 1f) drawContent() else scale(s) { this@draw.drawContent() }
        val a = ring.value
        if (a < 0.01f) return
        val w = Tokens.Motion.frame.toPx()
        val o = gap.toPx() + w / 2
        val shown = outline?.takeIf { outlineFor == size }
            ?: shape.createOutline(Size(size.width + 2 * o, size.height + 2 * o), layoutDirection, this).also { outline = it; outlineFor = size }
        scale(s) { translate(-o, -o) { drawOutline(shown, Obsidian.Text, alpha = a, style = Stroke(w)) } }
    }
}

/** Clickable surface with [lift]; remembers its place in the surrounding row for the way back. */
@Composable
fun Tile(
    onClick: () -> Unit, modifier: Modifier = Modifier, shape: Shape = CardShape, fill: Color = Obsidian.Card,
    scaleTo: Float = Tokens.Motion.SCALE, content: @Composable BoxScope.() -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val group = LocalFocusGroup.current
    Box(
        modifier.lift(interaction, shape, scaleTo).clip(shape).background(fill).hoverable(interaction)
            .clickable(interaction, indication = null) { group?.rememberCard(); onClick() },
        content = content
    )
}

private val BottomShade = Brush.verticalGradient(0.4f to Color.Transparent, 1f to Obsidian.Bg.copy(alpha = 0.94f))

/** Small note in the top right corner of a card; only for something the title does not say. */
@Composable
fun BoxScope.Badge(text: String) = Text(
    text, style = Txt.Meta, color = Obsidian.Text, maxLines = 1,
    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).background(Obsidian.Bg.copy(alpha = 0.8f), RoundedCornerShape(4.dp)).padding(horizontal = 7.dp, vertical = 2.dp)
)

/** Heading of a row or a group, with the way to everything in it at the right. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, onAll: (() -> Unit)? = null) =
    Row(modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(text.uppercase(), style = Txt.Eyebrow, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (onAll != null) Text("Alle ansehen →", style = Txt.Meta, maxLines = 1, modifier = Modifier.clip(PillShape).clickable(role = Role.Button, onClick = onAll).padding(horizontal = 8.dp, vertical = 6.dp))
    }

@Composable
fun PosterCard(m: Media, onClick: () -> Unit, modifier: Modifier = Modifier, width: Dp? = LocalUi.current.card, rank: Int? = null, note: String? = null) {
    val w = with(LocalDensity.current) { (width ?: 160.dp).roundToPx() }
    if (rank != null && width != null) {
        // Ranked rail: the number stands beside the poster and is partly covered by it, like a printed chart.
        Box(modifier.width(width * 1.62f)) {
            Text(
                "$rank", maxLines = 1, softWrap = false,
                style = Tokens.text((width.value * 1.2f).toInt(), FontWeight.Normal, Color(0xFF6B5F50), leading = 1f, family = SerifFont),
                modifier = Modifier.align(Alignment.BottomStart)
            )
            PosterCard(m, onClick, Modifier.align(Alignment.CenterEnd), width, note = note)
        }
        return
    }
    Column(modifier.then(if (width != null) Modifier.width(width) else Modifier)) {
        Tile(onClick, Modifier.fillMaxWidth().aspectRatio(2f / 3f)) {
            if (m.posterUrl != null) Img(m.posterUrl, Modifier.fillMaxSize(), w, w * 3 / 2, description = m.title)
            else Text(m.title, style = Txt.CardTitle, textAlign = TextAlign.Center, modifier = Modifier.align(Alignment.Center).padding(10.dp), maxLines = 4)
            if (m.key in LocalFresh.current) Badge("Neue Folge")
        }
        Spacer(Modifier.height(Tokens.Space.s))
        Text(m.title, style = Txt.CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            note ?: listOfNotNull(m.year.ifEmpty { null }, if (m.rating > 0) ratingText(m.rating) else null).joinToString("  ·  "),
            style = Txt.Meta, color = Obsidian.Dim, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

/** 16:9 card with one caption line and a thin progress line; used for "Weiterschauen" and new episodes. */
@Composable
fun WideCard(
    title: String, right: String, backdrop: String?, fraction: Float?, onClick: () -> Unit, onRemove: (() -> Unit)? = null,
    width: Dp = LocalUi.current.run { if (compact) 220.dp else if (tv) 206.dp else 264.dp }
) {
    val px = with(LocalDensity.current) { width.roundToPx() }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(Modifier.hoverable(interaction).width(width)) {
        Tile(onClick, Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            Img(backdrop, Modifier.fillMaxSize(), px, px * 9 / 16, description = title)
            Box(Modifier.fillMaxSize().background(BottomShade))
            Row(
                Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom
            ) {
                Text(title, style = Txt.Meta, color = Obsidian.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(right, style = Txt.Meta, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = width * 0.4f))
            }
            if (fraction != null) ProgressBar(fraction, Modifier.align(Alignment.BottomStart).fillMaxWidth())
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
fun ContinueCard(p: WatchProgress, onClick: () -> Unit, onRemove: (() -> Unit)?) = WideCard(
    p.title + if (p.type == "tv") " · " + p.label() else "", p.remainingText(), p.toMedia().backdropUrl, p.fraction(), onClick, onRemove
)

@Composable
fun PersonCard(p: PersonRef, onClick: () -> Unit) {
    val size = if (LocalUi.current.compact) 84.dp else 104.dp
    val px = with(LocalDensity.current) { size.roundToPx() }
    Column(Modifier.width(size), horizontalAlignment = Alignment.CenterHorizontally) {
        Tile(onClick, Modifier.size(size), CircleShape) {
            if (p.photoUrl != null) Img(p.photoUrl, Modifier.fillMaxSize(), px, px, description = p.name)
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
        Box {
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
private fun BoxScope.RowArrow(icon: ImageVector, label: String, align: Alignment, onClick: () -> Unit) {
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
            .heightIn(min = if (LocalUi.current.tv) 36.dp else 42.dp).padding(horizontal = if (text == null) 12.dp else 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (icon != null) Icon(icon, if (text == null) label else null, tint = fg, modifier = Modifier.size(18.dp))
        if (text != null) Text(text, style = Txt.Button, color = fg, maxLines = 1)
    }
}

/** Fill of quiet controls; translucent, so they sit on a picture as well as on the canvas. */
private val Quiet = Obsidian.Card.copy(alpha = 0.72f)

/** One option out of several; the chosen one has a gold edge. */
@Composable
fun Choice(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Text(
        label, style = Txt.Meta, color = if (selected) Obsidian.Text else Obsidian.Sub, maxLines = 1,
        modifier = modifier.lift(interaction, PillShape, gap = 2.dp).clip(PillShape).background(Quiet)
            .border(1.dp, if (selected) LocalAccent.current else Obsidian.Border, PillShape)
            .hoverable(interaction).selectable(selected, interaction, indication = null, onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp)
    )
}

/** Wraps where there is room; on a phone it is one line to swipe, so the posters stay in view. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun ChipRow(content: @Composable () -> Unit) {
    val gap = Arrangement.spacedBy(8.dp)
    if (LocalUi.current.compact) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = gap) { content() }
    else FlowRow(horizontalArrangement = gap, verticalArrangement = gap, itemVerticalAlignment = Alignment.CenterVertically) { content() }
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
        modifier.fillMaxWidth().clip(CardShape).background(if (focused) Obsidian.CardHi else if (hovered) Obsidian.Card else Color.Transparent)
            .then(if (focused) Modifier.border(Tokens.Motion.frame, Obsidian.Text, CardShape) else Modifier)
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

/** Centred dialog on a solid panel. */
@Composable
fun Sheet(onDismiss: () -> Unit, width: Dp = 480.dp, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.padding(20.dp).widthIn(max = width).fillMaxWidth().background(Obsidian.Card, PanelShape).border(1.dp, Obsidian.Border, PanelShape).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp), content = content
        )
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

@Composable
fun rememberPulse(): State<Float> = rememberInfiniteTransition(label = "pulse")
    .animateFloat(0.35f, 0.75f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "alpha")

fun Modifier.skeleton(pulse: State<Float>, shape: Shape = CardShape): Modifier = clip(shape).drawBehind { drawRect(Obsidian.CardHi, alpha = pulse.value) }

@Composable
fun SkeletonRow() {
    val pulse = rememberPulse()
    val ui = LocalUi.current
    Column(Modifier.padding(horizontal = ui.side)) {
        Box(Modifier.width(160.dp).height(18.dp).skeleton(pulse))
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { repeat(7) { Box(Modifier.width(ui.card).aspectRatio(2f / 3f).skeleton(pulse)) } }
    }
}

@Composable
fun Loading(modifier: Modifier = Modifier) {
    val pulse = rememberPulse()
    Box(modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { Box(Modifier.width(120.dp).height(3.dp).skeleton(pulse, PillShape)) }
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
