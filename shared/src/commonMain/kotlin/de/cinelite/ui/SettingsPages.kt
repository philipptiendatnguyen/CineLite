@file:OptIn(ExperimentalLayoutApi::class)

package de.cinelite.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.cinelite.core.CineCore
import de.cinelite.core.Lang
import de.cinelite.core.Media
import de.cinelite.core.NightAudio
import de.cinelite.core.PlayTarget
import de.cinelite.core.PrefKeys
import de.cinelite.core.Quality
import de.cinelite.core.Secrets
import de.cinelite.core.SnapshotStore
import de.cinelite.core.SourceConfig
import de.cinelite.core.SourceHealth
import de.cinelite.core.SourceKind
import de.cinelite.core.SourceStore
import de.cinelite.core.SyncBackendKind
import de.cinelite.core.SyncDoc
import de.cinelite.core.SyncStatus
import de.cinelite.core.ThemeId
import de.cinelite.core.TraktCode
import de.cinelite.core.maskSecrets
import de.cinelite.core.toMedia
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

enum class SettingsId(val title: String) {
    PROFILES("Profile"), LOOK("Darstellung"), SOURCES("Quellen"), PLAYBACK("Wiedergabe"), PICTURE("Bild und Ton"), SYNC("Synchronisierung"),
    BACKUPS("Sicherungspunkte"), ACCOUNTS("Trakt, AniList, Letterboxd"), TMDB("TMDB-Schlüssel"), SETUP("Einrichtung"), DEVICE("Dieses Gerät")
}

/** Scrolling text page with a readable line length. */
@Composable
fun ScrollPage(title: String? = null, top: Dp = LocalUi.current.top, content: @Composable ColumnScope.() -> Unit) {
    val ui = LocalUi.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = ui.side, end = ui.side, top = top, bottom = ui.bottom)) {
        Column(Modifier.widthIn(max = 860.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (title != null) Text(title, style = Txt.Title)
            content()
        }
    }
}

@Composable
fun SettingsScreen(core: CineCore, nav: Navigator) {
    val ui = LocalUi.current
    val host = LocalHost.current
    val cfg by core.settings.config.collectAsState()
    val status by core.sync.status.collectAsState()
    val sources by core.sources.flow.collectAsState(emptyList())
    val profile by core.library.activeProfile.collectAsState(core.library.activeProfileNow())
    var last by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
    ScrollPage("Einstellungen") {
        Column {
            SettingsId.entries.forEach { p ->
                val value = when (p) {
                    SettingsId.PROFILES -> profile.name
                    SettingsId.LOOK -> "${cfg.theme.label}, Titel und Texte auf ${cfg.lang.label}"
                    SettingsId.SOURCES -> if (sources.isEmpty()) "Noch keine eingerichtet" else sources.filter { it.enabled }.joinToString(", ") { it.name }
                    SettingsId.PLAYBACK -> if (cfg.autoplayNext) "Nächste Folge startet von selbst" else "Nächste Folge auf Knopfdruck"
                    SettingsId.PICTURE -> listOfNotNull(if (cfg.dim > 0) "${cfg.dim} % abgedunkelt" else null, "Ton: ${NightAudio.label(cfg.nightAudio)}").joinToString(", ")
                    SettingsId.SYNC -> statusText(status, cfg.lastSyncedAt)
                    SettingsId.BACKUPS -> "Die letzten ${SnapshotStore.KEEP} Stände"
                    SettingsId.ACCOUNTS -> listOfNotNull(if (core.trackers.trakt.linked) "Trakt verbunden" else null, if (core.trackers.aniList.linked) "AniList verbunden" else null).joinToString(", ").ifEmpty { "Nicht verbunden" }
                    SettingsId.TMDB -> if (cfg.hasKey) "Gespeichert" else "Fehlt"
                    SettingsId.SETUP -> "Gerätecode, Handy, Konfigurationsdatei"
                    SettingsId.DEVICE -> listOfNotNull("CineLite ${host.versionName}", cfg.update?.let { "Version ${it.version} verfügbar" }).joinToString(", ")
                }
                SettingRow(p.title, value, if (p.ordinal == last) Modifier.firstFocus() else Modifier) { last = p.ordinal; nav.push(Screen.SettingsPage(p)) }
            }
            if (!ui.tv && cfg.serverUrl.isNotBlank()) SettingRow("Gemeinsam schauen", "Raum öffnen oder beitreten") { nav.push(Screen.Party) }
        }
    }
}

@Composable
fun SettingsPageScreen(core: CineCore, page: SettingsId, nav: Navigator) = when (page) {
    SettingsId.PROFILES -> ProfilesScreen(core)
    SettingsId.LOOK -> ScrollPage(page.title) { LookPage(core) }
    SettingsId.SOURCES -> ScrollPage(page.title) { SourcesPage(core) }
    SettingsId.PLAYBACK -> ScrollPage(page.title) { PlaybackPage(core) }
    SettingsId.PICTURE -> ScrollPage(page.title) { PicturePage(core) }
    SettingsId.SYNC -> ScrollPage(page.title) { SyncPage(core, nav) }
    SettingsId.BACKUPS -> ScrollPage(page.title) { BackupPage(core) }
    SettingsId.ACCOUNTS -> ScrollPage(page.title) { AccountsPage(core, nav) }
    SettingsId.TMDB -> ScrollPage(page.title) { TmdbPage(core) }
    SettingsId.SETUP -> ScrollPage(page.title) { SetupPageContent(core, nav) }
    SettingsId.DEVICE -> ScrollPage(page.title) { DevicePage(core) }
}

private fun healthText(h: SourceHealth?): String? = when (h) {
    SourceHealth.Checking -> "wird geprüft"
    is SourceHealth.Up -> "erreichbar, ${h.latencyMs} ms"
    is SourceHealth.Down -> h.reason
    null -> null
}

@Composable
private fun SourcesPage(core: CineCore) {
    val scope = rememberCoroutineScope()
    val list by core.sources.flow.collectAsState(core.sources.list())
    val health by core.router.health.collectAsState()
    var edit by remember { mutableStateOf<SourceConfig?>(null) }
    val cfg by core.settings.config.collectAsState()
    Text("Die oberste erreichbare Quelle spielt. Fällt sie aus, übernimmt die nächste. Eine Quelle, die du im Player auswählst, wird danach zuerst versucht, bis du hier die Reihenfolge änderst.", style = Txt.Body)
    Column {
        list.forEachIndexed { i, s ->
            SettingRow(
                "${i + 1}. ${s.name}", listOfNotNull(SourceKind.label(s.kind), if (!s.enabled) "ausgeschaltet" else healthText(health[s.id]), if (s.enabled && s.id == cfg.source && list.size > 1) "wird zuerst versucht" else null).joinToString("  ·  "),
                if (i == 0) Modifier.firstFocus() else Modifier
            ) { edit = s }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Pill("Quelle hinzufügen", { edit = SourceConfig(SourceStore.newId(), "", if (list.any { it.kind == SourceKind.EMBED }) SourceKind.MEDIA_SERVER else SourceKind.EMBED, "") }, Icons.Filled.Add, if (list.isEmpty()) PillKind.PRIMARY else PillKind.GLASS, if (list.isEmpty()) Modifier.firstFocus() else Modifier)
        if (list.isNotEmpty()) Pill("Alle prüfen", {
            val sample = core.library.progressNow().firstOrNull()?.toMedia() ?: Media(27205, "movie", "Inception", year = "2010")
            list.filter { it.enabled }.forEach { s -> scope.launch { core.router.check(s, PlayTarget(sample)) } }
        }, Icons.Filled.Refresh)
    }
    edit?.let { SourceSheet(core, it, list.indexOfFirst { s -> s.id == it.id }, list.size) { edit = null } }
}

@Composable
private fun SourceSheet(core: CineCore, s: SourceConfig, index: Int, count: Int, onClose: () -> Unit) {
    var name by remember { mutableStateOf(s.name) }
    var kind by remember { mutableStateOf(s.kind) }
    var url by remember { mutableStateOf(s.url) }
    var token by remember { mutableStateOf("") }
    var on by remember { mutableStateOf(s.enabled) }
    var error by remember { mutableStateOf<String?>(null) }
    val gap = Arrangement.spacedBy(8.dp)
    Sheet(onClose, 600.dp) {
        Text(if (index < 0) "Neue Quelle" else s.name, style = Txt.Section)
        FlowRow(horizontalArrangement = gap, verticalArrangement = gap) {
            listOf(SourceKind.EMBED, SourceKind.MEDIA_SERVER, SourceKind.DIRECT).forEach { k -> Choice(SourceKind.label(k), kind == k) { kind = k; error = null } }
        }
        Text(
            when (kind) {
                SourceKind.MEDIA_SERVER -> "Adresse deines Servers und ein API-Schlüssel aus dessen Verwaltung."
                SourceKind.DIRECT -> "Adresse einer Videodatei oder HLS-Liste mit Platzhaltern: {tmdb}, {type}, {season}, {episode}, {s2}, {e2}, {title}, {year}."
                else -> "Basisadresse ohne Pfad. CineLite hängt /movie/{id}, /tv/{id}/{staffel}/{folge} oder /anime/{id}/{folge} an."
            }, style = Txt.Body
        )
        Field(url, { url = it; error = null }, if (kind == SourceKind.MEDIA_SERVER) "http://192.168.1.20:8096" else "https://…", keyboard = KeyboardType.Uri)
        Field(name, { name = it.take(30) }, "Name, zum Beispiel Wohnzimmer-Server")
        if (kind == SourceKind.MEDIA_SERVER) Field(token, { token = it }, if (core.sources.token(s.id) != null) "API-Schlüssel gespeichert, neu eingeben zum Ersetzen" else "API-Schlüssel", secret = true)
        error?.let { Text(it, style = Txt.Meta, color = Obsidian.Alert) }
        if (index >= 0) FlowRow(horizontalArrangement = gap, verticalArrangement = gap) {
            Choice(if (on) "Eingeschaltet" else "Ausgeschaltet", on) { on = !on }
            if (index > 0) Pill("Nach oben", { core.moveSource(s.id, -1); onClose() })
            if (index < count - 1) Pill("Nach unten", { core.moveSource(s.id, 1); onClose() })
            Pill("Entfernen", { core.sources.remove(s.id); onClose() })
        }
        Row(horizontalArrangement = gap) {
            Pill("Abbrechen", onClose)
            Pill("Speichern", {
                val clean = SourceStore.normalize(kind, url)
                if (clean == null) error = if (kind == SourceKind.DIRECT) "Die Adresse braucht http(s) und {tmdb} oder {title}." else "Diese Adresse ist ungültig."
                else {
                    if (token.isNotBlank()) core.sources.setToken(s.id, token.trim())
                    core.sources.put(SourceConfig(s.id, name.trim().ifEmpty { SourceKind.label(kind) }, kind, clean, on))
                    onClose()
                }
            }, kind = PillKind.PRIMARY, enabled = url.isNotBlank())
        }
    }
}

@Composable
private fun PlaybackPage(core: CineCore) {
    val cfg by core.settings.config.collectAsState()
    Column {
        SettingRow("Nächste Folge automatisch starten", "Mit 10 Sekunden zum Abbrechen", Modifier.firstFocus(), cfg.autoplayNext) { core.settings.update { it.copy(autoplayNext = !it.autoplayNext) } }
        SettingRow("Intro überspringen anbieten", "Genaue Zeiten für Anime, sonst ein fester Sprung", checked = cfg.skipIntro) { core.settings.update { it.copy(skipIntro = !it.skipIntro) } }
    }
    if (cfg.skipIntro) Stepper("Fester Sprung", cfg.manualSkipSeconds, 30..150, 5, " s") { v -> core.settings.update { it.copy(manualSkipSeconds = v) } }
}

/** Colours and language belong to the profile, the amount of motion to the device. */
@Composable
private fun LookPage(core: CineCore) {
    val cfg by core.settings.config.collectAsState()
    val general by core.library.prefFlow(PrefKeys.ACCENT_COLOR).collectAsState(core.library.pref(PrefKeys.ACCENT_COLOR))
    val me = cfg.activeProfile
    @Composable fun options(content: @Composable () -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    SectionTitle("Farben von ${core.library.activeProfileNow().name}")
    options { ThemeId.entries.forEachIndexed { i, t -> Choice(t.label, cfg.theme == t, if (i == 0) Modifier.firstFocus() else Modifier) { core.settings.update { it.copy(themes = it.themes + (me to t.name)) } } } }
    SectionTitle("Akzentfarbe", Modifier.padding(top = 12.dp))
    AccentRow(CineCore.normalizeHex(general)?.takeIf { it in CineCore.ACCENTS } ?: CineCore.DEFAULT_ACCENT, cfg.theme) { core.library.setPref(PrefKeys.ACCENT_COLOR, it) }
    if (core.library.activeProfileNow().accent != null) Text("Dieses Profil hat eine eigene Farbe, die Vorrang hat.", style = Txt.Meta, color = Obsidian.Dim)
    SectionTitle("Sprache der Titel und Texte", Modifier.padding(top = 12.dp))
    options { Lang.entries.forEach { l -> Choice(l.label, cfg.lang == l) { core.settings.update { it.copy(langs = it.langs + (me to l.name)) } } } }
    SectionTitle("Bewegung auf diesem Gerät", Modifier.padding(top = 12.dp))
    val auto = Quality.of(null, LocalHost.current.lowRam)
    options {
        Choice("Automatisch (${auto.label})", cfg.quality == null) { core.settings.update { it.copy(quality = null) } }
        Quality.entries.forEach { q -> Choice(q.label, cfg.quality == q.name) { core.settings.update { it.copy(quality = q.name) } } }
    }
    Text("„Leistung“ hält das große Bild oben still und ist für Geräte mit wenig Speicher gedacht. „Kino“ hebt Karten stärker hervor und bereitet mehr Reihen vor.", style = Txt.Body)
}

@Composable
private fun PicturePage(core: CineCore) {
    val ui = LocalUi.current
    val cfg by core.settings.config.collectAsState()
    var frame by remember { mutableStateOf(false) }
    Text("Gilt nur auf diesem Gerät.", style = Txt.Body)
    Stepper("Abdunkeln", cfg.dim, 0..70, 10, " %", Modifier.firstFocus()) { v -> core.settings.update { it.copy(dim = v) } }
    Stepper("Wärme", cfg.warm, 0..60, 10, " %") { v -> core.settings.update { it.copy(warm = v) } }
    SectionTitle("Ton", Modifier.padding(top = 12.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(NightAudio.OFF, NightAudio.NIGHT, NightAudio.DIALOGUE).forEach { m -> Choice(NightAudio.label(m), cfg.nightAudio == m) { core.settings.update { it.copy(nightAudio = m) } } }
    }
    Text("Der Nachtmodus gleicht laute und leise Stellen an, „Dialoge“ hebt zusätzlich Stimmen hervor. Web-Player erlauben das nicht immer; der Player sagt es dann.", style = Txt.Body)
    if (ui.tv) Pill("Bildrand anpassen", { frame = true })
    if (frame) androidx.compose.ui.window.Dialog({ frame = false }, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) { RingHost { OverscanScreen(core) { frame = false } } }
}

fun statusText(s: SyncStatus, last: Long): String = when (s) {
    SyncStatus.Off -> "Nicht eingerichtet"
    SyncStatus.Running -> "Läuft …"
    is SyncStatus.Error -> "Fehler: ${s.message}"
    is SyncStatus.Ok -> "Zuletzt ${relativeTime(s.at)}"
    SyncStatus.Idle -> if (last > 0) "Zuletzt ${relativeTime(last)}" else "Bereit"
}

@Composable
private fun SyncPage(core: CineCore, nav: Navigator) {
    val scope = rememberCoroutineScope()
    val cfg by core.settings.config.collectAsState()
    val status by core.sync.status.collectAsState()
    val live by core.sync.live.collectAsState()
    var msg by remember(cfg.syncBackend) { mutableStateOf<String?>(null) }
    val gap = Arrangement.spacedBy(10.dp)

    FlowRow(horizontalArrangement = gap, verticalArrangement = gap) {
        listOf(SyncBackendKind.OFF to "Aus", SyncBackendKind.SERVER to "Eigener Server", SyncBackendKind.GIST to "GitHub Gist").forEachIndexed { i, (k, l) ->
            Choice(l, cfg.syncBackend == k, if (i == 0) Modifier.firstFocus() else Modifier) { core.settings.update { it.copy(syncBackend = k) }; core.sync.refreshConfig() }
        }
    }
    fun saved() { core.sync.refreshConfig(); msg = "Gespeichert."; if (core.sync.configured()) core.sync.requestSync() }
    when (cfg.syncBackend) {
        SyncBackendKind.SERVER -> {
            var url by remember(cfg.serverUrl) { mutableStateOf(cfg.serverUrl) }
            var token by remember { mutableStateOf("") }
            Field(url, { url = it.trim() }, "http://192.168.1.20:8787", keyboard = KeyboardType.Uri)
            Field(token, { token = it }, if (core.secrets.get(Secrets.SYNC_TOKEN) != null) "Token gespeichert, neu eingeben zum Ersetzen" else "Token des Servers", secret = true)
            Pill("Speichern", {
                if (token.isNotBlank()) { core.secrets.set(Secrets.SYNC_TOKEN, token.trim()); token = "" }
                core.settings.update { it.copy(serverUrl = url) }
                saved()
            }, kind = PillKind.PRIMARY)
            if (live) Text("Änderungen kommen sofort an.", style = Txt.Meta)
        }
        SyncBackendKind.GIST -> {
            var pat by remember { mutableStateOf("") }
            var gist by remember(cfg.gistId) { mutableStateOf(cfg.gistId) }
            fun storePat() { if (pat.isNotBlank()) { core.secrets.set(Secrets.GITHUB_PAT, pat.trim()); pat = "" } }
            Text("Gists werden alle zwei Minuten abgeglichen. Sofortige Übertragung und gemeinsames Schauen gibt es mit dem eigenen Server.", style = Txt.Body)
            Field(pat, { pat = it }, if (core.secrets.get(Secrets.GITHUB_PAT) != null) "GitHub-Token gespeichert, neu eingeben zum Ersetzen" else "GitHub-Token mit dem Recht „gist“", secret = true)
            Field(gist, { gist = it.trim() }, "Gist-ID, leer für einen neuen Gist")
            FlowRow(horizontalArrangement = gap, verticalArrangement = gap) {
                Pill("Speichern", { storePat(); core.settings.update { it.copy(gistId = gist) }; saved() }, kind = PillKind.PRIMARY)
                if (gist.isBlank()) Pill("Gist anlegen", { storePat(); scope.launch { msg = core.sync.createGist().fold({ "Gist $it angelegt." }, { it.message }) } })
            }
        }
    }
    msg?.let { Text(it, style = Txt.Meta) }
    if (cfg.syncBackend != SyncBackendKind.OFF) Row(horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically) {
        Pill("Jetzt abgleichen", { core.sync.requestSync() }, Icons.Filled.Refresh, enabled = status !is SyncStatus.Running)
        Text(statusText(status, cfg.lastSyncedAt), style = Txt.Meta)
    }
    if (cfg.serverUrl.isNotBlank()) Pill("Gemeinsam schauen", { nav.push(Screen.Party) })
}

@Composable
private fun BackupPage(core: CineCore) {
    val scope = rememberCoroutineScope()
    val local by core.library.snapshots.list.collectAsState()
    val remote by produceState(emptyList<Long>()) { value = core.sync.serverSnapshots() }
    var confirm by remember { mutableStateOf<Pair<Long, suspend () -> SyncDoc?>?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    Text("Beim Zurückholen wird der jetzige Stand selbst gesichert.", style = Txt.Body)
    msg?.let { Text(it, style = Txt.Section) }
    if (local.isEmpty()) Text("Noch keine. Der erste entsteht mit der nächsten Änderung.", style = Txt.Body)
    Column {
        local.forEachIndexed { i, s ->
            SettingRow(relativeTime(s.at), SnapshotStore.label(s.reason), if (i == 0) Modifier.firstFocus() else Modifier) { confirm = s.at to { core.library.snapshots.read(s) } }
        }
    }
    if (remote.isNotEmpty()) {
        SectionTitle("Auf dem Sync-Server", Modifier.padding(top = 12.dp))
        Column { remote.forEach { id -> SettingRow(relativeTime(id), "Server") { confirm = id to { core.sync.serverSnapshot(id) } } } }
    }
    confirm?.let { (at, load) ->
        ConfirmSheet("Stand von ${relativeTime(at)} zurückholen?", "Watchlist, Verlauf und Fortschritt aller Profile werden auf allen verbundenen Geräten auf diesen Stand gesetzt.", "Zurückholen", { confirm = null }) {
            scope.launch { val d = load(); msg = if (d == null) "Dieser Stand ist nicht lesbar." else { core.library.restore(d); "Zurückgeholt." } }
        }
    }
}

@Composable
private fun AccountsPage(core: CineCore, nav: Navigator) {
    val scope = rememberCoroutineScope()
    val host = LocalHost.current
    val ui = LocalUi.current
    val cfg by core.settings.config.collectAsState()
    val profiles by core.library.profiles.collectAsState(emptyList())
    val message by core.trackers.message.collectAsState()
    val trakt = core.trackers.trakt
    val ani = core.trackers.aniList
    var tick by remember { mutableIntStateOf(0) }
    var code by remember { mutableStateOf<TraktCode?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    val gap = Arrangement.spacedBy(10.dp)
    suspend fun guard(block: suspend () -> Unit) = try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { msg = maskSecrets(e.message ?: "Verbindung fehlgeschlagen.") }

    key(tick) {
        SectionTitle("Trakt")
        if (trakt.linked) Pill("Trakt trennen", { trakt.logout(); tick++ }, modifier = Modifier.firstFocus())
        else {
            var id by remember { mutableStateOf("") }
            var secret by remember { mutableStateOf("") }
            if (!trakt.ready) {
                Text("Trakt verlangt eine eigene App. Lege sie unter trakt.tv/oauth/applications an (Redirect: urn:ietf:wg:oauth:2.0:oob) und trage beide Werte ein.", style = Txt.Body)
                Field(id, { id = it.trim() }, "Client-ID", secret = true, modifier = Modifier.firstFocus())
                Field(secret, { secret = it.trim() }, "Client-Secret", secret = true)
            }
            Pill("Mit Trakt verbinden", {
                if (id.isNotBlank()) core.secrets.set(Secrets.TRAKT_ID, id)
                if (secret.isNotBlank()) core.secrets.set(Secrets.TRAKT_SECRET, secret)
                scope.launch {
                    guard {
                        val c = trakt.startLogin(); code = c
                        msg = trakt.finishLogin(c) ?: "Trakt ist verbunden."
                        if (trakt.linked) core.trackers.pull()
                    }
                    code = null; tick++
                }
            }, kind = PillKind.PRIMARY, enabled = code == null && (trakt.ready || (id.isNotBlank() && secret.isNotBlank())))
        }
        code?.let { c ->
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                QrImage(c.url + "/" + c.userCode, 150.dp)
                Column(verticalArrangement = gap) {
                    Text(c.userCode, style = Txt.Title)
                    Text("Auf trakt.tv/activate eingeben.", style = Txt.Body)
                    if (!ui.tv) Pill("Seite öffnen", { host.openExternal(c.url) })
                }
            }
        }

        SectionTitle("AniList", Modifier.padding(top = 12.dp))
        if (ani.linked) Pill("AniList trennen", { core.secrets.set(Secrets.ANILIST_TOKEN, null); tick++ })
        else {
            var id by remember { mutableStateOf(core.secrets.get(Secrets.ANILIST_ID).orEmpty()) }
            var token by remember { mutableStateOf("") }
            Text("Lege unter anilist.co/settings/developer einen Client an (Redirect: https://anilist.co/api/v2/oauth/pin). Nach der Anmeldung zeigt AniList ein Token zum Kopieren.", style = Txt.Body)
            Field(id, { v -> id = v.filter(Char::isDigit); core.secrets.set(Secrets.ANILIST_ID, id.ifEmpty { null }) }, "Client-ID", keyboard = KeyboardType.Number)
            ani.loginUrl()?.takeIf { id.isNotEmpty() }?.let { url -> if (ui.tv) QrImage(url, 170.dp) else Pill("Bei AniList anmelden", { host.openExternal(url) }) }
            Field(token, { token = it.trim() }, "Token", secret = true)
            Pill("Verbinden", {
                core.secrets.set(Secrets.ANILIST_TOKEN, token)
                scope.launch {
                    guard { msg = "Verbunden als ${ani.userName()}."; core.trackers.pull() }
                    if (msg?.startsWith("Verbunden") != true) core.secrets.set(Secrets.ANILIST_TOKEN, null)
                    tick++
                }
            }, enabled = token.isNotEmpty())
        }
    }
    if (trakt.linked || ani.linked) {
        Text("Gilt für das Profil", style = Txt.Meta)
        FlowRow(horizontalArrangement = gap, verticalArrangement = gap) { profiles.forEach { p -> Choice(p.name, cfg.trackerProfile == p.id) { core.settings.update { it.copy(trackerProfile = p.id) } } } }
        Pill("Jetzt abgleichen", { scope.launch { core.trackers.pull() } }, Icons.Filled.Refresh)
    }
    (msg ?: message)?.let { Text(it, style = Txt.Body) }

    SectionTitle("Letterboxd", Modifier.padding(top = 12.dp))
    Text("Einmaliger Import aus dem Letterboxd-Export: watched.csv, watchlist.csv, ratings.csv. Vor dem Übernehmen siehst du alle Treffer.", style = Txt.Body)
    val pick = host.pickFiles
    if (pick != null && !ui.tv) Pill("CSV-Dateien wählen", { pick { files -> if (files.isNotEmpty()) nav.push(Screen.Letterboxd(files)) } })
    else Pill("Vom Handy schicken", { nav.push(Screen.SettingsPage(SettingsId.SETUP)) })
}

@Composable
private fun TmdbPage(core: CineCore) {
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    Text(if (core.ready()) "Ein Schlüssel ist gespeichert, verschlüsselt im Speicher des Systems." else "Es ist kein Schlüssel hinterlegt.", style = Txt.Body)
    Field(key, { key = it; msg = null }, "Neuer Schlüssel (v3) oder Token (v4)", secret = true, modifier = Modifier.firstFocus())
    Pill(if (busy) "Wird geprüft …" else "Prüfen und speichern", {
        busy = true
        scope.launch {
            msg = if (core.validateKey(key)) { core.setTmdbKey(key); key = ""; "Gespeichert." } else "TMDB lehnt diesen Schlüssel ab."
            busy = false
        }
    }, kind = PillKind.PRIMARY, enabled = key.isNotBlank() && !busy)
    msg?.let { Text(it, style = Txt.Body) }
}

@Composable
private fun DevicePage(core: CineCore) {
    val host = LocalHost.current
    val cfg by core.settings.config.collectAsState()
    SettingRow("Auf neue Folgen hinweisen", "Für Serien, die du schaust oder gemerkt hast", Modifier.firstFocus(), cfg.episodeAlerts) { core.settings.update { it.copy(episodeAlerts = !it.episodeAlerts) }; if (cfg.episodeAlerts.not()) host.askNotifications() }
    if (core.updates.supported) UpdateRows(core)
    host.uiModeSwitch?.let { switch ->
        SectionTitle("Bedienung", Modifier.padding(top = 12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("auto" to "Automatisch", "tv" to "Fernbedienung", "touch" to "Touch").forEach { (k, l) -> Choice(l, cfg.uiMode == k) { core.settings.update { it.copy(uiMode = k) }; switch(k) } }
        }
    }
    // Five presses show how the interface performs; of use to whoever looks for a stutter, not to a viewer.
    var presses by remember { mutableIntStateOf(0) }
    SettingRow("Version", "CineLite ${host.versionName}" + if (cfg.telemetry) "  ·  Messwerte werden angezeigt" else "") { if (++presses % 5 == 0) core.settings.update { it.copy(telemetry = !it.telemetry) } }
    Text("Katalogdaten und Bilder: TMDB. Diese App nutzt die TMDB-API, wird aber nicht von TMDB unterstützt oder geprüft.", style = Txt.Meta, color = Obsidian.Dim, modifier = Modifier.padding(top = 12.dp))
}
