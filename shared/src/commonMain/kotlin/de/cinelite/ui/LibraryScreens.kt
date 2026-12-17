package de.cinelite.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.cinelite.core.CineCore
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged

private fun gridColumns(compact: Boolean) = GridCells.Adaptive(if (compact) 108.dp else 150.dp)

@Composable
fun CatalogScreen(model: CatalogModel, nav: Navigator, compact: Boolean) {
    LaunchedEffect(model) { model.ensureLoaded() }
    val state = rememberLazyGridState()
    val nearEnd by remember {
        derivedStateOf {
            val info = state.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 12
        }
    }
    LaunchedEffect(nearEnd) { if (nearEnd && model.canLoadMore) model.loadMore() }
    val side = if (compact) 16.dp else 48.dp

    if (model.items.isEmpty() && model.error != null) {
        CenterMessage(model.error!!, "Erneut versuchen") { model.loadMore() }
        return
    }
    LazyVerticalGrid(
        columns = gridColumns(compact),
        state = state,
        contentPadding = PaddingValues(start = side, end = side, top = 8.dp, bottom = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        header(model.kind.title)
        items(model.items, key = { it.key }, contentType = { "poster" }) { m ->
            PosterCard(m, onClick = { nav.push(Screen.Detail(m)) }, width = null)
        }
        if (model.loading) item(key = "loading", span = { GridItemSpan(maxLineSpan) }, contentType = "footer") {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp)) }
        }
    }
}

private fun LazyGridScope.header(title: String) {
    item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
        Text(title, style = Txt.Title, modifier = Modifier.padding(bottom = 4.dp))
    }
}

@Composable
fun SearchScreen(model: SearchModel, nav: Navigator, compact: Boolean, focus: FocusRequester) {
    LaunchedEffect(model) {
        snapshotFlow { model.query }.debounce(350).distinctUntilChanged().collect { model.search(it) }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val fm = LocalFocusManager.current
    val side = if (compact) 16.dp else 48.dp
    LazyVerticalGrid(
        columns = gridColumns(compact),
        contentPadding = PaddingValues(start = side, end = side, top = 8.dp, bottom = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item(key = "field", span = { GridItemSpan(maxLineSpan) }, contentType = "field") {
            OutlinedTextField(
                value = model.query,
                onValueChange = { model.query = it },
                placeholder = { Text("Filme, Serien, Anime …", style = Txt.Body) },
                leadingIcon = { Icon(Icons.Filled.Search, null, tint = Obsidian.Sub) },
                trailingIcon = {
                    if (model.query.isNotEmpty()) Icon(
                        Icons.Filled.Close, "Leeren", tint = Obsidian.Sub,
                        modifier = Modifier.clickable { model.query = "" }
                    )
                },
                singleLine = true,
                shape = PillShape,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onSearch = { model.search(model.query); fm.clearFocus() }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Obsidian.Glass, unfocusedContainerColor = Obsidian.Glass,
                    focusedBorderColor = LocalAccent.current, unfocusedBorderColor = Obsidian.Border,
                    focusedTextColor = Obsidian.Text, unfocusedTextColor = Obsidian.Text, cursorColor = LocalAccent.current
                ),
                textStyle = Txt.Body.copy(color = Obsidian.Text),
                modifier = Modifier.fillMaxWidth().focusRequester(focus)
            )
        }
        when {
            model.loading && model.results.isEmpty() -> item(key = "l", span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp)) }
            }
            model.error != null -> item(key = "e", span = { GridItemSpan(maxLineSpan) }) {
                Text(model.error!!, style = Txt.Body, modifier = Modifier.padding(16.dp))
            }
            model.query.trim().length >= 2 && model.results.isEmpty() && !model.loading ->
                item(key = "none", span = { GridItemSpan(maxLineSpan) }) {
                    Text("Keine Treffer für „${model.query.trim()}“.", style = Txt.Body, modifier = Modifier.padding(16.dp))
                }
        }
        items(model.results, key = { it.key }, contentType = { "poster" }) { m ->
            PosterCard(m, onClick = { nav.push(Screen.Detail(m)) }, width = null)
        }
    }
}

@Composable
fun WatchlistScreen(core: CineCore, nav: Navigator, compact: Boolean) {
    val list by core.library.watchlist.collectAsState(emptyList())
    val history by core.library.history.collectAsState(emptyList())
    val side = if (compact) 16.dp else 48.dp
    if (list.isEmpty() && history.isEmpty()) {
        CenterMessage("Noch nichts gemerkt. Über „+“ landen Titel hier – synchron auf allen Geräten.")
        return
    }
    LazyVerticalGrid(
        columns = gridColumns(compact),
        contentPadding = PaddingValues(start = side, end = side, top = 8.dp, bottom = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        if (list.isNotEmpty()) {
            header("Merkliste")
            items(list, key = { "w:" + it.key }, contentType = { "poster" }) { m ->
                PosterCard(m, onClick = { nav.push(Screen.Detail(m)) }, width = null)
            }
        }
        if (history.isNotEmpty()) {
            item(key = "hist", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
                Text("Verlauf", style = Txt.Title, modifier = Modifier.padding(top = 16.dp, bottom = 4.dp))
            }
            items(history.take(60), key = { "h:" + it.media.key }, span = { GridItemSpan(maxLineSpan) }, contentType = { "history" }) { h ->
                Row(
                    Modifier.fillMaxWidth().glass(CardShape).clickable { nav.push(Screen.Detail(h.media)) }.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Img(h.media.posterUrl, Modifier.width(40.dp).height(60.dp).then(Modifier.glass(CardShape)), 92, 138)
                    Column(Modifier.weight(1f)) {
                        Text(h.media.title, style = Txt.CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val ep = if (h.season != null) "S${h.season} E${h.episode ?: 1} · " else ""
                        Text(ep + relativeTime(h.watchedAt), style = Txt.Meta)
                    }
                    Icon(
                        Icons.Filled.Close, "Aus Verlauf entfernen", tint = Obsidian.Dim,
                        modifier = Modifier.size(32.dp).clickable { core.library.removeHistory(h.media.key) }.padding(6.dp)
                    )
                }
            }
        }
        item(key = "pad", span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(8.dp)) }
    }
}

fun relativeTime(at: Long): String {
    val d = (de.cinelite.core.nowMillis() - at).coerceAtLeast(0) / 1000
    return when {
        d < 60 -> "gerade eben"
        d < 3600 -> "vor ${d / 60} Min."
        d < 86_400 -> "vor ${d / 3600} Std."
        d < 86_400 * 30 -> "vor ${d / 86_400} Tagen"
        else -> "vor ${d / (86_400 * 30)} Monaten"
    }
}
