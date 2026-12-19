package de.cinelite.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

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
fun CineRoot(core: CineCore, host: PlatformHost, paint: Boolean = true, content: @Composable () -> Unit) {
    val accent by core.accentFlow.collectAsState(core.accentHex())
    val fresh by core.episodes.fresh.collectAsState()
    val cfg by core.settings.config.collectAsState()
    CineTheme(accentColor(accent)) {
        CompositionLocalProvider(LocalHost provides host, LocalFresh provides fresh.keys, LocalContentColor provides Obsidian.Text) {
            // Android TV passes paint = false: its window is the canvas already, and painting it twice costs a full screen of pixels.
            Box(Modifier.fillMaxSize().then(if (paint) Modifier.background(Obsidian.Bg) else Modifier)) {
                content()
                DimOverlay(cfg.dim, cfg.warm)
            }
        }
    }
}

/** Setup first, then "Wer schaut?", then the app. */
@Composable
fun Gate(core: CineCore, link: Pair<String, String>?, content: @Composable () -> Unit) {
    var hasKey by remember { mutableStateOf(core.ready()) }
    var asked by remember { mutableStateOf(!core.settings.value.askProfile || core.library.doc.value.profiles.count { !it.value.deleted } < 2) }
    var offered by remember(link) { mutableStateOf(link) }
    // The remembered answer may be wrong, for example after the key file was lost.
    LaunchedEffect(Unit) { if (hasKey) hasKey = withContext(Dispatchers.Default) { core.verifyKey() } }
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
        val page = remember { PageFocus() }
        SideEffect { nav.page = page }
        // On TV the page is simply there; a fade would put the whole screen through an off-screen layer.
        val tv = LocalUi.current.tv
        val alpha = remember { Animatable(if (tv) 1f else 0f) }
        LaunchedEffect(Unit) { alpha.animateTo(1f, Tokens.Motion.fade) }
        Box(Modifier.fillMaxSize().then(if (tv) Modifier.pageFocus(page) else Modifier.graphicsLayer { this.alpha = alpha.value })) {
            CompositionLocalProvider(LocalPageFocus provides page) { holder.SaveableStateProvider(s.id) {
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
            } }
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
        Box(Modifier.fillMaxSize().onPreviewKeyEvent { e ->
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
fun Wordmark() = Text("CINELITE", style = Txt.Wordmark, maxLines = 1, softWrap = false)

private val TopFade = Brush.verticalGradient(listOf(Obsidian.Bg.copy(alpha = 0.9f), Color.Transparent))

@Composable
private fun TopNav(nav: Navigator, modifier: Modifier) = BoxWithConstraints(
    modifier.fillMaxWidth().background(TopFade)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
        .padding(horizontal = 48.dp, vertical = 16.dp)
) { NavBar(nav, sides = maxWidth >= 1000.dp, onOpen = { s -> if (s == Screen.Profiles) nav.push(s) else nav.selectTab(s) }) }

/**
 * Wordmark, one slim bar with every page in it, time and picture format. Shared by desktop and TV; the TV adds
 * focus handling through [group] and [item].
 */
@Composable
fun NavBar(nav: Navigator, sides: Boolean, group: Modifier = Modifier, item: (Screen) -> Modifier = { Modifier }, onOpen: (Screen) -> Unit) {
    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { if (sides) Wordmark() }
        Row(group.fillMaxHeight().glass(PillShape).padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            val tab = nav.tab
            NavItem("Suche", Icons.Filled.Search, true, tab == Screen.Search, item(Screen.Search), field = true) { onOpen(Screen.Search) }
            NavDivider()
            Tabs.forEach { t -> if (t.screen != Screen.Search && t.screen != Screen.Settings) NavItem(t.label, null, true, tab == t.screen, item(t.screen)) { onOpen(t.screen) } }
            NavDivider()
            NavItem("Profile", Icons.Filled.Person, false, false, item(Screen.Profiles)) { onOpen(Screen.Profiles) }
            NavItem("Einstellungen", Icons.Filled.Settings, false, tab == Screen.Settings, item(Screen.Settings)) { onOpen(Screen.Settings) }
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { if (sides) NavStatus() }
    }
}

@Composable
private fun NavDivider() = Box(Modifier.padding(horizontal = 6.dp).size(1.dp, 18.dp).background(Obsidian.Border))

@Composable
private fun NavStatus() {
    val host = LocalHost.current
    val now by produceState(host.clock()) { while (value != null) { delay(60_000 - nowMillis() % 60_000); value = host.clock() } }
    Text(listOfNotNull(now, host.displayFormat).joinToString("  ·  "), style = Txt.Meta, maxLines = 1, softWrap = false)
}

/** Current page: ivory with a gold line on the edge of the bar. Focus: ivory frame. */
@Composable
private fun NavItem(label: String, icon: ImageVector?, text: Boolean, selected: Boolean, modifier: Modifier, field: Boolean = false, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val fg = if (selected || focused || hovered) Obsidian.Text else Obsidian.Sub
    val accent = LocalAccent.current
    Row(
        modifier.fillMaxHeight().drawBehind {
            val inset = Offset(1.5.dp.toPx(), 5.dp.toPx())
            val box = Size(size.width - 2 * inset.x, size.height - 2 * inset.y)
            val r = CornerRadius(box.height / 2)
            if (field) drawRoundRect(Color(0x52000000), inset, box, r)
            if (focused) {
                drawRoundRect(Obsidian.Text, inset, box, r, alpha = 0.14f)
                drawRoundRect(Obsidian.Text, inset, box, r, Stroke(Tokens.Motion.frame.toPx()))
            }
            if (selected) {
                val pad = 10.dp.toPx()
                drawRect(accent, Offset(pad, size.height - 2.dp.toPx()), Size(size.width - 2 * pad, 2.dp.toPx()))
            }
        }.hoverable(interaction).selectable(selected, interaction, indication = null, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (icon != null) Icon(icon, if (text) null else label, tint = fg, modifier = Modifier.size(17.dp))
        if (text) Text(label, style = Txt.NavLabel, color = fg, maxLines = 1, softWrap = false)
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
