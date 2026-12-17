package de.cinelite.tv

import android.app.UiModeManager
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import de.cinelite.core.Media
import de.cinelite.ui.CineLiteApp
import de.cinelite.tv.ui.BackChain
import de.cinelite.tv.ui.CatalogScreen
import de.cinelite.tv.ui.CineLiteTheme
import de.cinelite.tv.ui.DetailScreen
import de.cinelite.tv.ui.DetailViewModel
import de.cinelite.tv.ui.ExitDialog
import de.cinelite.tv.ui.FocusMemory
import de.cinelite.tv.ui.HomeScreen
import de.cinelite.tv.ui.LocalBackChain
import de.cinelite.tv.ui.MainViewModel
import de.cinelite.tv.ui.NavFocus
import de.cinelite.tv.ui.SearchScreen
import de.cinelite.tv.ui.SettingsScreen
import de.cinelite.tv.ui.SetupDialog
import de.cinelite.tv.ui.TopNav
import de.cinelite.tv.ui.WatchlistScreen
import de.cinelite.tv.ui.ambient
import de.cinelite.tv.ui.navScrim

class MainActivity : ComponentActivity() {
    private val container get() = (application as App).container

    /** D-Pad UI on TVs/projectors, touch UI on phones & tablets; overridable in Settings. */
    private fun isTvMode(): Boolean = when (container.core.settings.value.uiMode) {
        "tv" -> true
        "touch" -> false
        else -> {
            val ui = getSystemService(UI_MODE_SERVICE) as UiModeManager
            ui.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
                packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
                !packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = container
        if (!isTvMode()) {
            enableEdgeToEdge()
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            val host = PhoneHost(this)
            setContent { CineLiteApp(c.core, host) }
            return
        }
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        setContent {
            CineLiteTheme {
                val vm: MainViewModel = viewModel(factory = MainViewModel.factory(c))
                var hasKey by remember { mutableStateOf(c.keys.get() != null) }
                if (!hasKey) {
                    SetupDialog(
                        onValidate = { c.validateKey(it) },
                        onSaved = { key ->
                            c.keys.set(key)
                            c.onKeyChanged()
                            hasKey = true
                            vm.onKeyChanged()
                        },
                        onDismiss = { finish() },
                        dismissLabel = "Beenden"
                    )
                } else {
                    MainShell(vm, c)
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun MainShell(vm: MainViewModel, c: AppContainer) {
        val nav = rememberNavController()
        val entry by nav.currentBackStackEntryAsState()
        val route = entry?.destination?.route ?: "start"
        val isDetail = route.startsWith("detail")
        val navFocus = remember { NavFocus() }
        val chain = remember { BackChain() }
        val focusManager = LocalFocusManager.current
        var exitAsk by remember { mutableStateOf(false) }
        val openDetail: (Media) -> Unit = { nav.navigate("detail/${it.type}/${it.id}") }
        val goTab: (String) -> Unit = { r ->
            if (r == route) {
                focusManager.moveFocus(FocusDirection.Down)
            } else {
                nav.navigate(r) {
                    popUpTo("start") { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            }
        }

        CompositionLocalProvider(LocalBackChain provides chain) {
            Box(if (route == "start" || isDetail) Modifier.fillMaxSize() else Modifier.fillMaxSize().ambient()) {
                NavHost(
                    nav, startDestination = "start", modifier = Modifier.fillMaxSize(),
                    enterTransition = { fadeIn(tween(180)) },
                    exitTransition = { fadeOut(tween(110)) },
                    popEnterTransition = { fadeIn(tween(180)) },
                    popExitTransition = { fadeOut(tween(110)) }
                ) {
                    composable("start") { HomeScreen(vm, openDetail) }
                    composable("movies") {
                        CatalogScreen("Filme", "movies", vm.movies, { vm.loadMovies(true) }, { vm.loadMovies(false) }, openDetail)
                    }
                    composable("series") {
                        CatalogScreen("Serien", "series", vm.series, { vm.loadSeries(true) }, { vm.loadSeries(false) }, openDetail)
                    }
                    composable("anime") {
                        CatalogScreen("Anime", "anime", vm.anime, { vm.loadAnime(true) }, { vm.loadAnime(false) }, openDetail)
                    }
                    composable("search") { SearchScreen(vm, openDetail) }
                    composable("watchlist") { WatchlistScreen(vm, openDetail) }
                    composable("settings") { SettingsScreen(c, { vm.onKeyChanged() }, { recreate() }) }
                    composable(
                        "detail/{type}/{id}",
                        arguments = listOf(
                            navArgument("type") { type = NavType.StringType },
                            navArgument("id") { type = NavType.LongType }
                        )
                    ) { back ->
                        val type = back.arguments?.getString("type") ?: "movie"
                        val id = back.arguments?.getLong("id") ?: 0L
                        val dvm: DetailViewModel = viewModel(
                            key = "d_${type}_$id",
                            factory = DetailViewModel.factory(c, type, id)
                        )
                        DetailScreen(dvm) { nav.popBackStack() }
                    }
                }
                AnimatedVisibility(!isDetail, enter = fadeIn(tween(180)), exit = fadeOut(tween(110))) {
                    Box(Modifier.fillMaxWidth()) {
                        if (route != "start") Box(Modifier.fillMaxWidth().height(110.dp).navScrim())
                        TopNav(route, navFocus, goTab)
                    }
                }
            }
        }

        // Single activity BACK handler (composed after NavHost -> takes precedence over it):
        // modal/screen steps -> close Details -> jump to nav pill -> back to Home -> exit dialog.
        BackHandler {
            when {
                chain.handle() -> Unit
                isDetail -> nav.popBackStack()
                !navFocus.hasFocus -> runCatching { navFocus.group.requestFocus() }
                route != "start" -> {
                    FocusMemory.keepNavFocus = true
                    nav.popBackStack("start", false)
                    runCatching { navFocus.tabs.getValue("start").requestFocus() }
                }
                else -> exitAsk = true
            }
        }
        if (exitAsk) ExitDialog(onExit = { finish() }, onDismiss = { exitAsk = false })
    }

    override fun onResume() {
        super.onResume()
        container.core.sync.onAppResume()
    }

    override fun onStop() {
        container.core.library.flush()
        super.onStop()
    }
}
