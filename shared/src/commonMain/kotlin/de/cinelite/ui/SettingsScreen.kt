package de.cinelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import de.cinelite.core.CineCore
import de.cinelite.core.Embed
import de.cinelite.core.PrefKeys
import de.cinelite.core.Secrets
import de.cinelite.core.SyncBackendKind
import de.cinelite.core.SyncStatus
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(core: CineCore, compact: Boolean) {
    val scope = rememberCoroutineScope()
    val host = LocalHost.current
    val cfg by core.settings.config.collectAsState()
    val embed by core.embedBaseFlow.collectAsState(core.embedBase())
    val accentHex by core.accentFlow.collectAsState(core.accentHex())
    val status by core.sync.status.collectAsState()
    val side = if (compact) 16.dp else 48.dp

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = side, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Einstellungen", style = Txt.Title)

        Section("TMDB") {
            var key by remember { mutableStateOf("") }
            var msg by remember { mutableStateOf<String?>(null) }
            var busy by remember { mutableStateOf(false) }
            var hasKey by remember { mutableStateOf(core.tmdbKey() != null) }
            Text(if (hasKey) "API-Key ist gespeichert (verschlüsselt)." else "Kein API-Key hinterlegt.", style = Txt.Body)
            Field(key, { key = it }, "Neuer v3-Key oder v4-Token", secret = true)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Pill(if (busy) "Prüfe …" else "Prüfen & speichern", {
                    busy = true
                    scope.launch {
                        msg = if (core.validateKey(key)) {
                            core.setTmdbKey(key); key = ""; hasKey = true; "Gespeichert."
                        } else "Key wurde von TMDB abgelehnt."
                        busy = false
                    }
                }, kind = PillKind.PRIMARY, enabled = key.isNotBlank() && !busy)
                msg?.let { Text(it, style = Txt.Meta) }
            }
        }

        Section("Wiedergabe") {
            var input by remember(embed) { mutableStateOf(embed.orEmpty()) }
            var err by remember { mutableStateOf<String?>(null) }
            Text("Embed-Basis-URL des Players (z. B. https://anbieter.example/de). Pfade: /movie/{id}, /tv/{id}/{s}/{e}, /anime/{id}/{e}.", style = Txt.Body)
            Field(input, { input = it; err = null }, "https://…", keyboard = KeyboardType.Uri)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Pill("Speichern", {
                    val n = Embed.normalizeBase(input)
                    if (input.isBlank()) { core.library.setPref(PrefKeys.EMBED_BASE_URL, null); err = "Entfernt." }
                    else if (n == null) err = "Ungültige URL."
                    else { core.library.setPref(PrefKeys.EMBED_BASE_URL, n); input = n; err = "Gespeichert – wird synchronisiert." }
                }, kind = PillKind.PRIMARY)
                err?.let { Text(it, style = Txt.Meta) }
            }
            ToggleRow("Nächste Folge automatisch abspielen", cfg.autoplayNext) { v -> core.settings.update { it.copy(autoplayNext = v) } }
            Text("Akzentfarbe", style = Txt.CardTitle)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                CineCore.ACCENTS.forEach { hex ->
                    val selected = hex == accentHex
                    Box(
                        Modifier.size(36.dp).clip(CircleShape).background(accentColor(hex))
                            .border(if (selected) 3.dp else 1.dp, if (selected) Color.White else Obsidian.Border, CircleShape)
                            .clickable { core.library.setPref(PrefKeys.ACCENT_COLOR, hex) },
                        contentAlignment = Alignment.Center
                    ) { if (selected) Icon(Icons.Filled.Check, null, tint = Color.Black.copy(alpha = 0.7f), modifier = Modifier.size(18.dp)) }
                }
            }
        }

        Section("Synchronisierung") {
            Text("Merkliste, Verlauf, Fortschritt, Embed-URL und Akzentfarbe zwischen allen Geräten abgleichen.", style = Txt.Body)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(SyncBackendKind.OFF to "Aus", SyncBackendKind.GIST to "GitHub Gist", SyncBackendKind.SERVER to "Eigener Server").forEach { (k, label) ->
                    Choice(label, cfg.syncBackend == k) { core.settings.update { it.copy(syncBackend = k) }; core.sync.refreshConfig() }
                }
            }
            when (cfg.syncBackend) {
                SyncBackendKind.GIST -> {
                    var pat by remember { mutableStateOf("") }
                    var gist by remember(cfg.gistId) { mutableStateOf(cfg.gistId) }
                    var msg by remember { mutableStateOf<String?>(null) }
                    val hasPat = core.secrets.get(Secrets.GITHUB_PAT) != null
                    Field(pat, { pat = it }, if (hasPat) "GitHub-Token gespeichert – zum Ersetzen neu eingeben" else "GitHub Personal Access Token (Scope „gist“)", secret = true)
                    Field(gist, { gist = it.trim() }, "Gist-ID (leer lassen und „Gist erstellen“ wählen)")
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Pill("Speichern", {
                            if (pat.isNotBlank()) { core.secrets.set(Secrets.GITHUB_PAT, pat); pat = "" }
                            core.settings.update { it.copy(gistId = gist) }
                            core.sync.refreshConfig()
                            msg = "Gespeichert."
                            if (core.sync.configured()) core.sync.requestSync()
                        }, kind = PillKind.PRIMARY)
                        if (gist.isBlank()) Pill("Gist erstellen", {
                            if (pat.isNotBlank()) { core.secrets.set(Secrets.GITHUB_PAT, pat); pat = "" }
                            scope.launch {
                                msg = core.sync.createGist().fold({ "Gist $it angelegt." }, { it.message })
                            }
                        })
                        msg?.let { Text(it, style = Txt.Meta) }
                    }
                }
                SyncBackendKind.SERVER -> {
                    var url by remember(cfg.serverUrl) { mutableStateOf(cfg.serverUrl) }
                    var token by remember { mutableStateOf("") }
                    var msg by remember { mutableStateOf<String?>(null) }
                    val hasToken = core.secrets.get(Secrets.SYNC_TOKEN) != null
                    Field(url, { url = it.trim() }, "https://sync.example.lan:8787", keyboard = KeyboardType.Uri)
                    Field(token, { token = it }, if (hasToken) "Token gespeichert – zum Ersetzen neu eingeben" else "Bearer-Token", secret = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Pill("Speichern", {
                            if (token.isNotBlank()) { core.secrets.set(Secrets.SYNC_TOKEN, token); token = "" }
                            core.settings.update { it.copy(serverUrl = url) }
                            core.sync.refreshConfig()
                            msg = "Gespeichert."
                            if (core.sync.configured()) core.sync.requestSync()
                        }, kind = PillKind.PRIMARY)
                        msg?.let { Text(it, style = Txt.Meta) }
                    }
                }
            }
            if (cfg.syncBackend != SyncBackendKind.OFF) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Pill("Jetzt synchronisieren", { core.sync.requestSync() }, Icons.Filled.Refresh, enabled = status !is SyncStatus.Running)
                    Text(statusText(status, cfg.lastSyncedAt), style = Txt.Meta)
                }
            }
        }

        host.uiModeSwitch?.let { switch ->
            Section("Oberfläche") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("auto" to "Automatisch", "tv" to "TV / Fernbedienung", "touch" to "Touch").forEach { (k, label) ->
                        Choice(label, cfg.uiMode == k) { core.settings.update { it.copy(uiMode = k) }; switch(k) }
                    }
                }
            }
        }

        Text("CineLite ${host.versionName} · ${host.kind.name.lowercase()}", style = Txt.Meta.copy(color = Obsidian.Dim))
        Spacer(Modifier.height(24.dp))
    }
}

fun statusText(s: SyncStatus, last: Long): String = when (s) {
    SyncStatus.Off -> "Nicht eingerichtet"
    SyncStatus.Running -> "Synchronisiere …"
    is SyncStatus.Error -> "Fehler: ${s.message}"
    is SyncStatus.Ok -> "Zuletzt synchronisiert ${relativeTime(s.at)}"
    SyncStatus.Idle -> if (last > 0) "Zuletzt synchronisiert ${relativeTime(last)}" else "Bereit"
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.widthIn(max = 760.dp).fillMaxWidth().glass(PanelShape).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(title, style = Txt.Section)
        content()
    }
}

@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    secret: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        placeholder = { Text(placeholder, style = Txt.Body.copy(color = Obsidian.Dim)) },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboard, autoCorrectEnabled = false),
        shape = CardShape,
        textStyle = Txt.Body.copy(color = Obsidian.Text),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Obsidian.Card, unfocusedContainerColor = Obsidian.Card,
            focusedBorderColor = LocalAccent.current, unfocusedBorderColor = Obsidian.Border,
            focusedTextColor = Obsidian.Text, unfocusedTextColor = Obsidian.Text, cursorColor = LocalAccent.current
        ),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    val accent = LocalAccent.current
    Text(
        label, style = Txt.Button.copy(color = if (selected) Color.White else Obsidian.Sub),
        modifier = Modifier.clip(PillShape).background(if (selected) accent else Obsidian.Card, PillShape)
            .border(1.dp, Obsidian.Border, PillShape).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 9.dp)
    )
}

@Composable
private fun ToggleRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = Txt.Body.copy(color = Obsidian.Text), modifier = Modifier.weight(1f))
        Switch(value, onChange, colors = SwitchDefaults.colors(checkedTrackColor = LocalAccent.current))
    }
}
