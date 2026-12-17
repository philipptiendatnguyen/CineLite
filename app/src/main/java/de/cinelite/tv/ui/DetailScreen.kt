@file:OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)

package de.cinelite.tv.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.cinelite.core.remainingText

@Composable
fun DetailScreen(vm: DetailViewModel, onBack: () -> Unit) {
    val st by vm.state.collectAsStateWithLifecycle()
    BackIntercept(true, onBack)
    when (val s = st) {
        DetailViewModel.State.Loading -> DetailSkeleton()
        is DetailViewModel.State.Error -> CenterError(s.msg) { vm.load() }
        is DetailViewModel.State.Ready -> DetailContent(vm, s)
    }
}

@Composable
private fun DetailContent(vm: DetailViewModel, s: DetailViewModel.State.Ready) {
    val season by vm.season.collectAsStateWithLifecycle()
    val eps by vm.episodes.collectAsStateWithLifecycle()
    val epsLoading by vm.episodesLoading.collectAsStateWithLifecycle()
    val epsError by vm.episodesError.collectAsStateWithLifecycle()
    val p by vm.progress.collectAsStateWithLifecycle()
    val wl by vm.watchlisted.collectAsStateWithLifecycle()
    val ani by vm.anilistId.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val keepVisible = remember(density) { KeepVisibleSpec(with(density) { 80.dp.toPx() }) }
    val playFr = rememberAutoFocus(true)
    val episodesGroup = remember { FocusRequester() }
    OnLifecycleResume { vm.refreshProgress() }

    Box(Modifier.fillMaxSize()) {
        BackdropCrossfade(s.media.backdropHiUrl ?: s.media.backdropUrl, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().heroScrims())
        CompositionLocalProvider(LocalBringIntoViewSpec provides keepVisible) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Spacer(Modifier.height(112.dp))
                Column(
                    Modifier.padding(horizontal = Safe.H).widthIn(max = 620.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(s.media.title, style = Type.Hero, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        s.pills.take(6).forEach { Badge(it) }
                        p?.let { Badge(it.remainingText()) }
                    }
                    if (s.overview.isNotBlank()) {
                        Text(s.overview, style = Type.Body, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.height(22.dp))
                Row(Modifier.padding(start = Safe.H), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    val resume = p?.let { if (it.type == "tv") "Fortsetzen · S${it.season ?: 1} E${it.episode ?: 1}" else "Fortsetzen" }
                    TvPill(
                        resume ?: "Abspielen", { vm.play(ctx) }, Modifier.focusRequester(playFr),
                        icon = Icons.Filled.PlayArrow, style = PillStyle.Primary
                    )
                    if (p != null) TvPill("Von vorn", { vm.play(ctx, fromStart = true) }, icon = Icons.Filled.Refresh)
                    TvPill(
                        if (wl) "Auf Merkliste" else "Merkliste", { vm.toggleWatchlist() },
                        icon = if (wl) Icons.Filled.Check else Icons.Filled.Add
                    )
                }
                val showAnime = s.animeEligible && ani != null
                if (showAnime || p != null) {
                    Row(Modifier.padding(start = Safe.H, top = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        // AniList uses absolute episode numbering (best fit for season 1).
                        if (showAnime) TvPill("Anime-Modus (AniList)", { vm.play(ctx, anime = true) })
                        if (p != null) TvPill("Aus „Weiterschauen“ entfernen", { vm.removeFromContinue() }, icon = Icons.Filled.Close)
                    }
                }
                if (s.seasons.isNotEmpty()) {
                    Text("Staffeln", style = Type.Section, modifier = Modifier.padding(start = Safe.H, top = 30.dp))
                    CompositionLocalProvider(LocalBringIntoViewSpec provides CenterPivot) {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth().focusRestorer(),
                            contentPadding = PaddingValues(horizontal = Safe.H, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(s.seasons, key = { it.seasonNumber }, contentType = { "season" }) { se ->
                                TvPill(
                                    "Staffel ${se.seasonNumber}", { vm.selectSeason(se.seasonNumber) },
                                    selected = se.seasonNumber == season
                                )
                            }
                        }
                    }
                }
                if (vm.type == "tv") {
                    Spacer(Modifier.height(12.dp))
                    when {
                        epsLoading && eps.isEmpty() -> SkeletonRow(cardW = 240.dp, ratio = 16f / 9f, count = 4)
                        epsError -> Row(
                            Modifier.padding(horizontal = Safe.H, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Episoden konnten nicht geladen werden.", style = Type.Body)
                            TvPill("Erneut versuchen", { vm.selectSeason(season) }, icon = Icons.Filled.Refresh)
                        }
                        eps.isNotEmpty() -> TvRow(
                            "Episoden", eps, key = { it.id }, contentType = { "episode" }, group = episodesGroup
                        ) { e ->
                            val current = p?.season == season && p?.episode == e.episodeNumber
                            EpisodeCard(e, current) { vm.play(ctx, episode = e.episodeNumber) }
                        }
                    }
                }
                Spacer(Modifier.height(48.dp))
            }
        }
    }
}

@Composable
private fun DetailSkeleton() {
    val pulse = rememberPulse()
    Column(
        Modifier.fillMaxSize().padding(start = Safe.H, top = 150.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(Modifier.width(420.dp).height(36.dp).skeleton(pulse))
        Box(Modifier.width(280.dp).height(22.dp).skeleton(pulse))
        Box(Modifier.width(600.dp).height(16.dp).skeleton(pulse))
        Box(Modifier.width(540.dp).height(16.dp).skeleton(pulse))
        Box(Modifier.width(340.dp).height(42.dp).skeleton(pulse, PillShape))
    }
}
