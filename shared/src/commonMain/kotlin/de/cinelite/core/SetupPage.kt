package de.cinelite.core

import kotlinx.serialization.Serializable

/** What the phone form sends: settings plus optional files (Letterboxd CSVs, an encrypted config file). */
@Serializable
data class SetupForm(
    val bundle: ConfigBundle = ConfigBundle(),
    val letterboxd: Map<String, String> = emptyMap(),
    val configFile: String? = null,
    val configPassword: String? = null
)

/** A running setup page; it closes itself after one successful use or five minutes. */
interface SetupHost {
    val url: String
    val pin: String
    fun stop()
}

/**
 * Starts the one-shot setup page on the local network. [onSubmit] returns an error text to show on the
 * phone, or null when everything was accepted. Null on platforms without it (iPhone, iPad) or without a network.
 */
expect fun startSetupHost(onSubmit: suspend (SetupForm) -> String?): SetupHost?

/** Applies a submitted form; CSV files are handed to [onLetterboxd] for the preview on the big screen. */
suspend fun CineCore.acceptForm(f: SetupForm, onLetterboxd: (Map<String, String>) -> Unit): String? {
    if (!f.configFile.isNullOrBlank()) {
        val b = Setup.fromFile(f.configFile, f.configPassword.orEmpty()) ?: return "Das Passwort passt nicht zu dieser Datei."
        Setup.apply(this, b)?.let { return it }
    }
    Setup.apply(this, f.bundle)?.let { return it }
    if (f.letterboxd.isNotEmpty()) onLetterboxd(f.letterboxd)
    return null
}

object SetupPage {
    fun html(pin: String): String = """
<!doctype html><html lang="de"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>CineLite einrichten</title>
<style>
:root{color-scheme:dark}*{box-sizing:border-box}
body{margin:0;background:#08090c;color:#f5f1e8;font:16px/1.5 system-ui,sans-serif}
main{max-width:560px;margin:0 auto;padding:32px 20px 64px}
h1{font-size:28px;line-height:1.15;letter-spacing:-.02em;margin:0 0 8px}
p{color:#9e9890;margin:0 0 24px}
label{display:block;margin:16px 0 6px;font-weight:500}
input{width:100%;font:inherit;color:inherit;background:#12141a;border:1px solid #ffffff1f;border-radius:8px;padding:13px 14px}
input:focus{outline:2px solid #f5f1e8;outline-offset:1px}
small{display:block;color:#8a847b;margin-top:6px}
details{border-top:1px solid #ffffff1a;padding:16px 0}summary{font-weight:600;cursor:pointer}
button{width:100%;margin-top:24px;font:inherit;font-weight:600;color:#08090c;background:#f5f1e8;border:0;border-radius:99px;padding:15px}
button:disabled{opacity:.5}#m{margin-top:16px;min-height:24px}
</style><main>
<h1>CineLite einrichten</h1><p>Was du hier einträgst, geht direkt an dein Gerät im selben WLAN. Leere Felder ändern nichts.</p>
<form id="f" autocomplete="off">
<label for="tmdb">TMDB API-Key oder Token</label><input id="tmdb" type="password" autocapitalize="off">
<small>Kostenlos unter themoviedb.org, Einstellungen, API.</small>
<label for="embed">Adresse deines Web-Players</label><input id="embed" inputmode="url" autocapitalize="off" placeholder="https://">
<details><summary>Jellyfin oder Emby</summary>
<label for="jurl">Serveradresse</label><input id="jurl" inputmode="url" autocapitalize="off" placeholder="http://192.168.1.10:8096">
<label for="jkey">API-Schlüssel</label><input id="jkey" type="password"></details>
<details><summary>Synchronisierung</summary>
<label for="surl">Eigener Sync-Server</label><input id="surl" inputmode="url" autocapitalize="off" placeholder="http://192.168.1.10:8787">
<label for="stok">Server-Token</label><input id="stok" type="password">
<label for="pat">oder: GitHub-Token (Scope gist)</label><input id="pat" type="password">
<label for="gist">Gist-ID</label><input id="gist" autocapitalize="off"></details>
<details><summary>Trakt und AniList</summary>
<label for="tid">Trakt Client-ID</label><input id="tid" autocapitalize="off">
<label for="tsec">Trakt Client-Secret</label><input id="tsec" type="password">
<label for="aid">AniList Client-ID</label><input id="aid" inputmode="numeric">
<label for="atok">AniList-Token</label><input id="atok" type="password"></details>
<details><summary>Dateien</summary>
<label for="lb">Letterboxd-Export</label><input id="lb" type="file" accept=".csv,text/csv" multiple>
<small>watched.csv, watchlist.csv und ratings.csv. Die Vorschau erscheint auf dem Gerät.</small>
<label for="cfg">CineLite-Konfiguration</label><input id="cfg" type="file" accept=".json,application/json">
<label for="pw">Passwort der Konfiguration</label><input id="pw" type="password"></details>
<button id="b">An Gerät senden</button><div id="m" role="status"></div></form></main>
<script>
const v=i=>document.getElementById(i).value.trim(),m=document.getElementById('m'),b=document.getElementById('b');
document.getElementById('f').onsubmit=async e=>{e.preventDefault();b.disabled=true;m.textContent='Wird geprüft …';
const s={},x={secrets:s};
if(v('tmdb'))x.tmdbKey=v('tmdb');if(v('embed'))x.embedUrl=v('embed');
if(v('jurl')){x.sources=[{id:'media',name:'Jellyfin',kind:'jellyfin',url:v('jurl').replace(/\/+$/,'')}];if(v('jkey'))s.src_media=v('jkey')}
if(v('surl'))x.serverUrl=v('surl');if(v('stok'))s.sync_token=v('stok');
if(v('pat'))s.github_pat=v('pat');if(v('gist'))x.gistId=v('gist');
if(v('tid'))s.trakt_client_id=v('tid');if(v('tsec'))s.trakt_client_secret=v('tsec');
if(v('aid'))s.anilist_client_id=v('aid');if(v('atok'))s.anilist_token=v('atok');
try{const o={bundle:x,letterboxd:{}};
for(const f of document.getElementById('lb').files)o.letterboxd[f.name]=await f.text();
const c=document.getElementById('cfg').files[0];if(c){o.configFile=await c.text();o.configPassword=v('pw')}
const r=await fetch('/save?pin=$pin',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(o)});
const j=await r.json();if(j.error)throw Error(j.error);
m.textContent='Übernommen. Du kannst diese Seite schließen.'}catch(e){m.textContent=e.message||'Das Gerät ist nicht erreichbar.';b.disabled=false}};
</script></html>
""".trim()

    fun closed(): String = "<!doctype html><html lang=\"de\"><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width\"><title>CineLite</title>" +
        "<body style=\"background:#08090c;color:#f5f1e8;font:16px system-ui;padding:32px\">Der PIN stimmt nicht oder die Seite ist abgelaufen. Scanne den aktuellen Code auf dem Gerät.</body></html>"
}
