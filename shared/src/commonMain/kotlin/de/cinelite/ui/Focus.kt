@file:OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)

package de.cinelite.ui

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import de.cinelite.core.nowMillis

// Remote-control focus. On touch and desktop none of this is active (LocalUi.tv is false).

object FocusMemory {
    /** The row that takes the focus as soon as the page coming up has it on screen. */
    var tag: String? = null
    /** BACK jumped into the navigation: the page below must not pull the focus away from it. */
    var keepNavFocus = false
}

@Stable
class FocusGroup(val tag: String) {
    val requester = FocusRequester()
    fun rememberCard() { runCatching { requester.saveFocusedChild() } }
}

/** The row every page was left in, by the id of the page. The card in it is remembered by the row itself. */
class FocusLedger {
    private val rows = HashMap<String, String>()
    /** [row] null: the focus stood on a single control, the page starts at its top again. */
    fun stood(page: String, row: String?) { if (row == null) rows.remove(page) else rows[page] = row }
    fun row(page: String): String? = rows[page]
    fun clear() = rows.clear()
}

/** The row or grid a card belongs to; cards save their position here before they open something. */
val LocalFocusGroup = staticCompositionLocalOf<FocusGroup?> { null }

/**
 * The way from the top bar into the page below it. Every item of the bar points DOWN at [entry]; from there the
 * focus goes to the first control the page has named, or to the first visible one if that is scrolled away. A
 * grid restores its last card itself. A geometric search cannot do this: lists and settings fill the whole screen behind the bar, so nothing lies "below" it.
 */
@Stable
class PageFocus {
    val entry = FocusRequester()
    internal var first: FocusRequester? = null
    /** Row or grid of the control that had the focus last; null for a single one such as the buttons of the hero. */
    var group: FocusGroup? = null
    val row: String? get() = group?.tag
    internal var focused = false

    /** To the card the focus stood on, or to the top of the page if its row is gone. */
    suspend fun back() {
        runCatching { group?.requester?.requestFocus() }
        withFrameNanos { }
        if (!focused) runCatching { entry.requestFocus() }
    }
}

val LocalPageFocus = staticCompositionLocalOf<PageFocus?> { null }

/** [above]: the bar that UP leads to from the top of the page. */
fun Modifier.pageFocus(p: PageFocus, above: () -> FocusRequester? = { null }): Modifier = onFocusChanged { p.focused = it.hasFocus }.focusRequester(p.entry).focusProperties {
    onEnter = { if (requestedFocusDirection == FocusDirection.Down) p.first?.let { runCatching { it.requestFocus() } } }
    onExit = { if (requestedFocusDirection == FocusDirection.Up) above()?.let { runCatching { it.requestFocus() } } }
}.focusGroup()

/** LEFT and RIGHT end with the first and the last card instead of jumping into a neighbouring row. */
fun Modifier.clampSides(): Modifier = focusProperties {
    onExit = { if (requestedFocusDirection == FocusDirection.Left || requestedFocusDirection == FocusDirection.Right) cancelFocusChange() }
}.focusGroup()

/** A page that comes back to a row which no longer exists must not leave the remote without a focus. */
@Composable
fun FocusGuard(p: PageFocus) = LaunchedEffect(p) {
    if (FocusMemory.tag == null) return@LaunchedEffect
    repeat(20) { withFrameNanos { } }
    if (p.focused) return@LaunchedEffect
    FocusMemory.tag = null
    runCatching { (p.first ?: p.entry).requestFocus() }
}

/** Names [fr] as the first control of the current page. */
@Composable
fun FirstControl(fr: FocusRequester) {
    val page = LocalPageFocus.current ?: return
    DisposableEffect(page, fr) {
        page.first = fr
        onDispose { if (page.first === fr) page.first = null }
    }
}

/** Requests focus as soon as the target is attached (frame-synced retries, no fixed delays). */
suspend fun FocusRequester.requestFocusWhenReady(): Boolean {
    repeat(8) {
        withFrameNanos { }
        if (runCatching { requestFocus() }.getOrDefault(false)) return true
    }
    return false
}

@Composable
fun rememberAutoFocus(enabled: Boolean): FocusRequester {
    val fr = remember { FocusRequester() }
    if (enabled) LaunchedEffect(fr) { fr.requestFocusWhenReady() }
    return fr
}

/** First focus of a page on TV, unless a row is about to restore an earlier position. DOWN from the bar comes here, too, if [entry]. */
@Composable
fun Modifier.firstFocus(entry: Boolean = true): Modifier {
    val tv = LocalUi.current.tv
    val page = LocalPageFocus.current
    val take = remember { tv && FocusMemory.tag == null && !FocusMemory.keepNavFocus }
    val late = remember { page?.focused == true }
    val fr = remember { FocusRequester() }
    if (take) LaunchedEffect(fr) {
        // Either it replaces the control that had the focus, or it is the head of a long page that scrolls back into
        // view. Then the focus is further down and stays there.
        if (late) withFrameNanos { }
        if (!late || page?.focused != true) fr.requestFocusWhenReady()
    }
    if (entry) FirstControl(fr)
    return focusRequester(fr)
}

/** A text field swallows UP and DOWN; with a remote that would be a trap. DOWN goes to [below] while that is on screen. */
@Composable
fun Modifier.remoteLeavesField(below: FocusRequester? = null): Modifier {
    if (!LocalUi.current.tv) return this
    val fm = LocalFocusManager.current
    return onPreviewKeyEvent { e ->
        val dir = when (e.key) { Key.DirectionUp -> FocusDirection.Up; Key.DirectionDown -> FocusDirection.Down; else -> return@onPreviewKeyEvent false }
        if (e.type == KeyEventType.KeyDown && !(dir == FocusDirection.Down && below?.requestFocus() == true)) fm.moveFocus(dir)
        true
    }
}

/** Runs [action] for [key] and keeps it from moving the focus. */
fun Modifier.onKey(key: Key, action: () -> Unit): Modifier = onPreviewKeyEvent { e ->
    (e.key == key).also { if (it && e.type == KeyEventType.KeyDown) action() }
}

val OkKeys = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

/** A window that opened under a held OK key gets the repeats and the release of that key; neither is meant for it. */
@Composable
fun Modifier.ignoreHeldOk(): Modifier {
    if (!LocalUi.current.tv) return this
    val until = remember { longArrayOf(nowMillis() + 1_000) }
    return onPreviewKeyEvent { e ->
        if (e.key !in OkKeys || nowMillis() > until[0]) false
        else { until[0] = if (e.type == KeyEventType.KeyUp) 0 else nowMillis() + 400; true }
    }
}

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

private val ScrollSpring: AnimationSpec<Float> = spring(dampingRatio = 1f, stiffness = 500f)

/** Keeps the focused child at a fixed pivot: parentFraction of the viewport, childFraction of the child. */
class PivotSpec(private val parentFraction: Float, private val childFraction: Float, private val offsetPx: Float = 0f) : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float> = ScrollSpring
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
        offset - (parentFraction * containerSize - childFraction * size + offsetPx)
}

/** Scrolls only when the focused child would leave a [marginPx] band (long pages). */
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

val CenterPivot = PivotSpec(0.5f, 0.5f)
