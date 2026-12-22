package de.cinelite.tv

import android.app.UiModeManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import de.cinelite.core.LinkClient
import de.cinelite.core.toMedia
import de.cinelite.tv.player.PlayerActivity
import de.cinelite.tv.ui.TvApp
import de.cinelite.tv.ui.tvNavigator
import de.cinelite.ui.CineLiteApp
import de.cinelite.ui.Navigator
import de.cinelite.ui.Screen
import de.cinelite.ui.resumeTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val core get() = (application as App).core
    private lateinit var nav: Navigator
    private val setupLink = mutableStateOf<Pair<String, String>?>(null)

    /** D-pad UI on TVs and projectors, touch UI on phones and tablets; can be changed in the settings. */
    private fun isTvMode(): Boolean = when (core.settings.value.uiMode) {
        "tv" -> true
        "touch" -> false
        else -> isTelevision(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val host = AndroidHost(this)
        val tv = isTvMode()
        nav = if (tv) tvNavigator { t -> startActivity(PlayerActivity.newIntent(this, t)) } else Navigator()
        setupLink.value = intent.dataString?.let(LinkClient::parseDeepLink)
        if (savedInstanceState == null) openLink(intent)
        if (tv) {
            window.setBackgroundDrawable(null)   // the page paints every pixel itself
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            setContent { TvApp(core, host, nav, setupLink.value, ::finish) }
        } else {
            // The app is dark even if the phone is not: light clock and battery in both cases.
            SystemBarStyle.dark(Color.TRANSPARENT).let { enableEdgeToEdge(it, it) }
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            setContent { CineLiteApp(core, host, setupLink.value, nav) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.dataString?.let(LinkClient::parseDeepLink)?.let { setupLink.value = it }
        openLink(intent)
    }

    /** `cinelite://play/tv/123` and `cinelite://title/tv/123`, used by the launcher rows and notifications. */
    private fun openLink(intent: Intent?) {
        val uri: Uri = intent?.data?.takeIf { it.scheme == "cinelite" && (it.host == "play" || it.host == "title") } ?: return
        val type = uri.pathSegments.getOrNull(0)?.takeIf { it == "movie" || it == "tv" } ?: return
        val id = uri.pathSegments.getOrNull(1)?.toLongOrNull() ?: return
        CoroutineScope(Job() + Dispatchers.Main).launch {
            val m = (if (type == "tv") core.repo.tv(id).map { it.toMedia() } else core.repo.movie(id).map { it.toMedia() }).getOrNull()
                ?: core.library.progressNow().firstOrNull { it.type == type && it.tmdbId == id }?.toMedia()
                ?: core.library.watchlistNow().firstOrNull { it.type == type && it.id == id } ?: return@launch
            nav.push(Screen.Detail(m))
            if (uri.host == "play") nav.play(resumeTarget(core, m))
        }
    }

    override fun onResume() {
        super.onResume()
        core.onAppResume()
    }

    override fun onStop() {
        core.onAppPause()
        LauncherRows.update(this, core)
        super.onStop()
    }

    companion object {
        fun isTelevision(ctx: android.content.Context): Boolean {
            val ui = ctx.getSystemService(UI_MODE_SERVICE) as UiModeManager
            return ui.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
                ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
                !ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
        }
    }
}
