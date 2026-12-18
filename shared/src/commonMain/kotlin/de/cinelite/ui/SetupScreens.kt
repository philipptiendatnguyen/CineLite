@file:OptIn(ExperimentalLayoutApi::class)

package de.cinelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import de.cinelite.core.CineCore
import de.cinelite.core.ConfigBundle
import de.cinelite.core.Letterboxd
import de.cinelite.core.LetterboxdMatch
import de.cinelite.core.LinkClient
import de.cinelite.core.Overscan
import de.cinelite.core.QrCode
import de.cinelite.core.Secrets
import de.cinelite.core.Setup
import de.cinelite.core.SetupHost
import de.cinelite.core.acceptForm
import de.cinelite.core.localIpv4
import de.cinelite.core.maskSecrets
import de.cinelite.core.startSetupHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val CodeStyle = Tokens.text(44, FontWeight.Bold, leading = 1.1f, tracking = TextUnit(0.14f, TextUnitType.Em))

/** QR code with the quiet zone scanners need, always dark on white. */
@Composable
fun QrImage(text: String, size: Dp) {
    val qr = remember(text) { QrCode.encode(text) }
    Box(Modifier.size(size).background(Color.White).drawWithCache {
        val n = qr.size + 8
        val cell = this.size.width / n
        onDrawBehind {
            for (y in 0 until qr.size) {
                var x = 0
                while (x < qr.size) {
                    if (!qr.get(x, y)) { x++; continue }
                    var run = 1
                    while (x + run < qr.size && qr.get(x + run, y)) run++
                    drawRect(Color.Black, Offset((x + 4) * cell, (y + 4) * cell), Size(run * cell + 0.5f, cell + 0.5f))
                    x += run
                }
            }
        }
    })
}

/** Phone form: shows the QR code while the one-shot page is up, and starts a new one on request. */
@Composable
private fun PhoneSetup(core: CineCore, nav: Navigator?, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var round by remember { mutableIntStateOf(0) }
    var host by remember { mutableStateOf<SetupHost?>(null) }
    var failed by remember { mutableStateOf(false) }
    var csv by remember { mutableStateOf<Map<String, String>?>(null) }
    var done by remember { mutableStateOf(false) }
    LaunchedEffect(round) {
        host?.stop()
        host = withContext(Dispatchers.IO) {
            startSetupHost { form -> core.acceptForm(form) { csv = it }.also { if (it == null) scope.launch { done = true } } }
        }
        failed = host == null
    }
    DisposableEffect(Unit) { onDispose { host?.stop() } }
    LaunchedEffect(done) {
        if (!done) return@LaunchedEffect
        csv?.let { if (nav != null) nav.push(Screen.Letterboxd(it)) }
        onDone()
    }
    val h = host
    when {
        done -> Text("Übernommen.", style = Txt.Section)
        h != null -> Row(horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
            QrImage(h.url, 208.dp)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.widthIn(max = 360.dp)) {
                Text("Mit dem Handy scannen", style = Txt.Section)
                Text("Handy und Gerät müssen im selben WLAN sein. Die Seite schließt sich nach einer Übertragung oder nach fünf Minuten.", style = Txt.Body)
                Text(h.url.substringBefore("/?"), style = Txt.Button)
                Text("PIN ${h.pin}", style = Txt.Button)
                Pill("Neuen Code erzeugen", { round++ })
            }
        }
        failed -> Text("Kein lokales Netzwerk gefunden.", style = Txt.Body)
        else -> Loading()
    }
}

/** Takes over everything from a device that is already set up, with a 6-character code. */
@Composable
private fun RedeemCode(core: CineCore, link: Pair<String, String>?, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(link?.first ?: core.settings.value.serverUrl) }
    var code by remember { mutableStateOf(link?.second.orEmpty()) }
    var msg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (server.isBlank()) core.link.discover(withContext(Dispatchers.IO) { localIpv4() })?.let { if (server.isBlank()) server = it }
    }
    Text("Den Code zeigt ein fertig eingerichtetes Gerät unter Einstellungen, Einrichtung.", style = Txt.Body)
    Field(server, { server = it.trim() }, "Adresse des Sync-Servers", keyboard = KeyboardType.Uri)
    Field(code, { code = it.uppercase().take(7) }, "6-stelliger Code")
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Pill(if (busy) "Wird übertragen …" else "Übernehmen", {
            busy = true
            scope.launch {
                msg = attempt { Setup.apply(core, core.link.redeem(server, code)) }
                busy = false
                if (msg == null) onDone()
            }
        }, kind = PillKind.PRIMARY, enabled = !busy && server.isNotBlank() && code.isNotBlank())
        msg?.let { Text(it, style = Txt.Meta, color = Obsidian.Alert, modifier = Modifier.weight(1f)) }
    }
}

private suspend fun attempt(block: suspend () -> String?): String? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    maskSecrets(e.message ?: "Verbindung fehlgeschlagen.")
}

@Composable
private fun ImportFile(core: CineCore, onDone: () -> Unit) {
    val host = LocalHost.current
    val pick = host.pickFiles ?: return
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf<String?>(null) }
    var pass by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }
    Pill("Konfigurationsdatei öffnen", { pick { files -> text = files.values.firstOrNull(); msg = null } })
    if (text != null) {
        Field(pass, { pass = it }, "Passwort der Datei", secret = true)
        Pill("Einlesen", {
            scope.launch {
                val b = withContext(Dispatchers.Default) { Setup.fromFile(text.orEmpty(), pass) }
                msg = if (b == null) "Das Passwort passt nicht zu dieser Datei." else attempt { Setup.apply(core, b) }
                if (msg == null) onDone()
            }
        }, kind = PillKind.PRIMARY, enabled = pass.isNotEmpty())
        msg?.let { Text(it, style = Txt.Meta, color = Obsidian.Alert) }
    }
}

/** Typing everything in by hand; the fallback on TV, the normal way on a phone. */
@Composable
private fun ManualSetup(core: CineCore, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    Text("Katalog und Bilder kommen von TMDB. Der Schlüssel ist kostenlos: themoviedb.org, Einstellungen, API.", style = Txt.Body)
    Field(key, { key = it; msg = null }, "TMDB-Schlüssel (v3) oder Token (v4)", secret = true)
    Field(url, { url = it; msg = null }, "Adresse deines Web-Players (optional)", keyboard = KeyboardType.Uri)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Pill(if (busy) "Wird geprüft …" else "Fertig", {
            busy = true
            scope.launch {
                msg = attempt { Setup.apply(core, ConfigBundle(tmdbKey = key, embedUrl = url.ifBlank { null })) }
                busy = false
                if (msg == null) onDone()
            }
        }, kind = PillKind.PRIMARY, enabled = key.isNotBlank() && !busy)
        msg?.let { Text(it, style = Txt.Meta, color = Obsidian.Alert, modifier = Modifier.weight(1f)) }
    }
}

private enum class SetupWay(val label: String) { PHONE("Mit dem Handy"), CODE("Mit Gerätecode"), TYPE("Selbst eintippen"), FILE("Aus Datei") }

/** First start. [link]: server and code from a `cinelite://setup` address. */
@Composable
fun OnboardingScreen(core: CineCore, link: Pair<String, String>?, onDone: () -> Unit) {
    val ui = LocalUi.current
    val host = LocalHost.current
    val ways = SetupWay.entries.filter {
        when (it) { SetupWay.PHONE -> ui.tv || host.kind == HostKind.DESKTOP; SetupWay.FILE -> host.pickFiles != null && !ui.tv; else -> true }
    }
    var way by remember { mutableStateOf(if (link != null) SetupWay.CODE else ways.first { it != SetupWay.CODE }) }
    fun finish() { if (core.tmdbKey() != null) onDone() }
    Box(Modifier.fillMaxSize().background(Obsidian.Bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
        ScrollPage("CineLite einrichten", top = if (ui.compact) 24.dp else 40.dp) {
            if (ways.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ways.forEach { w -> Choice(w.label, way == w, if (w == ways.first()) Modifier.firstFocus() else Modifier) { way = w } }
            }
            when (way) {
                SetupWay.PHONE -> PhoneSetup(core, null, ::finish)
                SetupWay.CODE -> RedeemCode(core, link, ::finish)
                SetupWay.TYPE -> ManualSetup(core, ::finish)
                SetupWay.FILE -> ImportFile(core, ::finish)
            }
        }
    }
}

/** Settings page "Einrichtung": the same ways again, plus handing this device's setup to another one. */
@Composable
fun SetupPageContent(core: CineCore, nav: Navigator) {
    val ui = LocalUi.current
    val host = LocalHost.current
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf<String?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    var pass by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf(false) }
    Text("Anderes Gerät einrichten", style = Txt.Section)
    val server = core.settings.value.serverUrl
    if (server.isBlank()) Text("Für den Gerätecode wird der eigene Sync-Server gebraucht.", style = Txt.Body)
    else {
        Text("Der Code überträgt Schlüssel, Quellen und Profile verschlüsselt und gilt zehn Minuten, für genau ein Gerät.", style = Txt.Body)
        Pill("Code anzeigen", {
            scope.launch { msg = attempt { code = core.link.offer(server, core.secrets.get(Secrets.SYNC_TOKEN).orEmpty(), Setup.export(core)); null } }
        }, kind = PillKind.PRIMARY, modifier = Modifier.firstFocus())
    }
    code?.let { c ->
        Row(horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
            QrImage(LinkClient.deepLink(server, c), if (ui.compact) 140.dp else 180.dp)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(c.take(3) + " " + c.drop(3), style = CodeStyle)
                Text("Auf dem neuen Gerät eingeben oder mit dessen Kamera scannen.", style = Txt.Meta)
            }
        }
    }
    msg?.let { Text(it, style = Txt.Body, color = Obsidian.Alert) }
    host.saveFile?.let { save ->
        Text("Konfigurationsdatei", style = Txt.Section, modifier = Modifier.padding(top = 12.dp))
        Text("Enthält alle Schlüssel, mit deinem Passwort verschlüsselt.", style = Txt.Body)
        Field(pass, { pass = it }, "Passwort, mindestens 8 Zeichen", secret = true)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill("Speichern unter …", {
                scope.launch { val text = withContext(Dispatchers.Default) { Setup.toFile(Setup.export(core), pass) }; save("CineLite-Konfiguration.json", text); pass = "" }
            }, enabled = pass.length >= 8)
        }
    }
    Text("Dieses Gerät", style = Txt.Section, modifier = Modifier.padding(top = 12.dp))
    if (ui.tv || host.kind == HostKind.DESKTOP) { if (phone) PhoneSetup(core, nav) { } else Pill("Mit dem Handy ausfüllen", { phone = true }) }
    ImportFile(core) { msg = "Übernommen." }
    RedeemCode(core, null) { msg = "Übernommen." }
}

/** Match preview: nothing is stored before "Übernehmen". */
@Composable
fun LetterboxdScreen(core: CineCore, files: Map<String, String>, nav: Navigator) {
    var checked by remember { mutableIntStateOf(0) }
    val films = remember(files) { Letterboxd.parse(files) }
    var result by remember { mutableStateOf<List<LetterboxdMatch>?>(null) }
    var off by remember { mutableStateOf(emptySet<String>()) }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(films) { result = Letterboxd.match(core.repo, films) { checked = it } }
    val matches = result
    PosterGrid("grid|letterboxd") {
        item("head", { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Letterboxd-Import", style = Txt.Title)
                val hits = matches.orEmpty().filter { it.match != null && it.match.key !in off }
                val misses = matches.orEmpty().filter { it.match == null }
                when {
                    films.isEmpty() -> Text("In den Dateien stehen keine Filme. Gebraucht werden watched.csv, watchlist.csv oder ratings.csv.", style = Txt.Body)
                    matches == null -> Text("$checked von ${films.size} Filmen abgeglichen", style = Txt.Body)
                    message != null -> Text(message.orEmpty(), style = Txt.Section)
                    else -> {
                        Text("${hits.size} Filme für ${core.library.activeProfileNow().name}. Antippen nimmt einen Film heraus.", style = Txt.Body)
                        if (misses.isNotEmpty()) Text("Nicht gefunden: " + misses.take(12).joinToString(", ") { it.film.title } + if (misses.size > 12) " und ${misses.size - 12} weitere" else "", style = Txt.Meta, color = Obsidian.Dim)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Pill("${hits.size} übernehmen", { message = "${Letterboxd.commit(core.library, hits)} Einträge übernommen." }, Icons.Filled.Check, PillKind.PRIMARY, enabled = hits.isNotEmpty())
                            Pill("Abbrechen", { nav.back() })
                        }
                    }
                }
            }
        }
        if (matches != null && message == null) matches.mapNotNull { r -> r.match?.let { r.film to it } }.distinctBy { it.second.key }.let { list ->
            items(list.size, { list[it].second.key }, contentType = { "poster" }) { i ->
                val (film, m) = list[i]
                Box(Modifier.drawBehind { }.then(if (m.key in off) Modifier.alphaHalf() else Modifier)) {
                    PosterCard(
                        m, { off = if (m.key in off) off - m.key else off + m.key }, width = null,
                        note = if (m.key in off) "wird übersprungen" else listOfNotNull(if (film.watched) "gesehen" else "Watchlist", film.stars?.let { "$it Sterne" }).joinToString("  ·  ")
                    )
                }
            }
        }
    }
}

private fun Modifier.alphaHalf() = this.then(Modifier.drawWithCache { onDrawWithContent { drawContent(); drawRect(Obsidian.Bg, alpha = 0.6f) } })

/** Fits the picture to a projector that cuts off its edges: the frame has to be completely visible. */
@Composable
fun OverscanScreen(core: CineCore, onDone: () -> Unit) {
    val cfg by core.settings.config.collectAsState()
    val o = cfg.overscan
    fun set(block: (Overscan) -> Overscan) = core.settings.update { it.copy(overscan = block(it.overscan)) }
    PlatformBackHandler(true, onDone)
    Box(Modifier.fillMaxSize().background(Obsidian.Bg)) {
        Box(
            Modifier.fillMaxSize().padding(start = o.left.dp, top = o.top.dp, end = o.right.dp, bottom = o.bottom.dp)
                .drawBehind { drawRect(Obsidian.Text, style = Stroke(2.dp.toPx())) }
        )
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Bildrand anpassen", style = Txt.Title)
            Text("Schiebe jede Seite so weit nach innen, bis der weiße Rahmen rundum zu sehen ist.", style = Txt.Body)
            Row(horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                Stepper("Oben", o.top, 0..96, 4, "", Modifier.firstFocus()) { v -> set { it.copy(top = v) } }
                Stepper("Unten", o.bottom, 0..96, 4, "") { v -> set { it.copy(bottom = v) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                Stepper("Links", o.left, 0..120, 4, "") { v -> set { it.copy(left = v) } }
                Stepper("Rechts", o.right, 0..120, 4, "") { v -> set { it.copy(right = v) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Pill("Fertig", onDone, kind = PillKind.PRIMARY)
                Pill("Standard", { set { Overscan() } })
            }
        }
    }
}
