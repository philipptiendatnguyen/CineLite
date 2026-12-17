package de.cinelite.tv.ui

import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import de.cinelite.core.CineCore
import de.cinelite.core.Embed
import de.cinelite.core.PrefKeys
import de.cinelite.core.Secrets
import de.cinelite.core.SyncBackendKind
import de.cinelite.core.SyncStatus
import de.cinelite.tv.AppContainer
import de.cinelite.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 18.dp)) {
        Text(
            title, color = Palette.Sub, fontSize = 15.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
        )
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@OptIn(coil3.annotation.ExperimentalCoilApi::class)
@Composable
fun SettingsScreen(c: AppContainer, onKeyChanged: () -> Unit, onUiModeChanged: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val core = c.core
    val cfg by core.settings.config.collectAsStateWithLifecycle()
    val embed by core.embedBaseFlow.collectAsStateWithLifecycle(core.embedBase())
    val accentHex by core.accentFlow.collectAsStateWithLifecycle(core.accentHex())
    val status by core.sync.status.collectAsStateWithLifecycle()
    var showKeyDialog by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf<InputSpec?>(null) }
    var keyLabel by remember { mutableStateOf(maskKey(c.keys.get())) }
    var syncMsg by remember { mutableStateOf<String?>(null) }
    val firstFr = rememberAutoFocus(!FocusMemory.keepNavFocus)

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = Safe.H, end = Safe.H, top = Safe.ContentTop, bottom = 32.dp)
            .widthIn(max = 760.dp)
    ) {
        Text("Einstellungen", style = Type.Title)

        Section("TMDB API-Key") {
            Text(keyLabel, style = Type.Body)
            TvPill("API-Key ändern", { showKeyDialog = true }, modifier = Modifier.focusRequester(firstFr))
        }

        Section("Player") {
            Text(embed ?: "Keine Embed-URL hinterlegt – Wiedergabe erst nach Eintrag möglich.", style = Type.Body)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvPill("Embed-URL ändern", {
                    input = InputSpec("Embed-Basis-URL", "Basis-URL des Players, z. B. https://anbieter.example/de. Wird auf alle Geräte synchronisiert.", embed.orEmpty(), false) { v ->
                        val n = Embed.normalizeBase(v)
                        when {
                            v.isBlank() -> { core.library.setPref(PrefKeys.EMBED_BASE_URL, null); null }
                            n == null -> "Ungültige URL."
                            else -> { core.library.setPref(PrefKeys.EMBED_BASE_URL, n); null }
                        }
                    }
                })
                TvPill("Akzent: #$accentHex", {
                    val i = CineCore.ACCENTS.indexOf(accentHex)
                    core.library.setPref(PrefKeys.ACCENT_COLOR, CineCore.ACCENTS[(i + 1).mod(CineCore.ACCENTS.size)])
                })
            }
            ToggleRow("Nächste Episode automatisch", "Startet nach dem Ende einer Folge sofort die nächste", cfg.autoplayNext) {
                c.prefs.setAutoplayNext(!cfg.autoplayNext)
            }
        }

        Section("Synchronisierung") {
            Text("Merkliste, Verlauf, Fortschritt, Embed-URL und Akzentfarbe mit Handy, Tablet, iOS und Desktop abgleichen.", style = Type.Body)
            val backendLabel = when (cfg.syncBackend) {
                SyncBackendKind.GIST -> "GitHub Gist"
                SyncBackendKind.SERVER -> "Eigener Server"
                else -> "Aus"
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvPill("Methode: $backendLabel", {
                    val next = when (cfg.syncBackend) {
                        SyncBackendKind.OFF -> SyncBackendKind.GIST
                        SyncBackendKind.GIST -> SyncBackendKind.SERVER
                        else -> SyncBackendKind.OFF
                    }
                    core.settings.update { it.copy(syncBackend = next) }
                    core.sync.refreshConfig()
                })
                if (cfg.syncBackend != SyncBackendKind.OFF) {
                    TvPill("Jetzt synchronisieren", { core.sync.requestSync() }, style = PillStyle.Primary, enabled = status !is SyncStatus.Running)
                }
            }
            when (cfg.syncBackend) {
                SyncBackendKind.GIST -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvPill(if (core.secrets.get(Secrets.GITHUB_PAT) != null) "Token ✓" else "GitHub-Token", {
                        input = InputSpec("GitHub-Token", "Personal Access Token mit Scope „gist“. Wird verschlüsselt im Android Keystore abgelegt.", "", true) { v ->
                            core.secrets.set(Secrets.GITHUB_PAT, v); core.sync.refreshConfig(); null
                        }
                    })
                    TvPill(if (cfg.gistId.isBlank()) "Gist-ID" else "Gist ${cfg.gistId.take(7)}…", {
                        input = InputSpec("Gist-ID", "ID des privaten Gists (aus der Gist-URL).", cfg.gistId, false) { v ->
                            core.settings.update { it.copy(gistId = v.trim()) }; core.sync.refreshConfig(); core.sync.requestSync(); null
                        }
                    })
                    if (cfg.gistId.isBlank()) TvPill("Gist erstellen", {
                        scope.launch { syncMsg = core.sync.createGist().fold({ "Gist $it angelegt." }, { it.message }) }
                    })
                }
                SyncBackendKind.SERVER -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvPill(if (cfg.serverUrl.isBlank()) "Server-URL" else cfg.serverUrl.removePrefix("https://").removePrefix("http://").take(28), {
                        input = InputSpec("Server-URL", "Adresse des selbst gehosteten Sync-Servers, z. B. http://192.168.2.10:8787", cfg.serverUrl, false) { v ->
                            core.settings.update { it.copy(serverUrl = v.trim()) }; core.sync.refreshConfig(); core.sync.requestSync(); null
                        }
                    })
                    TvPill(if (core.secrets.get(Secrets.SYNC_TOKEN) != null) "Token ✓" else "Server-Token", {
                        input = InputSpec("Server-Token", "Bearer-Token des Sync-Servers (SYNC_TOKEN).", "", true) { v ->
                            core.secrets.set(Secrets.SYNC_TOKEN, v); core.sync.refreshConfig(); null
                        }
                    })
                }
            }
            if (cfg.syncBackend != SyncBackendKind.OFF) {
                Text(syncMsg ?: de.cinelite.ui.statusText(status, cfg.lastSyncedAt), style = Type.Meta)
            }
        }

        Section("Oberfläche") {
            TvPill("Touch-Oberfläche verwenden", {
                core.settings.update { it.copy(uiMode = "touch") }
                onUiModeChanged()
            })
        }

        Section("Speicher & Daten") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvPill("Bild-Cache leeren", {
                    scope.launch {
                        val loader = SingletonImageLoader.get(ctx)
                        withContext(Dispatchers.IO) { runCatching { loader.diskCache?.clear() } }
                        loader.memoryCache?.clear()
                        Toast.makeText(ctx, "Bild-Cache geleert", Toast.LENGTH_SHORT).show()
                    }
                })
                TvPill("WebView-Daten löschen", {
                    WebStorage.getInstance().deleteAllData()
                    CookieManager.getInstance().removeAllCookies(null)
                    CookieManager.getInstance().flush()
                    Toast.makeText(ctx, "WebView-Daten gelöscht", Toast.LENGTH_SHORT).show()
                })
            }
        }

        Section("Info") {
            Text("CineLite ${BuildConfig.VERSION_NAME} · für Projektor-Fernbedienung (D-Pad) optimiert", color = Palette.Sub, fontSize = 14.sp)
            Text(
                "Diese App nutzt die TMDB-API, wird aber nicht von TMDB unterstützt oder zertifiziert.",
                color = Palette.Sub, fontSize = 14.sp
            )
        }
    }

    if (showKeyDialog) {
        SetupDialog(
            onValidate = { c.validateKey(it) },
            onSaved = { key ->
                c.keys.set(key)
                c.onKeyChanged()
                keyLabel = maskKey(key)
                showKeyDialog = false
                onKeyChanged()
            },
            onDismiss = { showKeyDialog = false }
        )
    }
    input?.let { spec -> InputDialog(spec) { input = null } }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, value: Boolean, onToggle: () -> Unit) {
    TvFocusSurface(
        onClick = onToggle,
        modifier = Modifier.fillMaxWidth().glass(CardShape),
        color = Color.Transparent,
        scaleTo = 1.02f
    ) {
        Row(
            Modifier.fillMaxWidth().padding(18.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(title, color = Color.White, fontSize = 16.sp)
                Text(subtitle, color = Palette.Sub, fontSize = 14.sp)
            }
            Text(
                if (value) "An" else "Aus",
                color = if (value) Color.White else Palette.Sub,
                fontWeight = FontWeight.Bold, fontSize = 16.sp
            )
        }
    }
}

/** [save] returns an error text, or null when the value was accepted. */
class InputSpec(val title: String, val hint: String, val initial: String, val secret: Boolean, val save: (String) -> String?)

@Composable
private fun InputDialog(spec: InputSpec, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(color = Palette.Card, shape = PanelShape, border = BorderStroke(1.dp, Palette.Border), modifier = Modifier.width(640.dp)) {
            Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(spec.title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(spec.hint, color = Palette.Sub, fontSize = 15.sp, lineHeight = 21.sp)
                var value by remember { mutableStateOf(spec.initial) }
                var err by remember { mutableStateOf<String?>(null) }
                val keyboard = LocalSoftwareKeyboardController.current
                val fieldFr = rememberAutoFocus(true)
                val submit: () -> Unit = {
                    keyboard?.hide()
                    val e = spec.save(value.trim())
                    if (e == null) onClose() else err = e
                }
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it.replace("\n", "") },
                    modifier = Modifier.fillMaxWidth().focusRequester(fieldFr),
                    textStyle = TextStyle(fontSize = 17.sp),
                    singleLine = true,
                    visualTransformation = if (spec.secret) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (spec.secret) KeyboardType.Password else KeyboardType.Uri,
                        imeAction = ImeAction.Done, autoCorrectEnabled = false
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.White, unfocusedBorderColor = Palette.Sub,
                        focusedTextColor = Color.White, unfocusedTextColor = Color.White, cursorColor = Color.White,
                        focusedContainerColor = Palette.CardHi, unfocusedContainerColor = Palette.CardHi
                    )
                )
                err?.let { Text(it, color = Color(0xFFFF6B6B), fontSize = 15.sp) }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvPill("Speichern", onClick = submit, style = PillStyle.Primary)
                    TvPill("Abbrechen", onClose)
                }
            }
        }
    }
}

private fun maskKey(k: String?): String = k?.let { "Hinterlegt: ••••" + it.takeLast(4) } ?: "Nicht hinterlegt"

/** First-launch setup modal (also reused for key rotation in Settings). */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SetupDialog(
    onValidate: suspend (String) -> Boolean,
    onSaved: (String) -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String = "Abbrechen"
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)
    ) {
        Surface(color = Palette.Card, shape = PanelShape, border = BorderStroke(1.dp, Palette.Border), modifier = Modifier.width(600.dp)) {
            Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("CineLite einrichten", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Für Film- und Seriendaten wird ein kostenloser TMDB API-Key (v3) oder Read-Access-Token (v4) benötigt. " +
                        "Erstellen unter themoviedb.org → Einstellungen → API. " +
                        "Der Key wird verschlüsselt nur auf diesem Gerät gespeichert.",
                    color = Palette.Sub, fontSize = 15.sp, lineHeight = 21.sp
                )
                var key by remember { mutableStateOf("") }
                var busy by remember { mutableStateOf(false) }
                var err by remember { mutableStateOf<String?>(null) }
                val scope = rememberCoroutineScope()
                val keyboard = LocalSoftwareKeyboardController.current
                val fieldFr = rememberAutoFocus(true)
                val submit: () -> Unit = {
                    val k = key.trim()
                    if (!busy && k.isNotEmpty()) {
                        keyboard?.hide()
                        scope.launch {
                            busy = true; err = null
                            if (onValidate(k)) onSaved(k)
                            else { err = "Key ungültig oder keine Verbindung."; busy = false }
                        }
                    }
                }
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it.replace("\n", "").replace(" ", "") },
                    modifier = Modifier.fillMaxWidth().focusRequester(fieldFr),
                    label = { Text("TMDB API-Key", fontSize = 15.sp) },
                    textStyle = TextStyle(fontSize = 17.sp),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done, autoCorrectEnabled = false
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.White,
                        unfocusedBorderColor = Palette.Sub,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        cursorColor = Color.White,
                        focusedLabelColor = Color.White,
                        unfocusedLabelColor = Palette.Sub,
                        focusedContainerColor = Palette.CardHi,
                        unfocusedContainerColor = Palette.CardHi
                    )
                )
                err?.let { Text(it, color = Color(0xFFFF6B6B), fontSize = 15.sp) }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvPill(
                        if (busy) "Prüfe Key…" else "Speichern & Starten",
                        onClick = submit,
                        style = PillStyle.Primary,
                        enabled = !busy && key.isNotBlank()
                    )
                    TvPill(dismissLabel, onDismiss)
                }
            }
        }
    }
}
