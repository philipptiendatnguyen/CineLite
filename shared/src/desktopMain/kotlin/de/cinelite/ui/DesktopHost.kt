package de.cinelite.ui

import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState

/** Windows / macOS window services: real fullscreen, external browser, version from the launcher. */
class DesktopHost(private val window: WindowState, override val versionName: String) : PlatformHost {
    override val kind = HostKind.DESKTOP
    private var restorePlacement = WindowPlacement.Floating

    override fun setFullscreen(on: Boolean) {
        if (on) {
            if (window.placement != WindowPlacement.Fullscreen) restorePlacement = window.placement
            window.placement = WindowPlacement.Fullscreen
        } else {
            window.placement = restorePlacement
        }
    }

    override fun isFullscreen(): Boolean = window.placement == WindowPlacement.Fullscreen
    override fun setPlayerMode(on: Boolean) = Unit
    override fun openExternal(url: String) = openInBrowser(url)
}
