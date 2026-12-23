package de.cinelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.cinelite.core.CineCore
import de.cinelite.core.Media
import de.cinelite.core.MovieDetailDto
import de.cinelite.core.PersonRef
import de.cinelite.core.TvDetailDto
import de.cinelite.core.departmentText
import de.cinelite.core.filmography
import de.cinelite.core.seenKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What can lie over any page: the quick view of a title, the card of a person, a note with a way back. */
@Stable
class OverlayState {
    var title by mutableStateOf<Media?>(null)
    var person by mutableStateOf<PersonRef?>(null)
    internal var note by mutableStateOf<Undo?>(null)
    /** Focus of the page below the sheets; they are windows with a focus of their own. */
    internal var below: FocusManager? = null
    fun undo(text: String, action: () -> Unit) { note = Undo(text, action) }
    /** For a control that takes itself off the page: the remote must not be left without a focus. */
    internal var settle: () -> Unit = {}
}

internal class Undo(val text: String, val action: () -> Unit)

val LocalOverlays = staticCompositionLocalOf { OverlayState() }

@Composable
fun Overlays(core: CineCore, nav: Navigator, content: @Composable () -> Unit) {
    val over = remember { OverlayState() }
    val tv = LocalUi.current.tv
    val scope = rememberCoroutineScope()
    over.below = LocalFocusManager.current
    /** The card below may be gone by now, and the focus with it. */
    fun settle() {
        val page = nav.page ?: return
        if (tv) scope.launch {
            repeat(3) { withFrameNanos { } }
            if (page === nav.page && !page.focused && over.note == null && over.title == null && over.person == null) page.back()
        }
    }
    over.settle = ::settle
    CompositionLocalProvider(LocalNav provides nav, LocalOverlays provides over) {
        Box(Modifier.fillMaxSize()) {
            content()
            over.note?.let { n -> key(n) { UndoNote(n, Modifier.align(Alignment.BottomCenter)) { held -> if (over.note === n) over.note = null; if (held) settle() } } }
            UpdatePrompt(core, nav, over, Modifier.align(Alignment.BottomCenter))
        }
        over.person?.let { PersonSheet(core, it, nav) { over.person = null; settle() } }
        over.title?.let { PeekSheet(core, it, nav) { over.title = null; settle() } }
    }
}

/** [onGone] is told whether the note had the focus. */
@Composable
private fun UndoNote(n: Undo, modifier: Modifier, onGone: (Boolean) -> Unit) {
    val ui = LocalUi.current
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(6_000); onGone(held) }
    PlatformBackHandler(held && ui.tv) { onGone(true) }
    Row(
        modifier.padding(bottom = ui.bottom).background(Obsidian.CardHi, PillShape).border(1.dp, Obsidian.Border, PillShape).padding(start = 20.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically
    ) {
        Text(n.text, style = Txt.Button, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Pill("Rückgängig", { n.action(); onGone(held) }, modifier = Modifier.focusRequester(rememberAutoFocus(ui.tv)).onFocusChanged { held = it.isFocused })
    }
}

/** Everything one needs to decide about a title, without leaving the row. */
@Composable
private fun PeekSheet(core: CineCore, m: Media, nav: Navigator, onClose: () -> Unit) = Sheet(onClose, 600.dp, held = true) {
    val host = LocalHost.current
    val over = LocalOverlays.current
    val tv = LocalUi.current.tv
    val info = rememberInfo(core, m)
    val film by produceState<MovieDetailDto?>(null, m.key) { if (m.type == "movie") value = core.repo.movie(m.id).getOrNull() }
    val show by produceState<TvDetailDto?>(null, m.key) { if (m.type == "tv") value = core.repo.tv(m.id).getOrNull() }
    val text = m.overview.ifBlank { film?.overview ?: show?.overview.orEmpty() }
    val inList by core.library.inWatchlist(m.key).collectAsState(core.library.inWatchlistNow(m.key))
    val seen by core.library.seen.collectAsState(core.library.seenNow())
    val progress by core.library.progress.collectAsState(core.library.progressNow())
    val open = progress.firstOrNull { it.mediaKey == m.key }
    fun leave(action: () -> Unit) { onClose(); over.person = null; action() }
    /** [change] may take the card below off the page: its neighbour gets the focus first. */
    fun remove(goes: Boolean, change: () -> Unit, restore: () -> Unit) = leave {
        if (tv && goes) over.below?.run { moveFocus(FocusDirection.Right) || moveFocus(FocusDirection.Left) }
        change()
        over.undo("„${m.title}“ entfernt", restore)
    }
    Text(m.title, style = Txt.Title, maxLines = 2, overflow = TextOverflow.Ellipsis)
    InfoLine(m, info)
    if (text.isNotBlank()) Text(text, style = Txt.Body, maxLines = 5, overflow = TextOverflow.Ellipsis)
    ChipRow(wrap = true) {
        Pill(playLabel(m, open != null), { leave { nav.play(resumeTarget(core, m)) } }, Icons.Filled.PlayArrow, PillKind.PRIMARY, Modifier.focusRequester(rememberAutoFocus(tv)))
        Pill("Meine Liste", {
            val before = core.library.watchlistEntry(m.key)
            if (before == null) core.library.upsertWatchlist(m)
            else remove(nav.current == Screen.Watchlist, { core.library.removeWatchlist(m.key) }) { core.library.restoreWatchlist(before) }
        }, if (inList) Icons.Filled.Check else Icons.Filled.Add)
        if (m.type == "movie") (m.key in seen).let { on -> Pill("Gesehen", { core.library.setSeen(m, !on) }, if (on) Icons.Filled.Check else null) }
        else show?.let { d ->
            val (s, e) = (open?.season ?: 1) to (open?.episode ?: 1)
            if (seenKey(m, s, e) !in seen) Pill("S$s:E$e gesehen", { core.library.setSeen(d, s, listOf(e), true) })
        }
        (film?.videos ?: show?.videos)?.trailerUrl?.takeIf(host::canOpen)?.let { t -> Pill("Trailer", { host.openExternal(t) }) }
        Pill("Details", { leave { nav.push(Screen.Detail(m)) } })
        if (open != null) Pill("Aus „Weiterschauen“ entfernen", {
            remove(nav.page?.row == "home|continue", { core.library.deleteProgress(m.key) }) { core.library.restoreProgress(m.key) }
        })
    }
}

/** Picture, a few lines and the best known titles; a title opens its quick view with Play and "Meine Liste". */
@Composable
private fun PersonSheet(core: CineCore, p: PersonRef, nav: Navigator, onClose: () -> Unit) = Sheet(onClose, 760.dp) {
    val over = LocalOverlays.current
    val ui = LocalUi.current
    val person by produceState<de.cinelite.core.PersonDto?>(null, p.id) { value = core.repo.person(p.id).getOrNull() }
    val known = remember(person) { person?.filmography()?.take(16).orEmpty() }
    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        val size = if (ui.compact) 72.dp else 104.dp
        if (p.photoUrl != null) Img(p.photoUrl, Modifier.size(size), size, size, corner = size / 2) else Spacer(Modifier.size(size).background(Obsidian.CardHi, CircleShape))
        Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
            Text(p.name, style = Txt.Title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(p.character.ifBlank { p.job }.ifBlank { null }, departmentText(person?.department)).distinct().joinToString("  •  "), style = Txt.Meta, maxLines = 1)
            person?.biography?.takeIf { it.isNotBlank() }?.let { Text(it, style = Txt.Body, maxLines = 4, overflow = TextOverflow.Ellipsis) }
        }
    }
    // Leaves the padding of the panel to the row, so the posters run to its edges.
    if (known.isNotEmpty()) CompositionLocalProvider(LocalUi provides remember(ui) { UiMetrics(0.dp, 0.dp, 0.dp, if (ui.compact) 92.dp else 100.dp, ui.compact, ui.tv) }) {
        // Outside the row: in it the first card would ask for the focus every time it scrolls back in.
        val first = rememberAutoFocus(ui.tv)
        MediaRowView("Bekannt aus", "person|" + p.id, known, { it.key }) { i, m ->
            PosterCard(m, { over.title = m }, if (i == 0) Modifier.focusRequester(first) else Modifier)
        }
    } else if (person == null) Loading() else Text("Keine Titel bei TMDB.", style = Txt.Body)
    Pill("Alle Titel", { onClose(); nav.push(Screen.Person(p.id, p.name)) })
}
