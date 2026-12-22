@file:OptIn(ExperimentalLayoutApi::class)

package de.cinelite.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.cinelite.core.CineCore
import de.cinelite.core.EpisodeDto
import de.cinelite.core.SourceKind
import de.cinelite.core.chronological
import de.cinelite.core.fraction
import de.cinelite.core.isoDate
import de.cinelite.core.minutesLeft
import de.cinelite.core.nextUnseen
import de.cinelite.core.nowMillis

import de.cinelite.core.seenKey

@Composable
fun DetailScreen(core: CineCore, screen: Screen.Detail, nav: Navigator) {
    val ui = LocalUi.current
    val model = nav.model(screen) { DetailModel(core, core.uiScope, screen.media) }
    val m = model.media
    val inList by remember(m.key) { core.library.inWatchlist(m.key) }.collectAsState(core.library.inWatchlistNow(m.key))
    val progressList by core.library.progress.collectAsState(core.library.progressNow())
    val seen by core.library.seen.collectAsState(core.library.seenNow())
    val sources by core.sources.flow.collectAsState(emptyList())
    val progress = progressList.firstOrNull { it.mediaKey == m.key }
    val host = LocalHost.current
    val over = LocalOverlays.current
    var assign by remember { mutableStateOf(false) }
    val tag = screen.id

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = ui.bottom), verticalArrangement = Arrangement.spacedBy(Tokens.Space.xl)) {
        item("header", "header") {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Without a picture there is nothing to keep room for.
                val h = if (m.backdropPath == null) (if (ui.compact) 380.dp else 320.dp) else if (ui.compact) maxWidth * 1.1f else if (ui.tv) 420.dp else pictureHeight(maxWidth, 680.dp)
                val px = with(LocalDensity.current) { maxWidth.roundToPx() }.coerceAtMost(1280)
                val py = (px * (h / maxWidth)).toInt()
                Box(Modifier.fillMaxWidth().height(h)) {
                    Backdrop(m.backdropHiUrl, Modifier.fillMaxSize(), px, py, ui.compact)
                    if (!ui.tv) Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp)) {
                        Pill(null, { nav.back() }, Icons.AutoMirrored.Filled.ArrowBack, label = "Zurück")
                    }
                    Column(
                        Modifier.align(Alignment.BottomStart).padding(horizontal = ui.side).widthIn(max = 700.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        TitleArt(m.title, model.info)
                        InfoLine(m, model.info)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            val label = if (progress != null && m.type == "tv") "S${progress.season ?: 1}:E${progress.episode ?: 1} fortsetzen" else playLabel(m, progress != null)
                            Pill(label, { nav.play(model.target()) }, Icons.Filled.PlayArrow, PillKind.PRIMARY, Modifier.firstFocus())
                            if (progress != null && progress.positionSeconds > 0) Pill("Von vorn", { nav.play(model.target(fromStart = true)) }, Icons.Filled.Refresh)
                            model.trailer?.takeIf(host::canOpen)?.let { url -> Pill("Trailer", { host.openExternal(url) }) }
                            Pill("Meine Liste", { core.library.toggleWatchlist(m) }, if (inList) Icons.Filled.Check else Icons.Filled.Add)
                            model.franchise?.let { c -> Pill("Sammlung", { nav.push(Screen.Franchise(c.id, c.name)) }) }
                            if (m.type == "movie") (m.key in seen).let { on -> Pill(if (on) "Gesehen" else "Als gesehen markieren", { core.library.setSeen(m, !on) }, if (on) Icons.Filled.Check else null) }
                            if (core.settings.value.serverUrl.isNotBlank()) Pill("Gemeinsam", { nav.push(Screen.Party) }, Icons.Filled.Person)
                        }
                        progress?.minutesLeft()?.let { ProgressLine(progress.fraction(), "noch $it Min.") }
                    }
                }
            }
        }
        item("text", "text") {
            Column(Modifier.padding(horizontal = ui.side).widthIn(max = 760.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (m.overview.isNotBlank()) Text(m.overview, style = Txt.Body)
                model.error?.let { Text(it, style = Txt.Body, color = Obsidian.Alert); Pill("Erneut versuchen", model::load) }
                val ids = model.anime
                if (ids != null && sources.any { it.enabled && it.kind == SourceKind.EMBED }) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Choice("Über die Anime-Datenbank abspielen", model.animeMode) { model.animeMode = !model.animeMode }
                    Choice("AniList-Zuordnung ${ids.anilist}", false) { assign = true }
                }
            }
        }
        if (model.loading) item("loading") { Loading() }
        if (m.type == "tv" && model.seasons.isNotEmpty()) {
            // Only what has been broadcast can have been watched. While a season loads, the one before is still listed.
            val aired = model.episodes.filter { it.seasonNumber == model.season && !it.soon }
            val whole = aired.isNotEmpty() && aired.all { seenKey(m, model.season, it.episodeNumber) in seen }
            item("seasons", "chips") {
                Column {
                    // The last entry marks the whole season.
                    MediaRowView(null, "$tag|seasons", model.seasons + null, { it?.seasonNumber ?: "all" }, spacing = 8.dp) { _, s ->
                        if (s != null) Choice(s.name.ifBlank { "Staffel ${s.seasonNumber}" }, s.seasonNumber == model.season, role = Role.Tab) { model.selectSeason(s.seasonNumber) }
                        else if (aired.isNotEmpty()) Choice(if (whole) "Staffel gesehen ✓" else "Staffel als gesehen markieren", whole) { model.show?.let { core.library.setSeen(it, model.season, aired.map { e -> e.episodeNumber }, !whole) } }
                    }
                    if (ui.tv) Text("OK gedrückt halten: Folge als gesehen markieren", style = Txt.Meta, color = Obsidian.Dim, modifier = Modifier.padding(start = ui.side))
                }
            }
            item("episodes", "episodes") {
                if (model.episodesLoading && model.episodes.isEmpty()) Loading()
                else key(model.episodes.firstOrNull()?.id) {
                    // Opens where it goes on: at the episode in progress, else at the first one not watched yet.
                    val at = remember {
                        model.episodes.indexOfFirst { it.seasonNumber == progress?.season && it.episodeNumber == progress.episode }.takeIf { it >= 0 }
                            ?: model.episodes.indexOfFirst { seenKey(m, it.seasonNumber, it.episodeNumber) !in seen }.coerceAtLeast(0)
                    }
                    MediaRowView(null, "$tag|episodes", model.episodes, { it.id }, rememberLazyListState(at)) { _, e ->
                        val on = seenKey(m, e.seasonNumber, e.episodeNumber) in seen
                        EpisodeCard(
                            e, on, progress?.takeIf { it.season == e.seasonNumber && it.episode == e.episodeNumber }?.fraction(),
                            { model.show?.let { core.library.setSeen(it, e.seasonNumber, listOf(e.episodeNumber), !on) } }
                        ) { nav.play(model.target(season = e.seasonNumber, episode = e.episodeNumber)) }
                    }
                }
            }
        }
        model.franchise?.let { c ->
            val films = c.chronological()
            val next = films.nextUnseen(seen)
            item("franchise", "row") {
                MediaRowView(c.name, "$tag|franchise", films, { it.key }, onAll = { nav.push(Screen.Franchise(c.id, c.name)) }) { _, f ->
                    PosterCard(f, { nav.push(Screen.Detail(f)) }, note = f.year.ifEmpty { "angekündigt" }, seen = f.key in seen, next = f.key == next?.key)
                }
            }
        }
        val people = model.makers + model.cast
        if (people.isNotEmpty()) item("people", "people") {
            MediaRowView("Besetzung und Regie", "$tag|people", people, { "${it.id}-${it.job}" }) { _, p -> PersonCard(p) { over.person = p } }
        }
        if (model.similar.isNotEmpty()) item("similar", "row") {
            MediaRowView("Ähnlich", "$tag|similar", model.similar, { it.key }) { _, s -> PosterCard(s, { nav.push(Screen.Detail(s)) }) }
        }
    }
    if (assign) {
        var text by remember { mutableStateOf("") }
        Sheet({ assign = false }) {
            Text("AniList-Zuordnung, Staffel ${model.season}", style = Txt.Section)
            Text("Spielt der Anime-Weg die falsche Serie ab, trage hier die Nummer aus der AniList-Adresse ein (anilist.co/anime/Nummer).", style = Txt.Body)
            Field(text, { v -> text = v.filter(Char::isDigit) }, "AniList-Nummer", keyboard = KeyboardType.Number)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("Speichern", { model.assignAnime(text.toLongOrNull()); assign = false }, kind = PillKind.PRIMARY, enabled = text.isNotEmpty())
                Pill("Automatisch", { model.assignAnime(null); assign = false })
            }
        }
    }
}

@Composable
private fun ProgressLine(fraction: Float, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ProgressBar(fraction, Modifier.width(220.dp))
        Text(text, style = Txt.Meta)
    }
}

private val EpisodeDto.soon: Boolean get() = airDate?.let { it.isNotBlank() && it > isoDate(nowMillis()) } == true

/** [onSeen] is the round button beside the name; on TV, where it would be one more stop on the way down, OK is held instead. */
@Composable
private fun EpisodeCard(e: EpisodeDto, seen: Boolean, fraction: Float?, onSeen: () -> Unit, onClick: () -> Unit) {
    val ui = LocalUi.current
    val soon = e.soon
    val date = e.airDate.orEmpty().split('-').reversed().joinToString(".")
    val width = if (ui.compact) 236.dp else 250.dp
    Column(Modifier.width(width)) {
        Tile(onClick, Modifier.fillMaxWidth().aspectRatio(16f / 9f), fill = Color.Transparent, onLong = if (soon) null else onSeen) {
            Img(e.stillUrl, Modifier.fillMaxSize(), width, width * 0.5625f, description = e.name)
            if (seen) SeenMark()
            if (e.kind == "finale") Badge("Finale")
            if (fraction != null) ProgressBar(fraction, Modifier.align(Alignment.BottomStart).padding(horizontal = Tokens.Radius.corner).fillMaxWidth())
        }
        Row(Modifier.padding(top = Tokens.Space.s), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("${e.episodeNumber}. " + e.name.ifBlank { "Episode ${e.episodeNumber}" }, style = Txt.CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(if (soon) "ab $date" else date.ifBlank { null }, e.runtime?.takeIf { it > 0 }?.let { "$it Min." }).joinToString("  •  "), style = Txt.Meta, maxLines = 1)
            }
            if (!ui.tv && !soon) Box(Modifier.size(44.dp).clip(PillShape).clickable(role = Role.Checkbox, onClick = onSeen), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Check, if (seen) "Gesehen, Markierung entfernen" else "Als gesehen markieren", tint = if (seen) LocalAccent.current else Obsidian.Dim, modifier = Modifier.size(20.dp))
            }
        }
        if (e.overview.isNotBlank()) Text(e.overview, style = Txt.Meta, color = Obsidian.Dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
