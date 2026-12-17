@file:OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)

package de.cinelite.tv.ui

import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.cinelite.core.Media
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged

private const val GridColumns = 6

/**
 * 6-column poster wall (~129 dp cells at 960 dp): centered vertical pivot, focusRestorer and a saved
 * group requester so BACK from Details returns to the exact poster. Auto-pages near the end.
 */
@Composable
private fun MediaGrid(
    items: List<Media>,
    screen: String,
    onOpen: (Media) -> Unit,
    header: String? = null,
    topPadding: Dp = Safe.ContentTop,
    autoFocusFirst: Boolean = true,
    onNearEnd: (() -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null
) {
    val tag = "grid|$screen"
    val state = rememberLazyGridState()
    val group = remember { FocusRequester() }
    val nearEnd by rememberUpdatedState(onNearEnd)
    if (onNearEnd != null) {
        LaunchedEffect(state) {
            snapshotFlow {
                val info = state.layoutInfo
                (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 2 * GridColumns
            }.distinctUntilChanged().collect { if (it) nearEnd?.invoke() }
        }
    }
    if (FocusMemory.tag == tag) {
        RestoreFocus(tag, group)
    } else if (autoFocusFirst) {
        LaunchedEffect(Unit) { group.requestFocusWhenReady() }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides CenterPivot) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(GridColumns),
            state = state,
            modifier = Modifier.fillMaxSize().focusRequester(group).focusRestorer(),
            contentPadding = PaddingValues(start = Safe.H, end = Safe.H, top = topPadding, bottom = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (header != null) {
                item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
                    Text(header, style = Type.Title, modifier = Modifier.padding(bottom = 6.dp))
                }
            }
            items(items, key = { it.key }, contentType = { "poster" }) { m ->
                PosterCard(
                    m, onClick = { group.rememberCard(tag); onOpen(m) },
                    modifier = Modifier.padding(top = 12.dp), width = null, showRating = true
                )
            }
            if (footer != null) {
                item(key = "footer", span = { GridItemSpan(maxLineSpan) }, contentType = "footer") {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { footer() }
                }
            }
        }
    }
}

@Composable
private fun GridSkeleton(header: Boolean = true) {
    val pulse = rememberPulse()
    Column(
        Modifier.fillMaxSize().padding(start = Safe.H, end = Safe.H, top = Safe.ContentTop),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        if (header) Box(Modifier.width(180.dp).height(28.dp).skeleton(pulse))
        repeat(2) {
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                repeat(GridColumns) { Box(Modifier.weight(1f).aspectRatio(2f / 3f).skeleton(pulse)) }
            }
        }
    }
}

@Composable
private fun EmptyText(text: String) {
    Box(Modifier.fillMaxSize().padding(horizontal = Safe.H, vertical = Safe.V), contentAlignment = Alignment.Center) {
        Text(text, style = Type.Body, textAlign = TextAlign.Center)
    }
}

@Composable
fun CatalogScreen(
    title: String,
    screen: String,
    state: StateFlow<MainViewModel.CatalogState>,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onOpen: (Media) -> Unit
) {
    val s by state.collectAsStateWithLifecycle()
    // Never show a dead screen: first visit (or a previous failure) triggers a load.
    LaunchedEffect(Unit) { if (state.value.items.isEmpty() && !state.value.loading) onRetry() }
    when {
        s.items.isEmpty() && s.error != null -> CenterError(s.error.orEmpty(), onRetry)
        s.items.isEmpty() && s.loading -> GridSkeleton()
        s.items.isEmpty() -> CenterError("Keine Einträge gefunden.", onRetry)
        else -> MediaGrid(
            items = s.items,
            screen = screen,
            onOpen = onOpen,
            header = title,
            autoFocusFirst = !FocusMemory.keepNavFocus,
            onNearEnd = onLoadMore,
            footer = when {
                s.loading -> { { Text("Lädt…", style = Type.Meta) } }
                s.error != null -> { { TvPill("Erneut laden", onLoadMore, icon = Icons.Filled.Refresh) } }
                !s.endReached -> { { TvPill("Mehr laden", onLoadMore) } }
                else -> null
            }
        )
    }
}

@Composable
fun SearchScreen(vm: MainViewModel, onOpen: (Media) -> Unit) {
    val q by vm.query.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()
    val searching by vm.searching.collectAsStateWithLifecycle()
    val searchError by vm.searchError.collectAsStateWithLifecycle()
    val fieldFr = rememberAutoFocus(FocusMemory.tag != "grid|search" && !FocusMemory.keepNavFocus)
    var resultsFocused by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    Column(Modifier.fillMaxSize().padding(top = Safe.ContentTop)) {
        OutlinedTextField(
            value = q,
            onValueChange = vm::onQuery,
            modifier = Modifier.padding(horizontal = Safe.H).fillMaxWidth().focusRequester(fieldFr),
            placeholder = { Text("Filme & Serien suchen…", style = Type.Body) },
            textStyle = TextStyle(fontSize = 18.sp, color = Palette.Text),
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = Palette.Sub) },
            singleLine = true,
            shape = PillShape,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onSearch = {
                keyboard?.hide()
                focusManager.moveFocus(FocusDirection.Down)
            }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = Color.White,
                unfocusedBorderColor = Palette.Border,
                focusedTextColor = Palette.Text,
                unfocusedTextColor = Palette.Text,
                cursorColor = Color.White,
                focusedContainerColor = Palette.GlassTop,
                unfocusedContainerColor = Palette.Glass
            )
        )
        val r = results
        Box(Modifier.fillMaxSize().onFocusChanged { resultsFocused = it.hasFocus }) {
            when {
                searching -> CenterLoading()
                r == null -> EmptyText("Tippe mindestens 2 Zeichen, um TMDB zu durchsuchen.")
                searchError != null -> EmptyText(searchError.orEmpty())
                r.isEmpty() -> EmptyText("Keine Treffer für „$q“.")
                else -> MediaGrid(r, "search", onOpen, topPadding = 8.dp, autoFocusFirst = false)
            }
        }
    }
    // BACK in the results collapses back to the search field before the global BACK chain.
    BackIntercept(resultsFocused) { runCatching { fieldFr.requestFocus() } }
}

@Composable
fun WatchlistScreen(vm: MainViewModel, onOpen: (Media) -> Unit) {
    val list by vm.watchlist.collectAsStateWithLifecycle()
    if (list.isEmpty()) {
        EmptyText("Deine Merkliste ist leer.\nFüge Titel über „Merkliste“ hinzu.")
    } else {
        MediaGrid(list, "watchlist", onOpen, header = "Merkliste", autoFocusFirst = !FocusMemory.keepNavFocus)
    }
}
