package de.cinelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.cinelite.core.CineCore
import de.cinelite.core.EpisodeDto
import de.cinelite.core.Media
import de.cinelite.core.PlayTarget
import de.cinelite.core.remainingText

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(core: CineCore, media: Media, nav: Navigator, compact: Boolean, onPlay: (PlayTarget) -> Unit) {
    val scope = rememberCoroutineScope()
    val model = remember(media.key) { DetailModel(core, scope, media) }
    LaunchedEffect(model) { model.load() }
    val m = model.media
    val inList by core.library.inWatchlist(m.key).collectAsState(false)
    val progressList by core.library.progress.collectAsState(emptyList())
    val progress = progressList.firstOrNull { it.mediaKey == m.key }
    val side = if (compact) 16.dp else 48.dp

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
        item(key = "header", contentType = "header") {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val h = if (compact) maxWidth * 0.9f else (maxWidth * 0.40f).coerceIn(380.dp, 600.dp)
                val wPx = with(LocalDensity.current) { maxWidth.roundToPx() }.coerceAtMost(1280)
                Box(Modifier.fillMaxWidth().height(h)) {
                    Img(m.backdropHiUrl, Modifier.fillMaxSize().backdropScrims(), wPx, wPx * 9 / 16)
                    Box(
                        Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp).size(44.dp).clip(CircleShape)
                            .glass(CircleShape).clickable { nav.back() },
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück", tint = Obsidian.Text) }
                    Column(Modifier.align(Alignment.BottomStart).padding(horizontal = side).padding(bottom = 8.dp).widthIn(max = 720.dp)) {
                        Text(m.title, style = if (compact) Txt.HeroCompact else Txt.Hero, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(10.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            model.meta.forEach { Badge(it) }
                            if (progress != null) Badge(progress.remainingText(), accent = true)
                        }
                    }
                }
            }
        }
        item(key = "actions", contentType = "actions") {
            Column(Modifier.padding(horizontal = side).widthIn(max = 820.dp)) {
                Spacer(Modifier.height(14.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val resumeLabel = when {
                        progress == null -> "Abspielen"
                        m.type == "tv" -> "Fortsetzen · S${progress.season ?: 1} E${progress.episode ?: 1}"
                        else -> "Fortsetzen"
                    }
                    Pill(resumeLabel, { onPlay(model.target()) }, Icons.Filled.PlayArrow, PillKind.PRIMARY)
                    if (progress != null) Pill("Von vorn", { onPlay(model.target(fromStart = true)) }, Icons.Filled.Refresh)
                    Pill(if (inList) "Gemerkt" else "Merkliste", { core.library.toggleWatchlist(m) }, if (inList) Icons.Filled.Check else Icons.Filled.Add)
                    if (model.anilistId != null) {
                        Pill(if (model.animeMode) "Anime-Modus: an" else "Anime-Modus", { model.animeMode = !model.animeMode })
                    }
                }
                if (m.overview.isNotBlank()) {
                    Spacer(Modifier.height(16.dp))
                    Text(m.overview, style = Txt.Body)
                }
                model.error?.let {
                    Spacer(Modifier.height(12.dp))
                    Text(it, style = Txt.Body.copy(color = Color(0xFFFF8A8A)))
                }
            }
        }
        if (m.type == "tv" && model.seasons.isNotEmpty()) {
            item(key = "seasons", contentType = "seasons") {
                Spacer(Modifier.height(24.dp))
                LazyRow(contentPadding = PaddingValues(horizontal = side), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(model.seasons, key = { it.seasonNumber }) { s ->
                        SeasonChip(s.name.ifBlank { "Staffel ${s.seasonNumber}" }, s.seasonNumber == model.season) { model.selectSeason(s.seasonNumber) }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
            if (model.episodesLoading) {
                item(key = "eploading") {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp)) }
                }
            } else if (compact) {
                items(model.episodes, key = { "e" + it.id }, contentType = { "episode" }) { e ->
                    EpisodeRow(e, current = progress?.season == e.seasonNumber && progress.episode == e.episodeNumber) {
                        onPlay(model.target(season = e.seasonNumber, episode = e.episodeNumber))
                    }
                }
            } else {
                item(key = "episodes", contentType = "episodes") {
                    MediaRowView("Episoden", model.episodes, key = { it.id }, contentPadding = PaddingValues(horizontal = side)) { e ->
                        EpisodeCard(e, current = progress?.season == e.seasonNumber && progress.episode == e.episodeNumber) {
                            onPlay(model.target(season = e.seasonNumber, episode = e.episodeNumber))
                        }
                    }
                }
            }
        }
        if (model.loading) item(key = "loading") {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp)) }
        }
    }
}

@Composable
private fun SeasonChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val accent = LocalAccent.current
    Text(
        text, style = Txt.Button.copy(color = if (selected) Color.White else Obsidian.Sub), maxLines = 1,
        modifier = Modifier
            .lift(interaction, PillShape, 1.04f)
            .clip(PillShape)
            .background(if (selected) accent else Obsidian.Glass, PillShape)
            .border(1.dp, Obsidian.Border, PillShape)
            .hoverable(interaction)
            .clickable(interaction, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp)
    )
}

@Composable
private fun EpisodeCard(e: EpisodeDto, current: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val accent = LocalAccent.current
    Column(Modifier.width(260.dp)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                .lift(interaction, CardShape, 1.04f).clip(CardShape).background(Obsidian.Card)
                .then(if (current) Modifier.border(2.dp, accent, CardShape) else Modifier)
                .hoverable(interaction).clickable(interaction, indication = null, onClick = onClick)
        ) {
            Img(e.stillUrl, Modifier.fillMaxSize(), 300, 169)
            Text(
                "E${e.episodeNumber}", style = Txt.Meta.copy(color = Color.White),
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).background(Color(0xB3000000), PillShape).padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(e.name.ifBlank { "Episode ${e.episodeNumber}" }, style = Txt.CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (e.overview.isNotBlank()) Text(e.overview, style = Txt.Meta.copy(color = Obsidian.Dim), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun EpisodeRow(e: EpisodeDto, current: Boolean, onClick: () -> Unit) {
    val accent = LocalAccent.current
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.width(132.dp).aspectRatio(16f / 9f).clip(CardShape).background(Obsidian.Card)
                .then(if (current) Modifier.border(2.dp, accent, CardShape) else Modifier)
        ) { Img(e.stillUrl, Modifier.fillMaxSize(), 300, 169) }
        Column(Modifier.weight(1f)) {
            Text("${e.episodeNumber}. " + e.name.ifBlank { "Episode ${e.episodeNumber}" }, style = Txt.CardTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            e.runtime?.takeIf { it > 0 }?.let { Text("$it Min.", style = Txt.Meta.copy(color = Obsidian.Dim)) }
        }
    }
}
