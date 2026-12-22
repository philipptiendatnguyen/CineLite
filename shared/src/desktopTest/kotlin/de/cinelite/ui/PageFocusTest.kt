package de.cinelite.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The bar lies on top of a list that fills the whole screen, as on the TV: DOWN must always get into the list. */
class PageFocusTest {
    private val bar = FocusRequester()
    private val rows = List(40) { FocusRequester() }
    private val list = LazyListState()
    private lateinit var fm: FocusManager
    private var at = ""

    private fun Modifier.spot(name: String, fr: FocusRequester) =
        focusRequester(fr).onFocusChanged { if (it.isFocused) at = name else if (at == name) at = "" }

    @Test
    fun downLeavesTheBarFromAnyScrollPosition() {
        val scene = ImageComposeScene(400, 400) {
            fm = LocalFocusManager.current
            val page = remember { PageFocus() }
            CompositionLocalProvider(LocalPageFocus provides page) {
                Box(Modifier.fillMaxSize()) {
                    FirstControl(rows[1])
                    LazyColumn(Modifier.fillMaxSize().pageFocus(page), list) {
                        items(rows.size) { i -> Box(Modifier.size(400.dp, 60.dp).spot("row $i", rows[i]).focusable()) }
                    }
                    Box(Modifier.size(40.dp).focusProperties { down = page.entry }.spot("bar", bar).focusable())
                }
            }
        }
        var time = 0L
        fun settle() = repeat(5) { scene.render(time); time += 16_000_000 }
        fun down(): String { bar.requestFocus(); settle(); assertEquals("bar", at); fm.moveFocus(FocusDirection.Down); settle(); return at }
        try {
            settle()
            assertEquals("row 1", down(), "the control the page has named")
            runBlocking { list.scrollToItem(25) }
            settle()
            assertTrue(down().startsWith("row"), "scrolled away from the named control: focus is at '$at'")
        } finally { scene.close() }
    }

    @Test
    fun theHeadOfAPageStealsNothingWhenItScrollsBackIn() {
        val scene = ImageComposeScene(400, 400) {
            fm = LocalFocusManager.current
            val page = remember { PageFocus() }
            CompositionLocalProvider(LocalPageFocus provides page, LocalUi provides UiMetrics(0.dp, 0.dp, 0.dp, 118.dp, compact = false, tv = true)) {
                LazyColumn(Modifier.fillMaxSize().pageFocus(page), list) {
                    item { Box(Modifier.firstFocus().size(400.dp, 300.dp).onFocusChanged { if (it.isFocused) at = "head" }.focusable()) }
                    items(rows.size) { i -> Box(Modifier.size(400.dp, 60.dp).spot("row $i", rows[i]).focusable()) }
                }
            }
        }
        var time = 0L
        fun settle() = repeat(60) { scene.render(time); time += 16_000_000 }
        fun go(way: FocusDirection): String { fm.moveFocus(way); settle(); return at }
        try {
            settle()
            assertEquals("head", at)
            for (i in 0..15) assertEquals("row $i", go(FocusDirection.Down))
            for (i in 14 downTo 0) assertEquals("row $i", go(FocusDirection.Up))
            assertEquals("head", go(FocusDirection.Up))
        } finally { scene.close() }
    }

    @Test
    fun theControlThatReplacesTheFocusedOneTakesOver() {
        var step by mutableStateOf(1)
        val scene = ImageComposeScene(400, 400) {
            val page = remember { PageFocus() }
            CompositionLocalProvider(LocalPageFocus provides page, LocalUi provides UiMetrics(0.dp, 0.dp, 0.dp, 118.dp, compact = false, tv = true)) {
                Column(Modifier.pageFocus(page)) {
                    key(step) { Box(Modifier.firstFocus().size(400.dp, 60.dp).onFocusChanged { if (it.isFocused) at = "step $step" }.focusable()) }
                    Box(Modifier.size(400.dp, 60.dp).focusable())
                }
            }
        }
        var time = 0L
        fun settle() = repeat(20) { scene.render(time); time += 16_000_000 }
        try {
            settle()
            assertEquals("step 1", at)
            step = 2
            settle()
            assertEquals("step 2", at)
        } finally { scene.close() }
    }
}
