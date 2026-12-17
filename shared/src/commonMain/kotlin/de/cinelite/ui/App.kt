package de.cinelite.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.setSingletonImageLoaderFactory
import de.cinelite.core.CineCore
import de.cinelite.core.Embed
import de.cinelite.core.PrefKeys
import kotlinx.coroutines.launch

/** Root of the touch / desktop UI (Android phones & tablets, iOS, Windows, macOS). */
@Composable
fun CineLiteApp(core: CineCore, host: PlatformHost) {
    setSingletonImageLoaderFactory { ctx -> buildImageLoader(ctx, core) }
    val accentHex by core.accentFlow.collectAsState(core.accentHex())
    CineTheme(accentColor(accentHex)) {
        CompositionLocalProvider(LocalHost provides host) {
            Surface(color = Obsidian.Bg, modifier = Modifier.fillMaxSize()) {
                var hasKey by remember { mutableStateOf(core.tmdbKey() != null) }
                LaunchedEffect(Unit) { core.sync.onAppResume() }
                if (!hasKey) SetupScreen(core) { hasKey = true } else Shell(core)
            }
        }
    }
}

@Composable
private fun Shell(core: CineCore) {
    val scope = rememberCoroutineScope()
    val nav = remember { Navigator() }
    val home = remember { HomeModel(core, scope) }
    val movies = remember { CatalogModel(core, scope, CatalogKind.MOVIES) }
    val series = remember { CatalogModel(core, scope, CatalogKind.SERIES) }
    val anime = remember { CatalogModel(core, scope, CatalogKind.ANIME) }
    val search = remember { SearchModel(core, scope) }
    val searchFocus = remember { FocusRequester() }
    val current = nav.current
    val inPlayer = current is Screen.Player

    PlatformBackHandler(nav.canGoBack && !inPlayer) { nav.back() }

    BoxWithConstraints(
        Modifier.fillMaxSize().onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown || inPlayer) return@onPreviewKeyEvent false
            when {
                e.key == Key.F && (e.isCtrlPressed || e.isMetaPressed) -> { nav.selectTab(Screen.Search); true }
                e.key == Key.Escape -> nav.back()
                else -> false
            }
        }
    ) {
        val compact = maxWidth < 720.dp
        val tabRoot = nav.stack.isEmpty()
        val onPlayMedia: (de.cinelite.core.Media) -> Unit = { m -> nav.push(Screen.Player(resumeTarget(core, m))) }

        Box(Modifier.fillMaxSize().background(Obsidian.Bg)) {
            AnimatedContent(
                targetState = current,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(110)) },
                contentKey = { s -> if (s is Screen.Detail) "d:" + s.media.key else if (s is Screen.Player) "p" else s.toString() },
                label = "screen",
                modifier = Modifier.fillMaxSize()
            ) { s ->
                val topPad = if (s == Screen.Home || s is Screen.Detail || s is Screen.Player) 0.dp else if (compact) 64.dp else 84.dp
                Box(
                    Modifier.fillMaxSize()
                        .then(if (topPad > 0.dp) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)).padding(top = topPad) else Modifier)
                        .then(if (compact && s !is Screen.Player && s !is Screen.Detail) Modifier.padding(bottom = 80.dp) else Modifier)
                ) {
                    when (s) {
                        Screen.Home -> HomeScreen(core, home, nav, compact, onPlayMedia)
                        Screen.Movies -> CatalogScreen(movies, nav, compact)
                        Screen.Series -> CatalogScreen(series, nav, compact)
                        Screen.Anime -> CatalogScreen(anime, nav, compact)
                        Screen.Watchlist -> WatchlistScreen(core, nav, compact)
                        Screen.Search -> SearchScreen(search, nav, compact, searchFocus)
                        Screen.Settings -> SettingsScreen(core, compact)
                        is Screen.Detail -> DetailScreen(core, s.media, nav, compact) { t -> nav.push(Screen.Player(t)) }
                        is Screen.Player -> PlayerScreen(core, s.target, onExit = { nav.back() }, onOpenSettings = { nav.selectTab(Screen.Settings) })
                    }
                }
            }
            if (tabRoot) {
                if (compact) {
                    CompactHeader(nav, Modifier.align(Alignment.TopCenter))
                    BottomBar(nav, Modifier.align(Alignment.BottomCenter))
                } else {
                    TopNav(nav, Modifier.align(Alignment.TopCenter))
                }
            }
        }
    }
}

@Composable
private fun Wordmark() {
    Row(verticalAlignment = Alignment.Bottom) {
        Text("CineLite", style = Txt.Title.copy(fontSize = 22.sp, fontWeight = FontWeight.ExtraBold))
        Text(".", style = Txt.Title.copy(fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, color = LocalAccent.current))
    }
}

@Composable
private fun TopNav(nav: Navigator, modifier: Modifier) {
    Row(
        modifier.fillMaxWidth()
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Obsidian.Bg.copy(alpha = 0.85f), Color.Transparent)))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = 48.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Wordmark()
        Spacer(Modifier.size(28.dp))
        Row(
            Modifier.glass(PillShape).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TabScreens.forEach { s ->
                val icon = when (s) { Screen.Search -> Icons.Filled.Search; Screen.Settings -> Icons.Filled.Settings; else -> null }
                NavTab(s.tabLabel(), icon, nav.tab == s) { nav.selectTab(s) }
            }
        }
    }
}

@Composable
private fun NavTab(label: String, icon: ImageVector?, selected: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg = when {
        selected -> Color.White
        hovered -> Color.White.copy(alpha = 0.12f)
        else -> Color.Transparent
    }
    val fg = if (selected) Obsidian.Bg else Obsidian.Text
    Box(
        Modifier.clip(PillShape).background(bg, PillShape).hoverable(interaction)
            .clickable(interaction, indication = null, onClick = onClick)
            .padding(horizontal = if (icon != null) 12.dp else 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        if (icon != null) Icon(icon, label, tint = fg, modifier = Modifier.size(20.dp))
        else Text(label, style = Txt.Button.copy(color = fg))
    }
}

@Composable
private fun CompactHeader(nav: Navigator, modifier: Modifier) {
    Row(
        modifier.fillMaxWidth()
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Obsidian.Bg.copy(alpha = 0.9f), Color.Transparent)))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Wordmark()
        Spacer(Modifier.weight(1f))
        HeaderIcon(Icons.Filled.Search, "Suche", nav.tab == Screen.Search) { nav.selectTab(Screen.Search) }
        Spacer(Modifier.size(8.dp))
        HeaderIcon(Icons.Filled.Settings, "Einstellungen", nav.tab == Screen.Settings) { nav.selectTab(Screen.Settings) }
    }
}

@Composable
private fun HeaderIcon(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp).clip(CircleShape).glass(CircleShape, if (selected) LocalAccent.current else Obsidian.Glass).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, label, tint = Color.White, modifier = Modifier.size(20.dp)) }
}

@Composable
private fun BottomBar(nav: Navigator, modifier: Modifier) {
    val accent = LocalAccent.current
    val items: List<Triple<Screen, ImageVector, String>> = listOf(
        Triple(Screen.Home, Icons.Filled.Home, "Start"),
        Triple(Screen.Movies, Icons.Filled.PlayArrow, "Filme"),
        Triple(Screen.Series, Icons.Filled.List, "Serien"),
        Triple(Screen.Anime, Icons.Filled.Star, "Anime"),
        Triple(Screen.Watchlist, Icons.Filled.Favorite, "Merkliste")
    )
    NavigationBar(modifier = modifier, containerColor = Obsidian.Glass, tonalElevation = 0.dp) {
        items.forEach { (s, icon, label) ->
            NavigationBarItem(
                selected = nav.tab == s,
                onClick = { nav.selectTab(s) },
                icon = { Icon(icon, label) },
                label = { Text(label, style = Txt.Meta) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = Color.White, selectedTextColor = Obsidian.Text,
                    indicatorColor = accent, unselectedIconColor = Obsidian.Sub, unselectedTextColor = Obsidian.Sub
                )
            )
        }
    }
}

@Composable
private fun SetupScreen(core: CineCore, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf("") }
    var embed by remember { mutableStateOf(core.library.pref(PrefKeys.EMBED_BASE_URL).orEmpty()) }
    var msg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(20.dp).widthIn(max = 560.dp).fillMaxWidth().glass(PanelShape).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Wordmark()
            Text("Willkommen", style = Txt.Title)
            Text("CineLite nutzt die TMDB-API für Katalog und Bilder. Trage deinen kostenlosen v3-API-Key oder v4-Token von themoviedb.org ein.", style = Txt.Body)
            Field(key, { key = it; msg = null }, "TMDB API-Key / Token", secret = true)
            Text("Optional: Embed-Basis-URL deines Players (später in den Einstellungen änderbar, wird synchronisiert).", style = Txt.Body)
            Field(embed, { embed = it }, "https://…")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Pill(if (busy) "Prüfe …" else "Los geht’s", {
                    busy = true
                    scope.launch {
                        if (core.validateKey(key)) {
                            core.setTmdbKey(key)
                            Embed.normalizeBase(embed)?.let { core.library.setPref(PrefKeys.EMBED_BASE_URL, it) }
                            onDone()
                        } else msg = "Der Key wurde von TMDB abgelehnt oder es besteht keine Verbindung."
                        busy = false
                    }
                }, kind = PillKind.PRIMARY, enabled = key.isNotBlank() && !busy)
            }
            msg?.let { Text(it, style = Txt.Body.copy(color = Color(0xFFFF8A8A))) }
            Spacer(Modifier.height(4.dp))
        }
    }
}
