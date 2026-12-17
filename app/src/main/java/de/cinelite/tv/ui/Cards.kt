@file:OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)

package de.cinelite.tv.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import de.cinelite.core.EpisodeDto
import de.cinelite.core.Media
import de.cinelite.core.WatchProgress
import de.cinelite.core.fraction
import de.cinelite.core.label
import de.cinelite.core.remainingText
import kotlinx.coroutines.launch

val PosterW = 112.dp
// One shared decode size for every poster (rows + grids) -> a single memory-cache entry per title.
private val PosterDecodeW = 130.dp
private val PosterDecodeH = 195.dp

/**
 * Sized Coil request: decodes straight to the on-screen pixel size (downscale only, never upscale),
 * so a 342 px poster never occupies more RAM than its tile. Disposal cancels off-screen loads.
 */
@Composable
fun rememberImageRequest(url: String?, w: Dp, h: Dp, crossfade: Boolean = true): ImageRequest? {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    return remember(url, w, h, crossfade) {
        if (url == null) null else with(density) {
            ImageRequest.Builder(ctx)
                .data(url)
                .size(w.roundToPx(), h.roundToPx())
                .precision(Precision.INEXACT)
                .apply { if (!crossfade) crossfade(false) }
                .build()
        }
    }
}

private val CardScrim = Brush.verticalGradient(0.35f to Color.Transparent, 1f to Color(0xD9000000))

@Composable
fun PosterCard(
    m: Media,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp? = PosterW,
    showRating: Boolean = false,
    onFocused: (() -> Unit)? = null
) {
    val anim = rememberFocusAnim()
    val req = rememberImageRequest(m.posterUrl, PosterDecodeW, PosterDecodeH)
    Column(if (width != null) modifier.width(width) else modifier.fillMaxWidth()) {
        TvFocusSurface(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f),
            anim = anim,
            onFocus = if (onFocused == null) null else { f -> if (f) onFocused() }
        ) {
            if (req != null) {
                AsyncImage(req, m.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Text(
                    m.title, style = Type.Meta, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.Center).padding(10.dp)
                )
            }
            if (showRating && m.rating > 0) RatingBadge(m.rating, Modifier.align(Alignment.TopEnd).padding(6.dp))
        }
        // Title reveal: fades/slides in with the focus spring, layout space reserved (no shift).
        Text(
            m.title, style = Type.CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 9.dp).graphicsLayer {
                val p = anim.value.coerceIn(0f, 1f)
                alpha = p
                translationY = (1f - p) * -6.dp.toPx()
                compositingStrategy = CompositingStrategy.ModulateAlpha
            }
        )
    }
}

@Composable
fun ContinueCard(p: WatchProgress, onClick: () -> Unit, onFocused: (() -> Unit)? = null) {
    val url = p.backdropPath?.let { "https://image.tmdb.org/t/p/w780$it" }
        ?: p.posterPath?.let { "https://image.tmdb.org/t/p/w342$it" }
    val req = rememberImageRequest(url, 220.dp, 124.dp)
    val fraction = p.fraction()
    TvFocusSurface(
        onClick = onClick,
        modifier = Modifier.width(220.dp).aspectRatio(16f / 9f),
        onFocus = if (onFocused == null) null else { f -> if (f) onFocused() }
    ) {
        if (req != null) AsyncImage(req, p.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(CardScrim))
        Column(Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
            Text(p.title, style = Type.CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(p.label() + " · " + p.remainingText(), style = Type.Meta, color = Color(0xFFDDE2EC), maxLines = 1)
        }
        Box(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).drawBehind {
                drawRect(Color(0x40FFFFFF))
                drawRect(Palette.Accent, size = Size(size.width * fraction, size.height))
            }
        )
    }
}

@Composable
fun EpisodeCard(e: EpisodeDto, current: Boolean, onClick: () -> Unit) {
    val req = rememberImageRequest(e.stillUrl, 240.dp, 135.dp)
    Column(Modifier.width(240.dp)) {
        TvFocusSurface(onClick = onClick, modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            if (req != null) AsyncImage(req, e.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(CardScrim))
            Text(
                "E${e.episodeNumber}" + (e.runtime?.let { " · $it min" } ?: "") + (if (current) " · zuletzt" else ""),
                style = Type.Meta, color = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(10.dp)
            )
            if (current) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Palette.Accent))
        }
        Text(
            e.name.ifBlank { "Episode ${e.episodeNumber}" }, style = Type.CardTitle, color = Palette.Sub,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 9.dp)
        )
    }
}

/**
 * Horizontal shelf: centered pivot scrolling, focusRestorer() + a saved per-row FocusRequester
 * ([group]) so D-Pad re-entry and BACK from Details land on the exact card that was left.
 */
@Composable
fun <T> TvRow(
    title: String?,
    items: List<T>,
    key: (T) -> Any,
    contentType: (T) -> Any?,
    group: FocusRequester,
    modifier: Modifier = Modifier,
    spacing: Dp = 18.dp,
    content: @Composable (T) -> Unit
) {
    Column(modifier) {
        if (title != null) Text(title, style = Type.Section, modifier = Modifier.padding(start = Safe.H, bottom = 2.dp))
        val state = rememberLazyListState()
        CompositionLocalProvider(LocalBringIntoViewSpec provides CenterPivot) {
            LazyRow(
                state = state,
                modifier = Modifier.fillMaxWidth().focusRequester(group).focusRestorer(),
                contentPadding = PaddingValues(horizontal = Safe.H, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(spacing)
            ) {
                items(items, key = key, contentType = contentType) { content(it) }
            }
        }
    }
}

/**
 * Two-layer backdrop crossfade (250 ms): the previous image stays until the next one has decoded,
 * then fades in via graphicsLayer alpha with ModulateAlpha (no full-screen offscreen buffer).
 */
@Composable
fun BackdropCrossfade(url: String?, modifier: Modifier = Modifier) {
    var shown by remember { mutableStateOf<String?>(null) }
    val layers = remember(shown, url) { listOfNotNull(shown, url?.takeIf { it != shown }) }
    Box(modifier) {
        layers.forEach { u ->
            key(u) {
                val alpha = remember { Animatable(if (u == shown) 1f else 0f) }
                val scope = rememberCoroutineScope()
                val req = rememberBackdropRequest(u)
                AsyncImage(
                    model = req, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        this.alpha = alpha.value
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                    },
                    onSuccess = {
                        if (u != shown) scope.launch { alpha.animateTo(1f, tween(250)); shown = u }
                    }
                )
            }
        }
    }
}

/** 1280x720 px decode for full-bleed backdrops (Coil crossfade off: [BackdropCrossfade] fades). */
@Composable
private fun rememberBackdropRequest(url: String): ImageRequest {
    val ctx = LocalContext.current
    return remember(url) {
        ImageRequest.Builder(ctx).data(url).size(1280, 720).precision(Precision.INEXACT).crossfade(false).build()
    }
}

@Composable
fun SkeletonRow(cardW: Dp = PosterW, ratio: Float = 2f / 3f, count: Int = 7) {
    val pulse = rememberPulse()
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.padding(start = Safe.H, bottom = 14.dp).width(160.dp).height(18.dp).skeleton(pulse))
        Row(Modifier.padding(start = Safe.H), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            repeat(count) { Box(Modifier.width(cardW).aspectRatio(ratio).skeleton(pulse)) }
        }
    }
}
