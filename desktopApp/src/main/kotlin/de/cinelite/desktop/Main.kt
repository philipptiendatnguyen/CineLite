package de.cinelite.desktop

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import de.cinelite.core.CineCore
import de.cinelite.core.DesktopSecureStore
import de.cinelite.core.LinkClient
import de.cinelite.core.desktopDataDir
import de.cinelite.ui.ChromiumRuntime
import de.cinelite.ui.CineLiteApp
import de.cinelite.ui.DesktopHost
import java.awt.Desktop
import java.awt.Dimension
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent

fun main(args: Array<String>) {
    val dataDir = desktopDataDir()
    val core = CineCore(dataDir, DesktopSecureStore(dataDir))
    Runtime.getRuntime().addShutdownHook(Thread { core.library.flush() })
    // cinelite://setup?...: an argument on Windows and Linux, an event on macOS.
    val link = mutableStateOf(args.firstOrNull()?.let(LinkClient::parseDeepLink))
    runCatching { Desktop.getDesktop().setOpenURIHandler { e -> LinkClient.parseDeepLink(e.uri.toString())?.let { link.value = it } } }
    application {
        val state = rememberWindowState(size = DpSize(1280.dp, 800.dp))
        val host = remember { DesktopHost(state, System.getProperty("cinelite.version") ?: "1.0.0") }
        Window(
            onCloseRequest = {
                core.onAppPause()
                ChromiumRuntime.shutdown()
                exitApplication()
            },
            state = state,
            title = "CineLite",
            icon = painterResource("cinelite.png")
        ) {
            DisposableEffect(window) {
                window.minimumSize = Dimension(760, 520)
                host.awtWindow = window
                // Sync on app open and whenever the window regains focus (desktop "resume").
                val listener = object : WindowAdapter() {
                    override fun windowGainedFocus(e: WindowEvent?) { core.onAppResume() }
                }
                window.addWindowFocusListener(listener)
                onDispose { window.removeWindowFocusListener(listener) }
            }
            CineLiteApp(core, host, link.value)
        }
    }
}
