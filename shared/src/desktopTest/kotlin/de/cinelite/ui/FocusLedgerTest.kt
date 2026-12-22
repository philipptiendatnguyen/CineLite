@file:OptIn(InternalComposeUiApi::class)

package de.cinelite.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import de.cinelite.core.HubId
import de.cinelite.core.Media
import de.cinelite.core.testCore
import kotlinx.coroutines.cancel
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The real page host with plain pages of three rows: whoever comes back must stand on the card that was left. */
class FocusLedgerTest {
    private val dir = Files.createTempDirectory("cinelite").toFile()
    private val core = testCore(dir)
    private val nav = Navigator()
    private val bar = FocusRequester()
    private lateinit var fm: FocusManager
    private var at = ""
    private var rows by mutableStateOf(listOf("a", "b", "c"))
    private var time = 0L

    private val scene = ImageComposeScene(960, 540) {
        fm = LocalFocusManager.current
        CompositionLocalProvider(LocalUi provides UiMetrics(48.dp, 60.dp, 24.dp, 118.dp, compact = false, tv = true)) {
            ScreenHost(core, nav, FocusRequester()) { hub ->
                Column {
                    Pill("top", {}, modifier = Modifier.firstFocus().onFocusChanged { if (it.isFocused) at = "$hub top" })
                    rows.forEach { r ->
                        MediaRowView(null, "$hub|$r", (1..12).toList(), { it }) { _, n ->
                            Tile({ nav.push(Screen.Hub(HubId.SERIES)) }, Modifier.size(120.dp, 60.dp).onFocusChanged { if (it.isFocused) at = "$hub $r$n" }) { }
                        }
                    }
                }
            }
            Box(Modifier.size(40.dp).focusRequester(bar).focusable())
        }
    }

    @AfterTest
    fun clean() { scene.close(); core.scope.cancel(); dir.deleteRecursively(); FocusMemory.tag = null; FocusMemory.keepNavFocus = false }

    private fun settle() = repeat(60) { scene.render(time); time += 16_000_000 }
    private fun go(way: String): String { way.forEach { fm.moveFocus(when (it) { 'U' -> FocusDirection.Up; 'D' -> FocusDirection.Down; 'L' -> FocusDirection.Left; else -> FocusDirection.Right }); settle() }; return at }
    /** BACK jumps out of the page into the bar, OK there opens [s]. */
    private fun tab(s: Screen): String { bar.requestFocus(); settle(); nav.selectTab(s); settle(); return at }
    private fun ok() { listOf(KeyEventType.KeyDown, KeyEventType.KeyUp).forEach { scene.sendKeyEvent(KeyEvent(Key.Enter, it)) }; settle() }

    @Test
    fun backReturnsToTheCardThatWasLeft() {
        settle()
        assertEquals("HOME top", at)
        assertEquals("HOME b4", go("DDRRR"))
        ok()
        assertEquals("SERIES top", at, "a new page starts at its top")
        nav.back(); settle()
        assertEquals("HOME b4", at)
    }

    @Test
    fun everyTabKeepsItsOwnPlace() {
        settle()
        assertEquals("HOME c2", go("DDDR"))
        assertEquals("MOVIES top", tab(Screen.Hub(HubId.MOVIES)))
        assertEquals("MOVIES a2", go("DR"))
        assertEquals("HOME c2", tab(Screen.Home))
        assertEquals("MOVIES a2", tab(Screen.Hub(HubId.MOVIES)))
    }

    @Test
    fun aRowThatIsGoneIsNoTrap() {
        settle()
        go("DDD")
        ok()
        rows = listOf("a", "b")
        nav.back(); at = ""; settle()
        assertEquals("HOME top", at)
    }

    @Test
    fun twoRowsOfFiltersAreBothOnTheWay() {
        (1L..12L).forEach { core.library.upsertWatchlist(Media(it, "movie", "Film $it")) }
        // Only the last control of the second row opens this page.
        fun lands(way: String): Screen { go(way + "R".repeat(8)); ok(); return nav.current }
        tab(Screen.Watchlist)
        assertEquals(Screen.Roulette, lands("D"), "down from the first filter")
        nav.back(); settle()
        assertEquals(Screen.Roulette, lands("DDU"), "up from the first poster")
    }

    @Test
    fun rowsEndAtTheirLastCard() {
        settle()
        go("D" + "R".repeat(14))
        assertEquals("HOME a12", at)
        go("L".repeat(14))
        assertEquals("HOME a1", at)
        assertTrue(go("U") == "HOME top")
    }
}
