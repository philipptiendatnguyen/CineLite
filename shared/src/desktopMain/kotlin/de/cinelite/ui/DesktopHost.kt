package de.cinelite.ui

import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import com.sun.jna.Function
import com.sun.jna.Native
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import de.cinelite.core.DesktopOs
import de.cinelite.core.Updater
import de.cinelite.core.desktopOs
import de.cinelite.core.startUpdateHelper
import java.awt.FileDialog
import java.awt.Frame
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent

/** Windows / macOS window services: real fullscreen, external browser, version from the launcher. */
class DesktopHost(private val window: WindowState, override val versionName: String) : PlatformHost {
    override val kind = HostKind.DESKTOP
    private var restorePlacement = WindowPlacement.Floating

    /** Native window; set by the launcher once it exists. */
    var awtWindow: java.awt.Window? = null
        set(w) {
            field = w
            if (w == null || desktopOs != DesktopOs.WINDOWS) return
            if (w.isDisplayable) darkTitleBar(w)
            else w.addWindowListener(object : WindowAdapter() { override fun windowOpened(e: WindowEvent) = darkTitleBar(w) })
        }
    private var borderless: Borderless? = null

    override fun setFullscreen(on: Boolean) {
        if (on == isFullscreen()) return
        val w = awtWindow?.takeIf { desktopOs == DesktopOs.WINDOWS && it.isDisplayable }
        when {
            on && w != null -> borderless = Borderless(WinDef.HWND(Native.getWindowPointer(w)))
            on -> {
                restorePlacement = window.placement
                window.placement = WindowPlacement.Fullscreen
            }
            borderless != null -> {
                borderless?.restore()
                borderless = null
            }
            else -> window.placement = restorePlacement
        }
    }

    override fun isFullscreen(): Boolean = borderless != null || window.placement == WindowPlacement.Fullscreen
    override fun setPlayerMode(on: Boolean) = Unit
    override fun openExternal(url: String) = openInBrowser(url)
    /** Closes the app the way its window does; set by the launcher. */
    var quit: () -> Unit = {}
    override fun updateHint() = "CineLite startet dabei neu."
    override fun installUpdate(file: String): Boolean = runCatching { startUpdateHelper(file) }.onSuccess { quit() }.onFailure { openExternal(Updater.RELEASES) }.isSuccess

    override fun usedMemoryMb(): Int = Runtime.getRuntime().run { ((totalMemory() - freeMemory()) shr 20).toInt() }
    override fun clock(): String = java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))

    private fun dialog(title: String, mode: Int) = FileDialog(awtWindow as? Frame, title, mode)

    override val pickFiles: (((Map<String, String>) -> Unit) -> Unit) = { result ->
        val d = dialog("Dateien auswählen", FileDialog.LOAD).apply { isMultipleMode = true; isVisible = true }
        result(d.files.mapNotNull { f -> runCatching { f.name to f.readText() }.getOrNull() }.toMap())
    }

    override val saveFile: ((String, String) -> Unit) = { name, text ->
        val d = dialog("Speichern unter", FileDialog.SAVE).apply { file = name; isVisible = true }
        d.files.firstOrNull()?.let { f -> runCatching { f.writeText(text) } }
    }
}

/** Title bar in the app's black: attribute 20 is the dark frame (Windows 10 2004+), 35 the exact colour (Windows 11). */
private fun darkTitleBar(w: java.awt.Window) {
    runCatching {
        val set = Function.getFunction("dwmapi", "DwmSetWindowAttribute")
        val hwnd = WinDef.HWND(Native.getWindowPointer(w))
        // The colour is written blue first.
        listOf(20 to 1, 35 to 0x0C0908).forEach { (attribute, value) -> set.invokeInt(arrayOf(hwnd, attribute, IntByReference(value), 4)) }
    }
}

/**
 * Compose's fullscreen keeps the title bar on Windows. This drops the frame and covers the monitor without
 * recreating the window (which would reload the player); [restore] brings back frame, position and maximized state.
 */
private class Borderless(private val hwnd: WinDef.HWND) {
    private val user32 = User32.INSTANCE
    private val maximized = user32.GetWindowLong(hwnd, WinUser.GWL_STYLE) and WinUser.WS_MAXIMIZE != 0

    init {
        // Leave "maximized" first: a frame change on a maximized window shifts the player by the title bar height.
        if (maximized) user32.ShowWindow(hwnd, WinUser.SW_RESTORE)
    }

    private val style = user32.GetWindowLong(hwnd, WinUser.GWL_STYLE)
    private val placement = WinUser.WINDOWPLACEMENT().also { user32.GetWindowPlacement(hwnd, it) }

    init {
        val monitor = WinUser.MONITORINFO()
        user32.GetMonitorInfo(user32.MonitorFromWindow(hwnd, WinUser.MONITOR_DEFAULTTONEAREST), monitor)
        val r = monitor.rcMonitor
        user32.SetWindowLong(hwnd, WinUser.GWL_STYLE, style and (WinUser.WS_CAPTION or WinUser.WS_THICKFRAME).inv())
        user32.SetWindowPos(hwnd, null, r.left, r.top, r.right - r.left, r.bottom - r.top, WinUser.SWP_NOZORDER or WinUser.SWP_FRAMECHANGED)
    }

    fun restore() {
        user32.SetWindowLong(hwnd, WinUser.GWL_STYLE, style)
        user32.SetWindowPlacement(hwnd, placement)
        user32.SetWindowPos(
            hwnd, null, 0, 0, 0, 0,
            WinUser.SWP_NOMOVE or WinUser.SWP_NOSIZE or WinUser.SWP_NOZORDER or WinUser.SWP_FRAMECHANGED
        )
        if (maximized) user32.ShowWindow(hwnd, WinUser.SW_MAXIMIZE)
    }
}
