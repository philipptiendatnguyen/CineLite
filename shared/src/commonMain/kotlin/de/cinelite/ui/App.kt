package de.cinelite.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil3.compose.setSingletonImageLoaderFactory

import de.cinelite.core.CineCore
import de.cinelite.core.HubId
import de.cinelite.core.PartySync
import de.cinelite.core.PlayTarget
import de.cinelite.core.Quality
import de.cinelite.core.nowMillis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Root of the touch / desktop UI (Android phones and tablets, iOS, Windows, macOS). */
@Composable
fun CineLiteApp(core: CineCore, host: PlatformHost, link: Pair<String, String>? = null, nav: Navigator = remember { Navigator() }) {
    // Android sets its own loader in the application class.
    if (host.kind != HostKind.ANDROID) setSingletonImageLoaderFactory { ctx -> buildImageLoader(ctx, core) }
    CineRoot(core, host) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val compact = maxWidth < 760.dp
            val insets = WindowInsets.safeDrawing.asPaddingValues()
            val top = insets.calculateTopPadding()
            val bottom = insets.calculateBottomPadding()
            val parts = nav.inParts
            val ui = remember(compact, top, bottom, parts) {
                if (compact) UiMetrics(20.dp, top + if (parts) 112.dp else 64.dp, bottom + 88.dp, 112.dp, compact = true, tv = false)
                else UiMetrics(48.dp, top + if (parts) 124.dp else 84.dp, bottom + 40.dp, 152.dp, compact = false, tv = false)
            }
            CompositionLocalProvider(LocalUi provides ui) {
                Gate(core, link) { Shell(core, nav) }
            }
        }
    }
}

/** Theme, services and the evening dimmer, shared by the touch, desktop and TV roots. */
@Composable
fun CineRoot(core: CineCore, host: PlatformHost, paint: () -> Boolean = { true }, content: @Composable () -> Unit) {
    val accent by core.accentFlow.collectAsState(core.accentHex())
    val fresh by core.episodes.fresh.collectAsState()
    val cfg by core.settings.config.collectAsState()
    CineTheme(cfg.theme, accentColor(accent), Quality.of(cfg.quality, host.lowRam)) {
        CompositionLocalProvider(LocalHost provides host, LocalFresh provides fresh.keys) {
            // [paint] is asked while drawing: a TV page with an opaque picture is not painted twice.
            Box(Modifier.fillMaxSize().canvas(paint)) {
                RingHost { content() }
                DimOverlay(cfg.dim, cfg.warm)
                // Clear of the bottom bar of a phone and of the edge a projector cuts off.
                if (cfg.telemetry) Telemetry(Modifier.align(Alignment.BottomEnd).padding(end = 40.dp, bottom = 76.dp))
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

/** The current page. Scroll positions survive a detour, a closed page is forgotten. [above]: the bar that UP leads to (TV). */
@Composable
fun ScreenHost(core: CineCore, nav: Navigator, searchFocus: FocusRequester, above: () -> FocusRequester? = { null }, hub: @Composable (HubId) -> Unit = { HubScreen(core, it, nav) }) {
    val holder = rememberSaveableStateHolder()
    SideEffect { nav.onClosed = { holder.removeState(it) } }
    val cfg by core.settings.config.collectAsState()
    LaunchedEffect(cfg.activeProfile, cfg.lang) { nav.forget() }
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
        if (tv) FocusGuard(page)
        Box(Modifier.fillMaxSize().then(if (tv) Modifier.pageFocus(page, above) else Modifier.graphicsLayer { this.alpha = alpha.value })) {
            CompositionLocalProvider(LocalPageFocus provides page) { holder.SaveableStateProvider(s.id) {
                when (s) {
                    is Screen.Hub -> hub(s.hub)
                    Screen.Categories -> BrowseScreen(core, s, "Kategorien", null, nav)
                    Screen.Watchlist -> WatchlistScreen(core, nav)
                    Screen.Search -> SearchScreen(core, nav, searchFocus)
                    Screen.Settings -> SettingsScreen(core, nav)
                    is Screen.SettingsPage -> SettingsPageScreen(core, s.page, nav)
                    is Screen.Browse -> BrowseScreen(core, s, s.title, s.filter, nav)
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
    val keys = remember { FocusRequester() }
    val ui = LocalUi.current
    val inPlayer = nav.current is Screen.Player
    PlatformBackHandler(nav.canGoBack && !inPlayer) { nav.back() }
    FollowParty(core, nav)
    // Shortcuts only arrive where something has the focus. Not on phones: BACK would first move the focus up to here.
    val desktop = LocalHost.current.kind == HostKind.DESKTOP
    if (desktop) LaunchedEffect(nav.current.id) { if (!inPlayer) runCatching { keys.requestFocus() } }
    fun search() { nav.selectTab(Screen.Search); runCatching { searchFocus.requestFocus() } }
    Overlays(core, nav) {
        Box(Modifier.fillMaxSize().onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown || nav.current is Screen.Player) return@onPreviewKeyEvent false
            when {
                e.key == Key.F && (e.isCtrlPressed || e.isMetaPressed) -> { search(); true }
                e.key == Key.Escape -> nav.back()
                else -> false
            }
        }.onKeyEvent { e ->
            // The typed character, not the key: a text field takes it first, and every keyboard layout has it.
            (e.type == KeyEventType.Unknown && e.utf16CodePoint == '/'.code && nav.current !is Screen.Player).also { if (it) search() }
        }.then(if (desktop) Modifier.focusRequester(keys).focusTarget() else Modifier)) {
            ScreenHost(core, nav, searchFocus)
            when {
                inPlayer -> Unit
                nav.stack.isEmpty() && ui.compact -> {
                    CompactHeader(core, nav, Modifier.align(Alignment.TopCenter))
                    BottomBar(nav, Modifier.align(Alignment.BottomCenter))
                }
                nav.stack.isEmpty() -> TopNav(core, nav, Modifier.align(Alignment.TopCenter))
                nav.current !is Screen.Detail -> Box(Modifier.align(Alignment.TopStart).windowInsetsPadding(WindowInsets.safeDrawing).padding(start = ui.side - 8.dp, top = 12.dp)) {
                    Pill(null, { nav.back() }, Icons.AutoMirrored.Filled.ArrowBack, label = "Zurück")
                }
            }
        }
    }
}

@Composable
fun Wordmark() = Text("CineLite", style = Txt.Wordmark, maxLines = 1, softWrap = false)

/** Stand-in for frosted glass: one tint and a hairline below, no blur. */
fun Modifier.frosted(tint: Float = 0.93f): Modifier = drawBehind {
    if (tint > 0f) drawRect(Obsidian.Bg, alpha = tint)
    drawRect(Obsidian.Border, Offset(0f, size.height - 1f), Size(size.width, 1f))
}

@Composable
private fun TopNav(core: CineCore, nav: Navigator, modifier: Modifier) = BoxWithConstraints(
    modifier.fillMaxWidth().frosted()
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
        .padding(start = 48.dp, end = 48.dp, top = 14.dp, bottom = 10.dp)
) { NavBar(core, nav, sides = maxWidth >= 900.dp) { nav.selectTab(it) } }

/**
 * Two rows: who watches, the main pages, time and search; below them the parts of "Startseite". Shared by desktop
 * and TV, which adds focus handling through [group] ("main", "sub") and [item] ("main-…", "sub-…").
 */
@Composable
fun NavBar(core: CineCore, nav: Navigator, sides: Boolean, group: (String) -> Modifier = { Modifier }, item: (String) -> Modifier = { Modifier }, onOpen: (Screen) -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(group("main").fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                ProfileButton(core, nav, item("main-profile"))
                if (sides) Wordmark()
            }
            MainTabs.forEach { t -> NavItem(t, nav.mainTab == t.screen, item("main-" + t.screen.id)) { onOpen(t.screen) } }
            Row(Modifier.weight(1f), Arrangement.spacedBy(14.dp, Alignment.End), Alignment.CenterVertically) {
                if (sides) NavStatus()
                SearchButton(nav, item("main-" + Screen.Search.id)) { onOpen(Screen.Search) }
            }
        }
        if (nav.inParts) Row(group("sub"), Arrangement.spacedBy(8.dp)) { Parts(nav, item, onOpen) }
    }
}

@Composable
private fun Parts(nav: Navigator, item: (String) -> Modifier = { Modifier }, onOpen: (Screen) -> Unit) =
    SubTabs.forEach { t -> Choice(t.label, nav.tab == t.screen, item("sub-" + t.screen.id), Role.Tab) { onOpen(t.screen) } }

@Composable
private fun NavStatus() {
    val host = LocalHost.current
    val now by produceState(host.clock()) { while (value != null) { delay(60_000 - nowMillis() % 60_000); value = host.clock() } }
    Text(listOfNotNull(now, host.displayFormat).joinToString("  ·  "), style = Txt.Meta, maxLines = 1, softWrap = false)
}

/** Main page: icon and label; the open one is ivory with a line in the accent colour. */
@Composable
private fun NavItem(tab: Tab, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val fg = if (selected || focused || hovered) Obsidian.Text else Obsidian.Sub
    val accent = LocalAccent.current
    Row(
        modifier.height(34.dp).lift(interaction, PillShape, scaleTo = 1f).drawBehind {
            if (selected) drawRect(accent, Offset(18.dp.toPx(), size.height - 2.dp.toPx()), Size(size.width - 36.dp.toPx(), 2.dp.toPx()))
        }.hoverable(interaction).selectable(selected, interaction, indication = null, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 14.dp),
        Arrangement.spacedBy(7.dp), Alignment.CenterVertically
    ) {
        tab.icon?.let { Icon(it, null, tint = fg, modifier = Modifier.size(17.dp)) }
        Text(tab.label, style = Txt.NavLabel, color = fg, maxLines = 1, softWrap = false)
    }
}

/** Round control at the end of the bar. */
@Composable
internal fun RoundButton(label: String, modifier: Modifier = Modifier, fill: Color = Color.Transparent, onClick: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier.size(if (LocalUi.current.compact) 44.dp else 36.dp).lift(interaction, CircleShape, gap = 1.dp).clip(CircleShape).background(fill)
            .hoverable(interaction).clickable(interaction, indication = null, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center, content = content
    )
}

@Composable
private fun SearchButton(nav: Navigator, modifier: Modifier = Modifier, onClick: () -> Unit) = RoundButton("Suche", modifier, Obsidian.CardHi.copy(alpha = 0.7f), onClick) {
    Icon(Icons.Filled.Search, null, tint = if (nav.tab == Screen.Search) LocalAccent.current else Obsidian.Text, modifier = Modifier.size(18.dp))
}

@Composable
private fun CompactHeader(core: CineCore, nav: Navigator, modifier: Modifier) {
    Column(modifier.fillMaxWidth().frosted().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 14.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            ProfileButton(core, nav)
            Wordmark()
            Spacer(Modifier.weight(1f))
            SearchButton(nav) { nav.selectTab(Screen.Search) }
        }
        if (nav.inParts) {
            val at = rememberScrollState()
            // Not all parts fit on a narrow phone: the open one has to be in view.
            LaunchedEffect(nav.tab) { withFrameNanos { }; at.animateScrollTo(if (SubTabs.indexOfFirst { it.screen == nav.tab } > 2) at.maxValue else 0) }
            Row(Modifier.fillMaxWidth().horizontalScroll(at).padding(start = 20.dp, end = 20.dp, bottom = 8.dp), Arrangement.spacedBy(8.dp)) { Parts(nav) { nav.selectTab(it) } }
        }
    }
}

@Composable
private fun BottomBar(nav: Navigator, modifier: Modifier) {
    val accent = LocalAccent.current
    Row(
        modifier.fillMaxWidth().background(Obsidian.Bg).drawBehind { drawRect(Obsidian.Border, size = Size(size.width, 1f)) }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).height(64.dp)
    ) {
        MainTabs.forEach { t ->
            val on = nav.mainTab == t.screen
            Column(
                Modifier.weight(1f).fillMaxHeight().selectable(on, role = Role.Tab) { nav.selectTab(t.screen) },
                Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally
            ) {
                t.icon?.let { Icon(it, null, tint = if (on) accent else Obsidian.Sub, modifier = Modifier.size(22.dp)) }
                Text(t.label, style = Txt.Meta, color = if (on) Obsidian.Text else Obsidian.Sub, maxLines = 1, softWrap = false)
            }
        }
    }
}
