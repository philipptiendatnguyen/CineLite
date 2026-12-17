package de.cinelite.tv

import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import de.cinelite.ui.HostKind
import de.cinelite.ui.PlatformHost

/** Phone/tablet window services: immersive landscape player, external links, TV/touch switch. */
class PhoneHost(private val activity: ComponentActivity) : PlatformHost {
    override val kind = HostKind.ANDROID
    override val versionName: String = BuildConfig.VERSION_NAME
    private var fullscreen = false

    override fun setFullscreen(on: Boolean) {
        fullscreen = on
        val c = WindowInsetsControllerCompat(activity.window, activity.window.decorView)
        if (on) {
            c.hide(WindowInsetsCompat.Type.systemBars())
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun isFullscreen(): Boolean = fullscreen

    override fun setPlayerMode(on: Boolean) {
        activity.requestedOrientation =
            if (on) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (on) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        setFullscreen(on)
    }

    override fun openExternal(url: String) {
        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    override val uiModeSwitch: ((String) -> Unit) = { _ -> activity.recreate() }
}
