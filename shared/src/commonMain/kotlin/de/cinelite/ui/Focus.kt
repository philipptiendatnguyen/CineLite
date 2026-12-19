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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager

// Remote-control focus. On touch and desktop none of this is active (LocalUi.tv is false).

/** Which row or grid opened the current page, so BACK returns to exactly that card. */
object FocusMemory {
    var tag: String? = null
    /** BACK jumped into the navigation: the page below must not pull the focus away from it. */
    var keepNavFocus = false
}

@Stable
class FocusGroup(val tag: String) {
    val requester = FocusRequester()
    fun rememberCard() {
        runCatching { requester.saveFocusedChild() }
        FocusMemory.tag = tag
    }
}

/** The row or grid a card belongs to; cards save their position here before they open something. */
val LocalFocusGroup = staticCompositionLocalOf<FocusGroup?> { null }

/**
 * The way from the top bar into the page below it. Every item of the bar points DOWN at [entry]; from there the
 * focus goes to the control that was left last, or to the first one the page has named. A geometric search
 * cannot do this: lists and settings fill the whole screen behind the bar, so nothing lies "below" it.
 */
@Stable
class PageFocus {
    val entry = FocusRequester()
    internal var first: FocusRequester? = null
}

val LocalPageFocus = staticCompositionLocalOf<PageFocus?> { null }

fun Modifier.pageFocus(p: PageFocus): Modifier = focusRequester(p.entry).focusProperties {
    onExit = { runCatching { p.entry.saveFocusedChild() } }
    onEnter = {
        if (requestedFocusDirection == FocusDirection.Down && !runCatching { p.entry.restoreFocusedChild() }.getOrDefault(false))
            p.first?.let { runCatching { it.requestFocus() } }
    }
}.focusGroup()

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

/** First focus of a page on TV, unless a row is about to restore an earlier position. */
@Composable
fun Modifier.firstFocus(): Modifier {
    val tv = LocalUi.current.tv
    val take = remember { tv && FocusMemory.tag == null && !FocusMemory.keepNavFocus }
    val fr = rememberAutoFocus(take)
    FirstControl(fr)
    return focusRequester(fr)
}

/** A text field swallows UP and DOWN; with a remote that would be a trap. */
@Composable
fun Modifier.remoteLeavesField(): Modifier {
    if (!LocalUi.current.tv) return this
    val fm = LocalFocusManager.current
    return onPreviewKeyEvent { e ->
        val dir = when (e.key) { Key.DirectionUp -> FocusDirection.Up; Key.DirectionDown -> FocusDirection.Down; else -> return@onPreviewKeyEvent false }
        if (e.type == KeyEventType.KeyDown) fm.moveFocus(dir)
        true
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
