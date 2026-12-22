package de.cinelite.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The one focus frame of a window. The focused control only says where it is; the frame lies in a layer of its own
 * above the page and glides over to it, so the page below is neither measured nor painted again.
 */
@Stable
class FocusRing internal constructor(private val scope: CoroutineScope) {
    private var target by mutableStateOf<LiftNode?>(null)
    /** Changes whenever the focused control moves, for example while a row scrolls. */
    private var moves by mutableIntStateOf(0)
    private var way by mutableFloatStateOf(1f)
    private val alpha = Animatable(0f)
    private var job: Job? = null
    private var from: Frame? = null
    private var last: Frame? = null
    internal var layer: LayoutCoordinates? = null

    internal class Frame(val box: Rect, val radius: Float)

    internal fun take(n: LiftNode) {
        from = last.takeIf { alpha.value > 0f }
        target = n
        way = 0f
        job?.cancel()
        job = scope.launch {
            launch { alpha.animateTo(1f, Tokens.Motion.fade) }
            animate(0f, 1f, animationSpec = Tokens.Motion.focus) { v, _ -> way = v }
        }
    }

    /** Focus mostly moves on within the same key press; only a frame that stays without a home fades away. */
    internal fun leave(n: LiftNode) {
        scope.launch {
            withFrameNanos { }
            if (target === n) { target = null; alpha.animateTo(0f, Tokens.Motion.fade) }
        }
    }

    internal fun follow() { moves++ }

    internal fun DrawScope.paint() {
        moves
        val goal = layer?.let { target?.frame(it, this) } ?: last ?: return
        val start = from
        val shown = if (start == null || way >= 1f) goal else Frame(lerp(start.box, goal.box, way), start.radius + (goal.radius - start.radius) * way)
        last = shown
        drawRoundRect(Obsidian.Text, shown.box.topLeft, shown.box.size, CornerRadius(shown.radius), Stroke(Tokens.Motion.frame.toPx()), alpha.value)
    }
}

/** null: no [RingHost] in this window, then every control draws its own frame. */
val LocalFocusRing = staticCompositionLocalOf<FocusRing?> { null }

/** Every window with focusable content needs one: the app, the player and each dialog. A dialog is no part of the page it was opened from. */
@Composable
fun RingHost(content: @Composable BoxScope.() -> Unit) {
    val scope = rememberCoroutineScope()
    val ring = remember { FocusRing(scope) }
    Box {
        CompositionLocalProvider(LocalFocusRing provides ring, LocalPageFocus provides null) { content() }
        Spacer(Modifier.matchParentSize().graphicsLayer { }.onPlaced { ring.layer = it }.drawBehind { with(ring) { paint() } })
    }
}

/**
 * Hover, press and focus share one answer: a slight scale and the light frame, [gap] outside the shape. It all
 * happens while drawing, so moving through a row recomposes nothing and adds no layer.
 */
fun Modifier.lift(interaction: InteractionSource, shape: Shape, scaleTo: Float = Tokens.Motion.SCALE, gap: Dp = 0.dp): Modifier =
    this then LiftElement(interaction, shape, scaleTo, gap)

private data class LiftElement(val source: InteractionSource, val shape: Shape, val scaleTo: Float, val gap: Dp) : ModifierNodeElement<LiftNode>() {
    override fun create() = LiftNode(source, shape, scaleTo, gap)
    override fun update(node: LiftNode) = node.change(source, shape, scaleTo, gap)
    override fun InspectorInfo.inspectableProperties() { name = "lift" }
}

internal class LiftNode(private var source: InteractionSource, private var shape: Shape, private var scaleTo: Float, private var gap: Dp) :
    Modifier.Node(), DrawModifierNode, FocusEventModifierNode, GlobalPositionAwareModifierNode, CompositionLocalConsumerModifierNode {
    private val scale = Animatable(1f)
    /** The control's own frame: faint under the mouse. */
    private val edge = Animatable(0f)
    private var focused = false
    private var ring: FocusRing? = null
    private var hover = 0
    private var press = 0
    private var place: LayoutCoordinates? = null
    private var job: Job? = null

    override fun onAttach() = listen()

    override fun onDetach() {
        if (focused) ring?.leave(this)
        focused = false
        place = null
    }

    fun change(s: InteractionSource, sh: Shape, to: Float, g: Dp) {
        val moved = s != source
        source = s; shape = sh; scaleTo = to; gap = g
        if (moved) listen()
        invalidateDraw()
    }

    private fun listen() {
        job?.cancel()
        hover = 0; press = 0
        job = coroutineScope.launch {
            source.interactions.collect { i ->
                when (i) {
                    is HoverInteraction.Enter -> hover++
                    is HoverInteraction.Exit -> hover--
                    is PressInteraction.Press -> press++
                    is PressInteraction.Release, is PressInteraction.Cancel -> press--
                }
                settle()
            }
        }
        settle()
    }

    override fun onFocusEvent(focusState: FocusState) {
        if (focusState.isFocused == focused) return
        focused = focusState.isFocused
        // Every focusable control comes through here, so the page always knows which row the focus is in, if any.
        if (focused) currentValueOf(LocalPageFocus)?.group = currentValueOf(LocalFocusGroup)
        if (focused) ring = currentValueOf(LocalFocusRing)?.also { it.take(this) } else ring?.leave(this)
        settle()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        place = coordinates
        if (focused) ring?.follow()
    }

    private fun settle() {
        val size = if (press > 0) 0.98f else if (focused || hover > 0) scaleTo else 1f
        val frame = if (focused && ring == null) 1f else if (hover > 0 && !focused) 0.4f else 0f
        if (size != scale.targetValue) coroutineScope.launch { scale.animateTo(size, Tokens.Motion.focus) }
        if (frame != edge.targetValue) coroutineScope.launch { edge.animateTo(frame, Tokens.Motion.focus) }
    }

    private fun radius(size: Size, d: DrawScope): Float =
        (shape.createOutline(size, d.layoutDirection, d) as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: 0f

    /** Where the shared frame belongs in the coordinates of [on]; null while this control is off screen or in another window. */
    fun frame(on: LayoutCoordinates, d: DrawScope): FocusRing.Frame? {
        val c = place?.takeIf { it.isAttached && on.isAttached && it.findRootCoordinates() == on.findRootCoordinates() } ?: return null
        val s = scale.value
        val o = with(d) { gap.toPx() + Tokens.Motion.frame.toPx() / 2 }
        val at = on.localPositionOf(c, Offset.Zero)
        val size = Size(c.size.width.toFloat(), c.size.height.toFloat())
        val box = Rect(at, size)
        return FocusRing.Frame(
            Rect(box.left - size.width * (s - 1) / 2 - o, box.top - size.height * (s - 1) / 2 - o, box.right + size.width * (s - 1) / 2 + o, box.bottom + size.height * (s - 1) / 2 + o),
            radius(size, d) * s + o
        )
    }

    override fun ContentDrawScope.draw() {
        val s = scale.value
        if (s == 1f) drawContent() else scale(s) { this@draw.drawContent() }
        val a = edge.value
        if (a < 0.01f) return
        val w = Tokens.Motion.frame.toPx()
        val o = gap.toPx() + w / 2
        scale(s) { drawRoundRect(Obsidian.Text, Offset(-o, -o), Size(size.width + 2 * o, size.height + 2 * o), CornerRadius(radius(size, this) + o), Stroke(w), a) }
    }
}
