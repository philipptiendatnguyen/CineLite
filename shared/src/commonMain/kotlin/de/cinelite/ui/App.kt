package de.cinelite.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import coil3.compose.setSingletonImageLoaderFactory
import de.cinelite.core.BrowseFilter
import de.cinelite.core.CineCore
import de.cinelite.core.HubId
import de.cinelite.core.PartySync
import de.cinelite.core.PlayTarget
import de.cinelite.core.nowMillis

/** Root of the touch / desktop UI (Android phones and tablets, iOS, Windows, macOS). */
@Composable
fun CineLiteApp(core: CineCore, host: PlatformHost, link: Pair<String, String>? = null, nav: Navigator = remember { Navigator() }) {
    val roomy = host.kind != HostKind.ANDROID
    // Android sets its own loader in the application class.
    if (roomy) setSingletonImageLoaderFactory { ctx -> buildImageLoader(ctx, core, memory = 0.25, diskMb = 250) }
    CineRoot(core, host) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val compact = maxWidth < 760.dp
            val insets = WindowInsets.safeDrawing.asPaddingValues()
            val top = insets.calculateTopPadding()
            val bottom = insets.calculateBottomPadding()
            val ui = remember(compact, top, bottom) {
                if (compact) UiMetrics(20.dp, top + 64.dp, bottom + 88.dp, 112.dp, compact = true, tv = false)
                else UiMetrics(48.dp, top + 84.dp, bottom + 40.dp, 152.dp, compact = false, tv = false)
            }
            CompositionLocalProvider(LocalUi provides ui) {
                Gate(core, link) { Shell(core, nav) }
            }
        }
    }
}

/** Theme, services and the evening dimmer, shared by the touch, desktop and TV roots. */
@Composable
fun CineRoot(core: CineCore, host: PlatformHost, content: @Composable () -> Unit) {
    val accent by core.accentFlow.collectAsState(core.accentHex())
    val fresh by core.episodes.fresh.collectAsState()
    val cfg by core.settings.config.collectAsState()
    CineTheme(accentColor(accent)) {
        CompositionLocalProvider(LocalHost provides host, LocalFresh provides fresh.keys) {
            Surface(color = Obsidian.Bg, modifier = Modifier.fillMaxSize()) {
                content()
                DimOverlay(cfg.dim, cfg.warm)
            }
        }
    }
}

/** Setup first, then "Wer schaut?", then the app. */
@Composable
fun Gate(core: CineCore, link: Pair<String, String>?, content: @Composable () -> Unit) {
    var hasKey by remember { mutableStateOf(core.tmdbKey() != null) }
    var asked by remember { mutableStateOf(!core.settings.value.askProfile || core.library.doc.value.profiles.count { !it.value.deleted } < 2) }
    var offered by remember(link) { mutableStateOf(link) }
    when {
        !hasKey || offered != null -> {
            PlatformBackHandler(hasKey) { offered = null }
            OnboardingScreen(core, offered) { hasKey = true; offered = null }
        }
        !asked -> ProfilePicker(core) { asked = true }
        else -> content()
    }
}

/** Opens what the rest of the room just started. */
@Composable
fun FollowParty(core: CineCore, nav: Navigator) {
    val s by core.party.state.collectAsState()
    val room = s
    LaunchedEffect(room?.room, room?.media?.key, room?.season, room?.episode) {
        val m = room?.media ?: return@LaunchedEffect
        if (room.by == core.party.device || nav.current is Screen.Player) return@LaunchedEffect
        nav.play(PlayTarget(m, room.season, room.episode, PartySync.expected(room, nowMillis() - core.party.receivedAt).toLong()))
    }
}

/** The current page. Scroll positions survive a detour, a closed page is forgotten. */
@Composable
fun ScreenHost(core: CineCore, nav: Navigator, searchFocus: FocusRequester, hub: @Composable (HubId) -> Unit = { HubScreen(core, it, nav) }) {
    val holder = rememberSaveableStateHolder()
    SideEffect { nav.onClosed = { holder.removeState(it) } }
    val s = nav.current
    if (s is Screen.Player) {
        key(s.target) { PlayerScreen(core, s.target, onExit = { nav.back() }, onOpenSettings = { nav.replace(Screen.SettingsPage(SettingsId.SOURCES)) }) }
        return
    }
    key(s.id) {
        val alpha = remember { Animatable(0f) }
        LaunchedEffect(Unit) { alpha.animateTo(1f, Tokens.Motion.fade) }
        Box(Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value }) {
            holder.SaveableStateProvider(s.id) {
                when (s) {
                    is Screen.Hub -> hub(s.hub)
                    Screen.Categories -> BrowseScreen(core, s, "Kategorien", BrowseFilter("movie"), editable = true, nav)
                    Screen.Watchlist -> WatchlistScreen(core, nav)
                    Screen.Search -> SearchScreen(core, nav, searchFocus)
                    Screen.Settings -> SettingsScreen(core, nav)
                    is Screen.SettingsPage -> SettingsPageScreen(core, s.page, nav)
                    is Screen.Browse -> BrowseScreen(core, s, s.title, s.filter, editable = false, nav)
                    is Screen.Detail -> DetailScreen(core, s, nav)
                    is Screen.Person -> PersonScreen(core, s, nav)
                    is Screen.Franchise -> FranchiseScreen(core, s, nav)
                    Screen.Roulette -> RouletteScreen(core, nav)
                    Screen.Party -> PartyScreen(core, nav)
                    Screen.Profiles -> ProfilesScreen(core)
                    is Screen.Letterboxd -> LetterboxdScreen(core, s.files, nav)
                    is Screen.Player -> Unit
                }
            }
        }
    }
}

@Composable
private fun Shell(core: CineCore, nav: Navigator) {
    val searchFocus = remember { FocusRequester() }
    val ui = LocalUi.current
    val inPlayer = nav.current is Screen.Player
    PlatformBackHandler(nav.canGoBack && !inPlayer) { nav.back() }
    FollowParty(core, nav)
    CompositionLocalProvider(LocalNav provides nav) {
        Box(Modifier.fillMaxSize().background(Obsidian.Bg).onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown || nav.current is Screen.Player) return@onPreviewKeyEvent false
            when {
                e.key == Key.F && (e.isCtrlPressed || e.isMetaPressed) -> { nav.selectTab(Screen.Search); true }
                e.key == Key.Escape -> nav.back()
                else -> false
            }
        }) {
            ScreenHost(core, nav, searchFocus)
            when {
                inPlayer -> Unit
                nav.stack.isEmpty() && ui.compact -> {
                    CompactHeader(nav, Modifier.align(Alignment.TopCenter))
                    BottomBar(nav, Modifier.align(Alignment.BottomCenter))
                }
                nav.stack.isEmpty() -> TopNav(nav, Modifier.align(Alignment.TopCenter))
                nav.current !is Screen.Detail -> Box(Modifier.align(Alignment.TopStart).windowInsetsPadding(WindowInsets.safeDrawing).padding(start = ui.side - 8.dp, top = 12.dp)) {
                    Pill(null, { nav.back() }, Icons.AutoMirrored.Filled.ArrowBack, label = "Zurück")
                }
            }
        }
    }
}

@Composable
fun Wordmark() = Text("CineLite", style = Txt.Section)

private val TopFade = Brush.verticalGradient(listOf(Obsidian.Bg.copy(alpha = 0.9f), Color.Transparent))

@Composable
private fun TopNav(nav: Navigator, modifier: Modifier) {
    Row(
        modifier.fillMaxWidth().background(TopFade)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = 48.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Wordmark()
        Spacer(Modifier.width(24.dp))
        Tabs.forEach { t ->
            val icon = when (t.screen) { Screen.Search -> Icons.Filled.Search; Screen.Settings -> Icons.Filled.Settings; else -> null }
            if (t.screen == Screen.Search) Spacer(Modifier.weight(1f))
            NavTab(t.label, icon, nav.tab == t.screen) { nav.selectTab(t.screen) }
        }
    }
}

@Composable
private fun NavTab(label: String, icon: ImageVector?, selected: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val fg = if (selected) Obsidian.Bg else if (hovered) Obsidian.Text else Obsidian.Sub
    Box(
        Modifier.clip(PillShape).background(if (selected) Obsidian.Text else Color.Transparent, PillShape).hoverable(interaction)
            .clickable(interaction, indication = null, role = Role.Tab, onClick = onClick)
            .padding(horizontal = if (icon != null) 10.dp else 13.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        if (icon != null) Icon(icon, label, tint = fg, modifier = Modifier.size(20.dp))
        else Text(label, style = Txt.Button, color = fg, maxLines = 1)
    }
}

@Composable
private fun CompactHeader(nav: Navigator, modifier: Modifier) {
    Row(
        modifier.fillMaxWidth().background(TopFade)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(start = 20.dp, end = 10.dp, top = 8.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Wordmark()
        Spacer(Modifier.weight(1f))
        HeaderIcon(Icons.Filled.Search, "Suche", nav.tab == Screen.Search) { nav.selectTab(Screen.Search) }
        HeaderIcon(Icons.Filled.Settings, "Einstellungen", nav.tab == Screen.Settings) { nav.selectTab(Screen.Settings) }
    }
}

@Composable
private fun HeaderIcon(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(PillShape).clickable(role = Role.Tab, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, label, tint = if (selected) LocalAccent.current else Obsidian.Text, modifier = Modifier.size(22.dp))
    }
}

private val BottomItems: List<Triple<Screen, ImageVector, String>> = listOf(
    Triple(Screen.Home, Icons.Filled.Home, "Start"), Triple(Screen.Hub(HubId.MOVIES), Glyphs.Movie, "Filme"),
    Triple(Screen.Hub(HubId.SERIES), Glyphs.Tv, "Serien"), Triple(Screen.Hub(HubId.ANIME), Icons.Filled.Star, "Anime"),
    Triple(Screen.Categories, Glyphs.Grid, "Kategorien"), Triple(Screen.Watchlist, Glyphs.Bookmark, "Watchlist")
)

@Composable
private fun BottomBar(nav: Navigator, modifier: Modifier) {
    val accent = LocalAccent.current
    Row(
        modifier.fillMaxWidth().background(Obsidian.Bg)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).height(64.dp)
    ) {
        BottomItems.forEach { (s, icon, label) ->
            val on = nav.tab == s
            Column(
                Modifier.weight(1f).fillMaxHeight().clickable(role = Role.Tab) { nav.selectTab(s) },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
            ) {
                Icon(icon, null, tint = if (on) accent else Obsidian.Sub, modifier = Modifier.size(22.dp))
                Text(label, style = Txt.Meta, color = if (on) Obsidian.Text else Obsidian.Sub, maxLines = 1, softWrap = false)
            }
        }
    }
}
