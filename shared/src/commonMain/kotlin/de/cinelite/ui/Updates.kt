package de.cinelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import de.cinelite.core.CineCore
import de.cinelite.core.Update
import de.cinelite.core.UpdateState
import kotlinx.coroutines.launch

/** Hands the installer to the system, or opens the page of the release where an app cannot install anything. */
private suspend fun install(core: CineCore, host: PlatformHost, u: Update) {
    if (!core.updates.installs) host.openExternal(u.page)
    else if (!host.installUpdate(core.updates.installer(u) ?: return)) return
    core.updates.answered(u)
}

/**
 * Asks once per version, on the main pages only: never over a film, a form or another sheet. With a remote it is a
 * sheet of its own, so the focus has one place to be and BACK means later; elsewhere a card that blocks nothing.
 */
@Composable
internal fun UpdatePrompt(core: CineCore, nav: Navigator, over: OverlayState, modifier: Modifier) {
    val offer by core.updates.offer.collectAsState(null)
    val u = offer ?: return
    if (nav.stack.isNotEmpty() || nav.tab == Screen.Search || over.note != null || over.person != null || over.title != null) return
    fun later() { core.updates.answered(u); over.settle() }
    if (LocalUi.current.tv) Sheet(::later, 560.dp, held = true) { Choices(core, u, ::later) { core.updates.answered(u, skip = true); over.settle() } }
    else {
        PlatformBackHandler(true, ::later)
        Column(
            modifier.padding(start = 16.dp, end = 16.dp, bottom = LocalUi.current.bottom).widthIn(max = 560.dp).fillMaxWidth()
                .background(Obsidian.CardHi, PanelShape).border(1.dp, Obsidian.Border, PanelShape)
                // Without a handler a tap beside the buttons would reach the page behind the card.
                .pointerInput(Unit) { }.padding(20.dp),
            Arrangement.spacedBy(12.dp)
        ) { Choices(core, u, ::later) { core.updates.answered(u, skip = true) } }
    }
}

@Composable
private fun Choices(core: CineCore, u: Update, onLater: () -> Unit, onSkip: () -> Unit) {
    val host = LocalHost.current
    val installs = core.updates.installs
    var busy by remember { mutableStateOf(false) }
    Text("CineLite ${u.version} ist da", style = Txt.Section)
    Text(listOfNotNull("Deine Daten bleiben erhalten.", host.updateHint()).joinToString(" "), style = Txt.Body)
    ChipRow(wrap = true) {
        Pill(if (installs) "Installieren" else "Downloadseite öffnen", {
            busy = true
            core.uiScope.launch { try { install(core, host, u) } finally { busy = false } }
        }, kind = PillKind.PRIMARY, enabled = !busy, modifier = Modifier.focusRequester(rememberAutoFocus(LocalUi.current.tv)))
        Pill("Später", onLater)
        Pill("Version überspringen", onSkip)
        if (installs && host.canOpen(u.page)) Pill("Was ist neu?", { host.openExternal(u.page) })
    }
}

/** Switch and one line that always offers the next step: look, fetch, install. */
@Composable
internal fun UpdateRows(core: CineCore) {
    val host = LocalHost.current
    val cfg by core.settings.config.collectAsState()
    val state by core.updates.state.collectAsState()
    val installs = core.updates.installs
    SettingRow("Automatisch aktualisieren", if (installs) "Sucht zweimal am Tag und lädt neue Versionen im Hintergrund" else "Sucht zweimal am Tag nach neuen Versionen", checked = cfg.autoUpdate) {
        core.settings.update { it.copy(autoUpdate = !it.autoUpdate) }
        if (core.settings.value.autoUpdate) core.scope.launch { core.updates.auto() }
    }
    val look = "Nach Updates suchen"
    val (title, value) = when (val s = state) {
        UpdateState.Idle -> look to "Installiert ist Version ${host.versionName}"
        UpdateState.Checking -> look to "Wird gesucht …"
        UpdateState.Current -> look to "Version ${host.versionName} ist aktuell"
        is UpdateState.Failed -> look to s.text
        is UpdateState.Found -> if (installs) "Version ${s.update.version} laden" to "${s.update.size / 1_000_000} MB" else "Downloadseite von Version ${s.update.version} öffnen" to host.updateHint()
        is UpdateState.Loading -> "Version ${s.update.version} wird geladen" to "${s.percent} %"
        is UpdateState.Ready -> "Version ${s.update.version} installieren" to (host.updateHint() ?: "Geladen und geprüft")
    }
    var busy by remember { mutableStateOf(false) }
    fun install(u: Update) {
        if (busy) return
        busy = true
        core.uiScope.launch { try { install(core, host, u) } finally { busy = false } }
    }
    SettingRow(title, value) {
        when (val s = state) {
            is UpdateState.Found -> if (installs) core.updates.load(s.update) else install(s.update)
            is UpdateState.Ready -> install(s.update)
            is UpdateState.Loading, UpdateState.Checking -> Unit
            else -> core.updates.check()
        }
    }
}
