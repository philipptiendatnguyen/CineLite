@file:OptIn(ExperimentalLayoutApi::class)

package de.cinelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.cinelite.core.CineCore
import de.cinelite.core.EpisodeDto
import de.cinelite.core.SourceKind
import de.cinelite.core.chronological
import de.cinelite.core.fraction
import de.cinelite.core.isoDate
import de.cinelite.core.nowMillis
import de.cinelite.core.remainingText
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
    val wash = rememberWash(m.posterPath)
    var assign by remember { mutableStateOf(false) }
    val tag = screen.id

    LazyColumn(Modifier.fillMaxSize().ambient(wash), contentPadding = PaddingValues(bottom = ui.bottom), verticalArrangement = Arrangement.spacedBy(Tokens.Space.xl)) {
        item("header", "header") {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val h = if (ui.compact) maxWidth * 1.1f else if (ui.tv) 420.dp else (maxWidth * 0.5f).coerceIn(440.dp, 680.dp)
                val px = with(LocalDensity.current) { maxWidth.roundToPx() }.coerceAtMost(1280)
                Box(Modifier.fillMaxWidth().height(h)) {
                    Img(m.backdropHiUrl, Modifier.fillMaxSize().backdropScrims(ui.compact), px, px * 9 / 16)
                    if (!ui.tv) Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp)) {
                        Pill(null, { nav.back() }, Icons.AutoMirrored.Filled.ArrowBack, label = "Zurück")
                    }
                    Column(
                        Modifier.align(Alignment.BottomStart).padding(horizontal = ui.side).widthIn(max = 700.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(m.title, style = if (ui.compact) Txt.HeroCompact else Txt.Hero, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        MetaLine(model.meta + listOfNotNull(model.genres.ifEmpty { null }))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            val label = when {
                                progress == null -> "Abspielen"
                                m.type == "tv" -> "S${progress.season ?: 1} E${progress.episode ?: 1} fortsetzen"
                                else -> "Fortsetzen"
                            }
                            Pill(label, { nav.play(model.target()) }, Icons.Filled.PlayArrow, PillKind.PRIMARY, Modifier.firstFocus())
                            if (progress != null && progress.positionSeconds > 0) Pill("Von vorn", { nav.play(model.target(fromStart = true)) }, Icons.Filled.Refresh)
                            Pill("Watchlist", { core.library.toggleWatchlist(m) }, if (inList) Icons.Filled.Check else Icons.Filled.Add)
                            if (m.type == "movie") (m.key in seen).let { on -> Pill(if (on) "Gesehen" else "Als gesehen markieren", { core.library.setSeen(m, null, null, !on) }, if (on) Icons.Filled.Check else null) }
                            if (core.settings.value.serverUrl.isNotBlank()) Pill("Gemeinsam", { nav.push(Screen.Party) }, Icons.Filled.Person)
                        }
                        if (progress != null && progress.durationSeconds > 0) ProgressLine(progress.fraction(), progress.remainingText())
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
            item("seasons", "chips") {
                MediaRowView(null, "$tag|seasons", model.seasons, { it.seasonNumber }, spacing = 8.dp) { _, s ->
                    Choice(s.name.ifBlank { "Staffel ${s.seasonNumber}" }, s.seasonNumber == model.season) { model.selectSeason(s.seasonNumber) }
                }
            }
            item("episodes", "episodes") {
                if (model.episodesLoading && model.episodes.isEmpty()) Loading()
                else MediaRowView(null, "$tag|episodes", model.episodes, { it.id }) { _, e ->
                    EpisodeCard(
                        e, seen = seenKey(m, e.seasonNumber, e.episodeNumber) in seen,
                        fraction = progress?.takeIf { it.season == e.seasonNumber && it.episode == e.episodeNumber }?.fraction()
                    ) { nav.play(model.target(season = e.seasonNumber, episode = e.episodeNumber)) }
                }
            }
        }
        model.franchise?.let { c ->
            val films = c.chronological()
            item("franchise", "row") {
                Column {
                    MediaRowView("${c.name}: ${films.count { it.key in seen }} von ${films.size} gesehen", "$tag|franchise", films, { it.key }) { _, f ->
                        PosterCard(f, { nav.push(Screen.Detail(f)) }, note = f.year.ifEmpty { "angekündigt" } + if (f.key in seen) "  ·  gesehen" else "")
                    }
                    Box(Modifier.padding(start = ui.side, top = 8.dp)) { Pill("Ganze Reihe", { nav.push(Screen.Franchise(c.id, c.name)) }) }
                }
            }
        }
        val people = model.makers + model.cast
        if (people.isNotEmpty()) item("people", "people") {
            MediaRowView("Besetzung und Regie", "$tag|people", people, { "${it.id}-${it.job}" }) { _, p -> PersonCard(p) { nav.push(Screen.Person(p.id, p.name)) } }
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
    val accent = LocalAccent.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(220.dp).height(3.dp).drawBehind { drawRect(Color(0x33FFFFFF)); drawRect(accent, size = Size(size.width * fraction, size.height)) })
        Text(text, style = Txt.Meta)
    }
}

@Composable
private fun EpisodeCard(e: EpisodeDto, seen: Boolean, fraction: Float?, onClick: () -> Unit) {
    val ui = LocalUi.current
    val accent = LocalAccent.current
    val soon = e.airDate?.let { it.isNotBlank() && it > isoDate(nowMillis()) } == true
    Column(Modifier.width(if (ui.compact) 216.dp else 250.dp)) {
        Tile(onClick, Modifier.fillMaxWidth().aspectRatio(16f / 9f), scaleTo = 1.04f) {
            Img(e.stillUrl, Modifier.fillMaxSize(), 300, 169, description = e.name)
            if (seen) Text("Gesehen", style = Txt.Meta, color = Obsidian.Text, modifier = Modifier.align(Alignment.TopEnd).background(Color(0xCC05070B)).padding(horizontal = 8.dp, vertical = 3.dp))
            if (fraction != null) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).drawBehind { drawRect(Color(0x33FFFFFF)); drawRect(accent, size = Size(size.width * fraction, size.height)) })
        }
        Spacer(Modifier.height(8.dp))
        Text("${e.episodeNumber}. " + e.name.ifBlank { "Episode ${e.episodeNumber}" }, style = Txt.CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            if (soon) "ab " + e.airDate.orEmpty().split('-').reversed().joinToString(".") else e.overview.ifBlank { e.runtime?.let { "$it Min." }.orEmpty() },
            style = Txt.Meta, color = Obsidian.Dim, maxLines = 2, overflow = TextOverflow.Ellipsis
        )
    }
}
