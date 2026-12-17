@file:OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)

package de.cinelite.tv.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.cinelite.core.ratingText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

object Palette {
    val Bg = Color(0xFF06080D)
    val Glass = Color(0xE6131722)                 // #131722 @ 90 %
    val GlassTop = Color(0xEB1A1F2C)
    val Border = Color.White.copy(alpha = 0.14f)
    val Card = Color(0xFF131722)
    val CardHi = Color(0xFF1D2231)
    val Text = Color(0xFFF7F8FA)
    val Sub = Color(0xFFB9C1D1)
    val Ink = Color(0xFF06080D)
    /** Synced accent preference (Settings → Player); a snapshot state so the UI recomposes on change. */
    val accentState = androidx.compose.runtime.mutableStateOf(Color(0xFFFF3B4E))
    val Accent: Color get() = accentState.value
    val Star = Color(0xFFFFC94D)
    val Selected = Color.White.copy(alpha = 0.14f)
}

/** 10-foot layout grid: >= 28 dp from every edge (overscan-safe on projectors). */
object Safe {
    val H = 48.dp
    val V = 28.dp
    val ContentTop = 100.dp    // below the floating navigation pill
}

object Type {
    val Hero = TextStyle(fontSize = 34.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp, color = Palette.Text)
    val Title = TextStyle(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp, color = Palette.Text)
    val Section = TextStyle(fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp, color = Palette.Text)
    val CardTitle = TextStyle(fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text)
    val Body = TextStyle(fontSize = 16.sp, lineHeight = 23.sp, color = Palette.Sub)
    val Meta = TextStyle(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, color = Palette.Sub)
    val Button = TextStyle(fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
}

val CardShape = RoundedCornerShape(12.dp)
val PillShape = RoundedCornerShape(percent = 50)
val PanelShape = RoundedCornerShape(20.dp)

@Composable
fun CineLiteTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color.White, onPrimary = Palette.Ink,
            background = Palette.Bg, onBackground = Palette.Text,
            surface = Palette.Card, onSurface = Palette.Text,
            surfaceVariant = Palette.CardHi, onSurfaceVariant = Palette.Sub
        ),
        content = content
    )
}

private val GlassBrush = Brush.verticalGradient(listOf(Palette.GlassTop, Palette.Glass))

/** Fake glassmorphism: translucent vertical gradient + 1 dp hairline. No blur/RenderEffect -> no offscreen pass. */
fun Modifier.glass(shape: Shape = PanelShape): Modifier =
    this.background(GlassBrush, shape).border(1.dp, Palette.Border, shape)

/**
 * Remembers which focus group (row / grid / hero) opened Details. On BACK the screen restores
 * D-Pad focus to exactly that card via [FocusRequester.restoreFocusedChild].
 */
object FocusMemory {
    var tag: String? = null
    /** BACK jumped to Home through the nav pill: Home must not pull focus away from the nav. */
    var keepNavFocus = false
}

// ---- Focus engine -------------------------------------------------------------------------

private val FocusSpring = spring<Float>(dampingRatio = 0.82f, stiffness = 450f)

/**
 * Focus progress (0..1) driven by a spring. Written from onFocusChanged, read only inside
 * graphicsLayer / draw lambdas -> a D-Pad move never recomposes a card.
 */
@Stable
class FocusAnim internal constructor(private val scope: CoroutineScope) {
    private val anim = Animatable(0f)
    private var focused = false
    val value: Float get() = anim.value
    fun onFocus(f: Boolean) {
        if (f == focused) return
        focused = f
        scope.launch { anim.animateTo(if (f) 1f else 0f, FocusSpring) }
    }
}

@Composable
fun rememberFocusAnim(): FocusAnim {
    val scope = rememberCoroutineScope()
    return remember(scope) { FocusAnim(scope) }
}

/** GPU-only lift: graphicsLayer scale + a 2 dp ring drawn outside the clip. Zero relayout. */
fun Modifier.focusLift(
    anim: FocusAnim,
    shape: Shape,
    scaleTo: Float = 1.06f,
    ring: Boolean = true,
    alpha: Float = 1f
): Modifier {
    val lifted = this.graphicsLayer {
        val s = 1f + (scaleTo - 1f) * anim.value
        scaleX = s; scaleY = s
        this.alpha = alpha
    }
    if (!ring) return lifted
    return lifted.drawWithCache {
        val sw = 2.dp.toPx()
        val o = 3.dp.toPx() + sw / 2f
        val outline = shape.createOutline(Size(size.width + 2 * o, size.height + 2 * o), layoutDirection, this)
        val stroke = Stroke(sw)
        onDrawWithContent {
            drawContent()
            val a = anim.value.coerceIn(0f, 1f)
            if (a > 0.01f) translate(-o, -o) { drawOutline(outline, Color.White, alpha = a, style = stroke) }
        }
    }
}

/** DPAD_CENTER / ENTER fire on key-up of a press that started here (no ghost clicks after focus moves). */
private fun Modifier.dpadClick(pressed: BooleanArray, onClick: () -> Unit): Modifier = this.onKeyEvent { e ->
    if (e.key != Key.DirectionCenter && e.key != Key.Enter && e.key != Key.NumPadEnter) return@onKeyEvent false
    when (e.type) {
        KeyEventType.KeyDown -> { pressed[0] = true; true }
        KeyEventType.KeyUp -> { if (pressed[0]) { pressed[0] = false; onClick() }; true }
        else -> false
    }
}

@Composable
fun TvFocusSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = CardShape,
    color: Color = Palette.Card,
    anim: FocusAnim = rememberFocusAnim(),
    scaleTo: Float = 1.06f,
    ring: Boolean = true,
    onFocus: ((Boolean) -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val click by rememberUpdatedState(onClick)
    val focusCb by rememberUpdatedState(onFocus)
    val pressed = remember { BooleanArray(1) }
    Box(
        modifier
            .focusLift(anim, shape, scaleTo, ring)
            .onFocusChanged { s ->
                anim.onFocus(s.isFocused)
                if (!s.isFocused) pressed[0] = false
                focusCb?.invoke(s.isFocused)
            }
            .dpadClick(pressed) { click() }
            .focusable()
            .clip(shape)
            .background(color),
        content = content
    )
}

enum class PillStyle { Primary, Glass, Tab }

/**
 * Capsule button. Unfocused: translucent glass; focused: solid white + ink text, spring scale 1.06.
 * Colors are lerped in the draw phase (ColorProducer / drawBehind), never in composition.
 */
@Composable
fun TvPill(
    text: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    style: PillStyle = PillStyle.Glass,
    selected: Boolean = false,
    enabled: Boolean = true,
    onFocus: ((Boolean) -> Unit)? = null
) {
    val anim = rememberFocusAnim()
    val click by rememberUpdatedState(onClick)
    val focusCb by rememberUpdatedState(onFocus)
    val pressed = remember { BooleanArray(1) }
    val base = when {
        style == PillStyle.Tab -> if (selected) Palette.Selected else Color.Transparent
        style == PillStyle.Primary -> Color.White.copy(alpha = 0.22f)
        selected -> Color.White.copy(alpha = 0.24f)
        else -> Palette.Glass
    }
    val hairline = if (style == PillStyle.Glass && !selected) Palette.Border else Color.Transparent
    val fg = if (style == PillStyle.Tab && !selected) Palette.Sub else Palette.Text
    val painter = icon?.let { rememberVectorPainter(it) }
    Row(
        modifier
            .focusLift(anim, PillShape, ring = false, alpha = if (enabled) 1f else 0.45f)
            .onFocusChanged { s ->
                anim.onFocus(s.isFocused)
                if (!s.isFocused) pressed[0] = false
                focusCb?.invoke(s.isFocused)
            }
            .dpadClick(pressed) { if (enabled) click() }
            .focusable()
            .drawBehind {
                val p = anim.value.coerceIn(0f, 1f)
                val r = CornerRadius(size.height / 2f)
                drawRoundRect(lerp(base, Color.White, p), cornerRadius = r)
                if (hairline.alpha > 0f && p < 1f) {
                    drawRoundRect(hairline, cornerRadius = r, alpha = 1f - p, style = Stroke(1.dp.toPx()))
                }
            }
            .padding(horizontal = if (text == null) 12.dp else 22.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (painter != null) {
            Box(Modifier.size(20.dp).drawBehind {
                val c = lerp(fg, Palette.Ink, anim.value.coerceIn(0f, 1f))
                with(painter) { draw(size, colorFilter = ColorFilter.tint(c)) }
            })
        }
        if (text != null) {
            BasicText(
                text, style = Type.Button, maxLines = 1,
                color = { lerp(fg, Palette.Ink, anim.value.coerceIn(0f, 1f)) }
            )
        }
    }
}

@Composable
fun Badge(text: String, modifier: Modifier = Modifier) {
    Text(
        text, style = Type.Meta, maxLines = 1,
        modifier = modifier
            .background(Color.White.copy(alpha = 0.10f), RoundedCornerShape(6.dp))
            .padding(horizontal = 9.dp, vertical = 4.dp)
    )
}

@Composable
fun RatingBadge(rating: Double, modifier: Modifier = Modifier) {
    val label = remember(rating) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = Palette.Star)) { append("★ ") }
            append(ratingText(rating))
        }
    }
    Text(
        label, style = Type.Meta, color = Palette.Text, maxLines = 1,
        modifier = modifier
            .background(Color.White.copy(alpha = 0.10f), RoundedCornerShape(6.dp))
            .padding(horizontal = 9.dp, vertical = 4.dp)
    )
}

// ---- Pivot scrolling ----------------------------------------------------------------------

private val ScrollSpring: AnimationSpec<Float> = spring(dampingRatio = 1f, stiffness = 500f)

/** Keeps the focused child at a fixed pivot: parentFraction of the viewport, childFraction of the child. */
class PivotSpec(
    private val parentFraction: Float,
    private val childFraction: Float,
    private val offsetPx: Float = 0f
) : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float> = ScrollSpring
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        offset - (parentFraction * containerSize - childFraction * size + offsetPx)
}

/** Scrolls only when the focused child would leave a [marginPx] safe band (long detail pages). */
class KeepVisibleSpec(private val marginPx: Float) : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float> = ScrollSpring
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val leading = offset - marginPx
        val trailing = offset + size - (containerSize - marginPx)
        return when {
            size + 2 * marginPx > containerSize -> leading
            leading < 0f -> leading
            trailing > 0f -> trailing
            else -> 0f
        }
    }
}

/** Centered pivot: focused card sits in the middle of its row / grid viewport. */
val CenterPivot = PivotSpec(0.5f, 0.5f)

// ---- Focus helpers ------------------------------------------------------------------------

/** Requests focus as soon as the target is attached (frame-synced retries, no fixed delays). */
suspend fun FocusRequester.requestFocusWhenReady(): Boolean {
    repeat(8) {
        withFrameNanos { }
        if (runCatching { requestFocus() }.isSuccess) return true
    }
    return false
}

@Composable
fun rememberAutoFocus(enabled: Boolean): FocusRequester {
    val fr = remember { FocusRequester() }
    if (enabled) LaunchedEffect(fr) { fr.requestFocusWhenReady() }
    return fr
}

/** Remembers the focused card of [group] and marks [tag] for restoration after Details/Player. */
fun FocusRequester.rememberCard(tag: String) {
    runCatching { saveFocusedChild() }
    FocusMemory.tag = tag
}

/** Returns D-Pad focus to the exact card saved by [rememberCard]; falls back to entering the group. */
@Composable
fun RestoreFocus(tag: String, group: FocusRequester) {
    if (FocusMemory.tag != tag) return
    LaunchedEffect(Unit) {
        var ok = false
        repeat(8) {
            if (!ok) {
                withFrameNanos { }
                ok = runCatching { group.restoreFocusedChild() }.getOrDefault(false)
            }
        }
        if (!ok) runCatching { group.requestFocus() }
        if (FocusMemory.tag == tag) FocusMemory.tag = null
    }
}

// ---- Loading skeletons ---------------------------------------------------------------------

/** Alpha pulse (no shimmer gradient): one float, read only in draw. */
@Composable
fun rememberPulse(): State<Float> = rememberInfiniteTransition(label = "pulse").animateFloat(
    initialValue = 0.35f, targetValue = 0.75f,
    animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
    label = "pulseAlpha"
)

fun Modifier.skeleton(pulse: State<Float>, shape: Shape = CardShape): Modifier =
    this.clip(shape).drawBehind { drawRect(Palette.CardHi, alpha = pulse.value) }

@Composable
fun CenterLoading() {
    val pulse = rememberPulse()
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            "CineLite", style = Type.Title,
            modifier = Modifier.graphicsLayer {
                alpha = pulse.value
                compositingStrategy = CompositingStrategy.ModulateAlpha
            }
        )
    }
}

@Composable
fun CenterError(msg: String, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = Safe.H, vertical = Safe.V),
        verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(msg, style = Type.Body, textAlign = TextAlign.Center)
        val fr = rememberAutoFocus(true)
        TvPill("Erneut versuchen", onRetry, style = PillStyle.Primary, modifier = Modifier.focusRequester(fr))
    }
}

@Composable
fun OnLifecycleResume(block: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val current by rememberUpdatedState(block)
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) current() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
}

// ---- Icons missing from material-icons-core (Material Symbols paths, 24 dp grid) ----------

private fun svgIcon(name: String, d: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes(d), fill = SolidColor(Color.White))
        .build()

object TvIcons {
    val Pause = svgIcon("Pause", "M6 19h4V5H6v14zm8-14v14h4V5h-4z")
    val SkipNext = svgIcon("SkipNext", "M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z")
    val Forward = svgIcon("Forward10", "M4 18l8.5-6L4 6v12zm9-12v12l8.5-6L13 6z")
    val Rewind = svgIcon("Replay10", "M11 18V6l-8.5 6 8.5 6zm.5-6l8.5 6V6l-8.5 6z")
}
