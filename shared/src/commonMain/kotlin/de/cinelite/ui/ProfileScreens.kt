@file:OptIn(ExperimentalLayoutApi::class)

package de.cinelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import de.cinelite.core.CineCore
import de.cinelite.core.Profile
import de.cinelite.core.Profiles
import de.cinelite.core.ThemeId
import kotlinx.coroutines.launch

/** "Wer schaut?" Shown at launch; BACK or Esc keeps the last profile. */
@Composable
fun ProfilePicker(core: CineCore, onDone: () -> Unit) {
    val ui = LocalUi.current
    val profiles by core.library.profiles.collectAsState(Profiles.list(core.library.doc.value))
    val active by core.library.active.collectAsState()
    var ask by remember { mutableStateOf<Profile?>(null) }
    PlatformBackHandler(true, onDone)
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = ui.side),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(36.dp, Alignment.CenterVertically)
    ) {
        Text("Wer schaut?", style = Txt.Title)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            profiles.forEach { p ->
                val size = if (ui.compact) 88.dp else 116.dp
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.width(size + 16.dp)) {
                    Tile(
                        { if (p.locked && p.id != active) ask = p else { core.selectProfile(p.id); onDone() } },
                        if (p.id == active) Modifier.firstFocus() else Modifier, CircleShape, Color.Transparent
                    ) { Avatar(p.name, p.avatar, size) }
                    Text(p.name, style = Txt.Button, textAlign = TextAlign.Center, maxLines = 1)
                    if (p.locked) Text("PIN", style = Txt.Meta, color = Obsidian.Dim)
                }
            }
        }
        Pill("Beim Start nicht mehr fragen", { core.settings.update { it.copy(askProfile = false) }; onDone() })
    }
    ask?.let { p -> PinSheet(p.name, { ask = null }) { pin -> unlock(core, p, pin).also { ok -> if (ok) { ask = null; onDone() } } } }
}

private fun unlock(core: CineCore, p: Profile, pin: String): Boolean =
    Profiles.pinMatches(core.library.doc.value, p.id, pin).also { if (it) core.selectProfile(p.id) }

/** Who is watching, at the left end of the bar; opens a short list to change that. */
@Composable
fun ProfileButton(core: CineCore, nav: Navigator, modifier: Modifier = Modifier) {
    val me by core.library.activeProfile.collectAsState(core.library.activeProfileNow())
    var open by remember { mutableStateOf(false) }
    Box {
        RoundButton("Profil: ${me.name}", modifier, onClick = { open = true }) { Avatar(me.name, me.avatar, if (LocalUi.current.compact) 34.dp else 28.dp) }
        if (open) ProfileMenu(core, nav) { open = false }
    }
}

@Composable
private fun ProfileMenu(core: CineCore, nav: Navigator, onClose: () -> Unit) {
    val ui = LocalUi.current
    val profiles by core.library.profiles.collectAsState(Profiles.list(core.library.doc.value))
    val active by core.library.active.collectAsState()
    var ask by remember { mutableStateOf<Profile?>(null) }
    fun changed() {
        onClose()
        nav.forget()
        if (nav.tab != Screen.Home || nav.stack.isNotEmpty()) nav.selectTab(Screen.Home)
    }
    val below = with(LocalDensity.current) { 46.dp.roundToPx() }
    Popup(offset = IntOffset(0, below), onDismissRequest = onClose, properties = PopupProperties(focusable = true)) {
        RingHost {
            Column(Modifier.width(300.dp).background(Obsidian.Card, PanelShape).border(1.dp, Obsidian.Border, PanelShape).padding(10.dp)) {
                profiles.forEach { p ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Avatar(p.name, p.avatar, 34.dp)
                        SettingRow(
                            p.name, if (p.locked) "mit PIN" else null, if (p.id == active) Modifier.weight(1f).focusRequester(rememberAutoFocus(ui.tv)) else Modifier.weight(1f),
                            checked = if (p.id == active) true else null
                        ) { if (p.id == active) onClose() else if (p.locked) ask = p else { core.selectProfile(p.id); changed() } }
                    }
                }
                SettingRow("Profile verwalten") { onClose(); nav.push(Screen.Profiles) }
            }
        }
    }
    ask?.let { p -> PinSheet(p.name, { ask = null }) { pin -> unlock(core, p, pin).also { if (it) changed() } } }
}

/** Number pad, so a remote control can enter a PIN without the on-screen keyboard. */
@Composable
fun PinSheet(title: String, onDismiss: () -> Unit, onPin: (String) -> Boolean) = Sheet(onDismiss, 340.dp) {
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    Text(title, style = Txt.Section)
    Row(Modifier.align(Alignment.CenterHorizontally), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        repeat(4) { i ->
            Box(Modifier.size(14.dp).clip(CircleShape).background(if (i < pin.length) Obsidian.Text else Color.Transparent).border(1.5.dp, Obsidian.Sub, CircleShape))
        }
    }
    Text(if (wrong) "Falsche PIN" else "4 Ziffern", style = Txt.Meta, color = if (wrong) Obsidian.Alert else Obsidian.Dim, modifier = Modifier.align(Alignment.CenterHorizontally))
    fun type(d: Char) {
        wrong = false
        pin += d
        if (pin.length == 4) { if (!onPin(pin)) wrong = true; pin = "" }
    }
    val first = rememberAutoFocus(LocalUi.current.tv)
    listOf("123", "456", "789", " 0<").forEach { line ->
        Row(Modifier.align(Alignment.CenterHorizontally), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            line.forEach { c ->
                val m = Modifier.width(72.dp).height(52.dp)
                when (c) {
                    ' ' -> Spacer(m)
                    '<' -> Tile({ pin = pin.dropLast(1) }, m, fill = Obsidian.CardHi) { Text("Zurück", style = Txt.Meta, modifier = Modifier.align(Alignment.Center)) }
                    else -> Tile({ type(c) }, if (c == '1') m.focusRequester(first) else m, fill = Obsidian.CardHi) { Text("$c", style = Txt.Section, modifier = Modifier.align(Alignment.Center)) }
                }
            }
        }
    }
}

/** Add, rename, colour, lock and delete profiles; also switches between them. */
@Composable
fun ProfilesScreen(core: CineCore) {
    val profiles by core.library.profiles.collectAsState(emptyList())
    val active by core.library.active.collectAsState()
    val cfg by core.settings.config.collectAsState()
    var edit by remember { mutableStateOf<Profile?>(null) }
    var ask by remember { mutableStateOf<Pair<Profile, () -> Unit>?>(null) }
    // Whoever knows the PIN may use or change the profile; nobody else.
    fun guarded(p: Profile, action: () -> Unit) { if (p.locked && p.id != active) ask = p to action else action() }
    ScrollPage("Profile") {
        profiles.forEachIndexed { i, p ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Avatar(p.name, p.avatar, 44.dp)
                SettingRow(
                    p.name, listOfNotNull(if (p.id == active) "Aktiv" else null, "${core.library.watchlistNow(p.id).size} auf der Liste", if (p.locked) "mit PIN" else null).joinToString("  ·  "),
                    Modifier.weight(1f).then(if (i == 0) Modifier.firstFocus() else Modifier)
                ) { guarded(p) { if (p.id == active) edit = p else core.selectProfile(p.id) } }
                val change = { guarded(p) { edit = p } }
                if (LocalUi.current.compact) Pill(null, change, Icons.Filled.Edit, label = "${p.name} bearbeiten") else Pill("Bearbeiten", change)
            }
        }
        Pill("Neues Profil", { edit = Profile(Profiles.newId(), "", profiles.size, null, false) }, Icons.Filled.Add)
        SettingRow("Beim Start fragen, wer schaut", checked = cfg.askProfile) { core.settings.update { it.copy(askProfile = !it.askProfile) } }
    }
    ask?.let { (p, action) -> PinSheet(p.name, { ask = null }) { pin -> Profiles.pinMatches(core.library.doc.value, p.id, pin).also { if (it) { ask = null; action() } } } }
    edit?.let { p -> ProfileSheet(core, p, isNew = profiles.none { it.id == p.id }) { edit = null } }
}

@Composable
private fun ProfileSheet(core: CineCore, p: Profile, isNew: Boolean, onClose: () -> Unit) {
    var name by remember { mutableStateOf(p.name) }
    var tone by remember { mutableIntStateOf(p.avatar) }
    var accent by remember { mutableStateOf(p.accent) }
    var pin by remember { mutableStateOf<String?>(null) }
    var askPin by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var askMain by remember { mutableStateOf(false) }
    val locked = if (pin == null) p.locked else pin!!.isNotEmpty()
    val gap = Arrangement.spacedBy(10.dp)
    Sheet(onClose, 520.dp) {
        Text(if (isNew) "Neues Profil" else "Profil bearbeiten", style = Txt.Section)
        Field(name, { name = it.take(24) }, "Name")
        FlowRow(horizontalArrangement = gap, verticalArrangement = gap) {
            repeat(AvatarCount) { i ->
                Tile({ tone = i }, shape = CircleShape, fill = Color.Transparent) {
                    Avatar(name.ifBlank { "?" }, i, 44.dp)
                    if (i == tone.mod(AvatarCount)) Box(Modifier.size(44.dp).border(2.dp, Obsidian.Text, CircleShape))
                }
            }
        }
        Text("Akzentfarbe", style = Txt.Meta)
        AccentRow(accent, core.settings.value.theme) { accent = if (accent == it) null else it }
        FlowRow(horizontalArrangement = gap, verticalArrangement = gap) {
            Pill(if (locked) "PIN ändern" else "PIN festlegen", { askPin = true })
            if (locked) Pill("PIN entfernen", { pin = "" })
            if (!isNew && p.id != Profiles.MAIN) Pill("Löschen", { confirm = true })
        }
        Row(horizontalArrangement = gap) {
            Pill("Abbrechen", onClose)
            Pill("Speichern", { core.library.saveProfile(p.id, name, tone, accent, pin); onClose() }, kind = PillKind.PRIMARY, enabled = name.isNotBlank())
        }
    }
    if (askPin) PinSheet("Neue PIN", { askPin = false }) { pin = it; askPin = false; true }
    if (confirm) ConfirmSheet("${p.name} löschen?", "Watchlist, Verlauf und Fortschritt dieses Profils werden entfernt. Ein Sicherungspunkt wird vorher angelegt.", "Löschen", { confirm = false }) {
        if (core.deleteProfile(p.id)) onClose() else askMain = true
    }
    if (askMain) PinSheet(Profiles.list(core.library.doc.value).first().name, { askMain = false }) { pin -> core.deleteProfile(p.id, pin).also { if (it) onClose() } }
}

@Composable
fun AccentRow(selected: String?, theme: ThemeId, onPick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        CineCore.ACCENTS.forEach { hex ->
            Tile({ onPick(hex) }, Modifier.size(36.dp), CircleShape, accentColor(if (hex == CineCore.DEFAULT_ACCENT) theme.accent else hex)) {
                if (hex == selected) Icon(Icons.Filled.Check, "Gewählt", tint = Obsidian.Bg, modifier = Modifier.align(Alignment.Center).size(18.dp))
            }
        }
    }
}

/** Watch party: a 4-character room, who is ready, and what is playing. Nothing else. */
@Composable
fun PartyScreen(core: CineCore, nav: Navigator) {
    val scope = rememberCoroutineScope()
    val state by core.party.state.collectAsState()
    val error by core.party.error.collectAsState()
    val cfg by core.settings.config.collectAsState()
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val name = core.library.activeProfileNow().name
    ScrollPage("Gemeinsam schauen") {
        val s = state
        when {
            cfg.serverUrl.isBlank() -> {
                Text("Für einen gemeinsamen Raum wird dein eigener Sync-Server gebraucht. Er hält alle Geräte auf derselben Sekunde.", style = Txt.Body)
                Pill("Sync-Server einrichten", { nav.push(Screen.SettingsPage(SettingsId.SYNC)) }, kind = PillKind.PRIMARY, modifier = Modifier.firstFocus())
            }
            s == null -> {
                Text("Öffne einen Raum und gib den Code weiter, oder tritt mit einem Code bei. Wer einen Titel startet, startet ihn für alle.", style = Txt.Body)
                Pill("Raum öffnen", { busy = true; scope.launch { core.party.create(name); busy = false } }, kind = PillKind.PRIMARY, enabled = !busy, modifier = Modifier.firstFocus())
                Field(code, { code = it.uppercase().take(4) }, "Raumcode")
                Pill("Beitreten", { busy = true; scope.launch { core.party.join(code, name); busy = false } }, enabled = !busy && code.length == 4)
            }
            else -> {
                Text(s.room, style = Tokens.text(64, androidx.compose.ui.text.font.FontWeight.Bold, leading = 1f, tracking = androidx.compose.ui.unit.TextUnit(0.12f, androidx.compose.ui.unit.TextUnitType.Em)))
                s.members.forEach { m ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(if (m.ready) Obsidian.Text else Color.Transparent).border(1.5.dp, if (m.ready) Obsidian.Text else Obsidian.Dim, CircleShape))
                        Text(m.name.ifBlank { "Gast" } + if (m.id == core.party.device) " (du)" else "", style = Txt.Button)
                        Text(if (m.ready) "Bereit" else "noch nicht bereit", style = Txt.Meta, color = Obsidian.Dim)
                    }
                }
                s.media?.let { m ->
                    Text("Läuft: ${m.title}" + if (m.type == "tv") ", S${s.season} E${s.episode}" else "", style = Txt.Body)
                    Pill("Einsteigen", { nav.play(de.cinelite.core.PlayTarget(m, s.season, s.episode, de.cinelite.core.PartySync.expected(s, de.cinelite.core.nowMillis() - core.party.receivedAt).toLong())) }, kind = PillKind.PRIMARY)
                }
                val ready = s.members.any { it.id == core.party.device && it.ready }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Pill(if (ready) "Doch nicht bereit" else "Bereit", { core.party.ready(!ready) }, if (ready) null else Icons.Filled.Check, modifier = Modifier.firstFocus())
                    Pill("Raum verlassen", { core.party.leave() })
                }
            }
        }
        error?.let { Text(it, style = Txt.Body, color = Obsidian.Alert) }
    }
}
