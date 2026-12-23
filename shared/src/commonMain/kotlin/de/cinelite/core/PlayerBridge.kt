package de.cinelite.core

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * JS payloads shared by every PlatformEmbedPlayer. The bridge forwards the embed's
 * window.postMessage traffic (`PLAYER_EVENT`, `MEDIA_DATA`, raw `{currentTime,duration}`) plus a
 * same-origin <video> poll to native code through a platform-specific `send` expression.
 */
object PlayerJs {
    /** Android @JavascriptInterface name. */
    const val ANDROID_NAME = "CineLiteBridge"
    /** WKScriptMessageHandler name (iOS + macOS). */
    const val WEBKIT_NAME = "cinelite"

    const val SEND_ANDROID = "CineLiteBridge.onEvent(s)"
    const val SEND_WEBKIT = "window.webkit.messageHandlers.cinelite.postMessage(s)"
    /** SWT BrowserFunction (Windows WebView2 player). */
    const val SEND_SWT = "window.cineliteSend && window.cineliteSend(s)"
    const val SEND_CEF = "window.cefQuery({request: s, persistent: false, onSuccess: function(){}, onFailure: function(){}})"

    /**
     * Runs in every frame. Commands travel down the frame tree as `CINELITE_CMD` messages, so a player in a
     * cross-origin iframe can be paused and moved exactly like one on the page itself.
     */
    fun bridge(sendExpr: String): String = """
        (function(){
          if (window.__cineBridge) return; window.__cineBridge = 1;
          // Its age tells a page that is being replaced from the one that takes its place.
          function send(o){ try { o.age = performance.now(); var s = JSON.stringify(o); $sendExpr; } catch(e){} }
          var fx = null, mode = 0, refused = false;
          function video(){ return document.querySelector('video'); }
          function audio(){
            var v = video();
            if (!v || (fx && fx.v === v && fx.mode === mode) || (!mode && !fx)) return;
            try {
              if (!fx || fx.v !== v) {
                // A foreign stream without CORS would turn silent once it runs through Web Audio: leave it alone.
                var src = v.currentSrc || '';
                if (!src) return;
                var ok = src.indexOf('blob:') === 0 || src.indexOf(location.origin + '/') === 0 || v.crossOrigin !== null;
                var C = window.AudioContext || window.webkitAudioContext;
                if (!ok || !C) { if (!refused) { refused = true; send({type:'audio', ok:false}); } return; }
                var c = (fx && fx.c) || new C();
                if (c.state !== 'running') { c.resume(); fx = {c:c}; return; }
                var comp = c.createDynamicsCompressor(), eq = c.createBiquadFilter(), gain = c.createGain();
                fx = {v:v, c:c, src:c.createMediaElementSource(v), comp:comp, eq:eq, gain:gain};
                eq.type = 'peaking'; eq.frequency.value = 2500; eq.Q.value = 0.9;
              }
              fx.mode = mode;
              [fx.src, fx.comp, fx.eq, fx.gain].forEach(function(n){ n.disconnect(); });
              if (!mode) { fx.src.connect(fx.c.destination); return; }
              fx.comp.threshold.value = -38; fx.comp.knee.value = 24; fx.comp.ratio.value = 6;
              fx.comp.attack.value = 0.006; fx.comp.release.value = 0.3;
              fx.eq.gain.value = (mode === 2) ? 6 : 0;
              fx.gain.gain.value = 1.5;
              fx.src.connect(fx.comp); fx.comp.connect(fx.eq); fx.eq.connect(fx.gain); fx.gain.connect(fx.c.destination);
              send({type:'audio', ok:true});
            } catch(e) { refused = true; send({type:'audio', ok:false}); }
          }
          window.__cineCmd = function(cmd, n){
            if (cmd === 'audio') { mode = n; audio(); }
            var v = video(), done = false;
            if (v) try {
              if (cmd === 'toggle') { if (v.paused) v.play(); else v.pause(); done = true; }
              else if (cmd === 'play') { v.play(); done = true; }
              else if (cmd === 'pause') { v.pause(); done = true; }
              else if (cmd === 'seek') { v.currentTime = Math.max(0, v.currentTime + n); done = true; }
              else if (cmd === 'seekTo') { v.currentTime = Math.max(0, n); done = true; }
            } catch(e){}
            if (!done) document.querySelectorAll('iframe').forEach(function(f){
              try {
                f.contentWindow.postMessage({type:'CINELITE_CMD', cmd:cmd, n:n}, '*');
                if (cmd !== 'audio') f.contentWindow.postMessage(JSON.stringify({type:'PLAYER_COMMAND', command:(cmd === 'toggle' ? 'togglePlay' : cmd), delta:n}), '*');
              } catch(e){}
            });
            return done ? 'ok' : 'fallback';
          };
          window.addEventListener('message', function(ev){
            try {
              var m = (typeof ev.data === 'string') ? JSON.parse(ev.data) : ev.data;
              if (!m) return;
              if (m.type === 'CINELITE_CMD') { if (ev.source === window.parent) window.__cineCmd(m.cmd, m.n); return; }
              var d = m.data;
              if (typeof d === 'string') { try { d = JSON.parse(d); } catch(e){ d = null; } }
              if (m.type === 'PLAYER_EVENT' && d) { send({type:'player', data:d}); }
              else if (m.type === 'MEDIA_DATA' && d) { send({type:'media', data:d}); }
              else if (typeof m.currentTime === 'number') { send({type:'player', data:m}); }
            } catch(e){}
          }, false);
          var last = '', tick = 0;
          setInterval(function(){
            try {
              var v = video();
              if (!v || !(v.duration > 0)) return;
              if (mode) audio();
              var ev = v.ended ? 'ended' : (v.paused ? 'pause' : 'playing');
              // Unchanged states are repeated every five seconds only.
              if (ev === last && ev !== 'playing' && ++tick % 5) return;
              last = ev;
              send({type:'player', data:{event:ev, currentTime:v.currentTime, duration:v.duration}});
            } catch(e){}
          }, 1000);
        })();
    """.trimIndent()
    /** Playback state of the first same-origin <video>: "none" | "paused" | "playing". */
    val STATE = """
        (function(){
          try { var v = document.querySelector('video'); if (!v) return 'none'; return v.paused ? 'paused' : 'playing'; }
          catch(e){ return 'none'; }
        })()
    """.trimIndent()

    /**
     * One-shot, read-only <video> diagnostics (top document + same-origin iframes) as a JSON string:
     * `{found, readyState, networkState, paused, ended, currentTime, error, errorMsg, src, width, iframes}`.
     */
    val PROBE = """
        (function(){
          try {
            var v = document.querySelector('video');
            var frames = document.querySelectorAll('iframe');
            if (!v) {
              for (var i = 0; i < frames.length && !v; i++) {
                try { v = frames[i].contentDocument.querySelector('video'); } catch(e){}
              }
            }
            if (!v) return JSON.stringify({found:false, iframes:frames.length});
            var err = v.error;
            return JSON.stringify({found:true, readyState:v.readyState, networkState:v.networkState,
              paused:v.paused, ended:v.ended, currentTime:v.currentTime, error:(err ? err.code : 0),
              errorMsg:((err && err.message) || ''), src:(v.currentSrc || v.src || ''),
              width:v.videoWidth, iframes:frames.length});
          } catch(e) { return JSON.stringify({found:false, iframes:0, exception:String(e)}); }
        })()
    """.trimIndent()

    /** Pauses every reachable <video> and notifies cross-origin players. */
    val PAUSE_ALL = """
        (function(){
          try { document.querySelectorAll('video').forEach(function(v){ v.pause(); }); } catch(e){}
          try {
            var p = JSON.stringify({type:'PLAYER_COMMAND', command:'pause'});
            document.querySelectorAll('iframe').forEach(function(f){ try { f.contentWindow.postMessage(p, '*'); } catch(e){} });
          } catch(e){}
        })();
    """.trimIndent()

    /** cmd: toggle | play | pause | seek (delta seconds) | seekTo (seconds) | audio ([NightAudio] mode). Answers "ok" or "fallback". */
    fun control(cmd: String, value: Int): String = "(window.__cineCmd ? window.__cineCmd('$cmd',$value) : 'fallback')"

    /** Evening dimmer for players that are drawn above the app's own UI (desktop, iOS): one flat layer, no filter. */
    fun dimmer(dim: Int, warm: Int): String {
        val w = warm.coerceIn(0, 60) / 100.0 * 0.35
        val k = dim.coerceIn(0, 70) / 100.0
        return "(function(){var d=document.getElementById('__cineDim');if(!d){if(${dim + warm}===0)return;d=document.createElement('div');d.id='__cineDim';" +
            "d.style.cssText='position:fixed;inset:0;pointer-events:none;z-index:2147483647';document.documentElement.appendChild(d);}" +
            "d.style.background='linear-gradient(rgba(0,0,0,$k),rgba(0,0,0,$k)),rgba(255,120,20,$w)';})()"
    }

    /** True when the page reported that its sound cannot be processed (foreign stream without CORS). */
    fun audioRefused(payload: String): Boolean = payload.startsWith("{\"type\":\"audio\"") && "false" in payload
}
/** One normalized update from the embed (PLAYER_EVENT or MEDIA_DATA). */
data class PlayerUpdate(
    val event: String,
    val currentTime: Double,
    val duration: Double,
    val season: Int?,
    val episode: Int?,
    /** How long the web page that reports has been there, in ms; native players leave it out. */
    val age: Double? = null
) {
    /** Null: only tells where the film is. Pages send that while it stands still, too. */
    val paused: Boolean?
        get() = when (event) {
            "pause", "ended", "complete" -> true
            "play", "playing" -> false
            else -> null
        }
    val ended: Boolean get() = event == "ended" || event == "complete"
    val terminal: Boolean get() = event == "pause" || ended
}

object PlayerEvents {
    /** Parses a bridge payload; [tmdbId] selects the matching MEDIA_DATA entry. */
    fun parse(payload: String, tmdbId: Long): PlayerUpdate? = runCatching {
        val root = LenientJson.parseToJsonElement(payload).jsonObject
        val data = root["data"] as? JsonObject ?: root
        when (root["type"]?.prim()) {
            "media" -> parseMediaData(data, tmdbId)
            else -> parsePlayerEvent(data)
        }?.copy(age = root["age"].num())
    }.getOrNull()

    private fun parsePlayerEvent(d: JsonObject): PlayerUpdate? {
        val pos = d["currentTime"].num() ?: return null
        if (pos < 0 || pos.isNaN()) return null
        val dur = d["duration"].num()?.takeIf { it > 0 && !it.isInfinite() } ?: -1.0
        return PlayerUpdate(
            event = d["event"]?.prim() ?: "timeupdate",
            currentTime = pos,
            duration = dur,
            season = d["season"].int()?.takeIf { it > 0 },
            episode = d["episode"].int()?.takeIf { it > 0 }
        )
    }

    /**
     * MEDIA_DATA carries the embed's own watch-progress store, keyed by id (`123`, `tv-123`, ...):
     * `{progress:{watched,duration}, last_season_watched, last_episode_watched}`.
     */
    private fun parseMediaData(d: JsonObject, tmdbId: Long): PlayerUpdate? {
        val id = tmdbId.toString()
        val entry = (d[id] ?: d["movie-$id"] ?: d["tv-$id"] ?: d.entries.firstOrNull { (k, v) ->
            k.endsWith(id) || (v as? JsonObject)?.get("id")?.prim() == id
        }?.value) as? JsonObject ?: (if (d["progress"] != null) d else return null)
        val progress = entry["progress"] as? JsonObject
        val watched = progress?.get("watched").num() ?: entry["currentTime"].num() ?: return null
        val dur = progress?.get("duration").num() ?: entry["duration"].num() ?: -1.0
        return PlayerUpdate(
            event = "timeupdate",
            currentTime = watched,
            duration = dur,
            season = (entry["last_season_watched"] ?: entry["season"]).int()?.takeIf { it > 0 },
            episode = (entry["last_episode_watched"] ?: entry["episode"]).int()?.takeIf { it > 0 }
        )
    }

    private fun JsonElement.prim(): String? = (this as? JsonPrimitive)?.content
    private fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.let { it.doubleOrNull ?: it.content.toDoubleOrNull() }
    private fun JsonElement?.int(): Int? = (this as? JsonPrimitive)?.let { it.intOrNull ?: it.content.toDoubleOrNull()?.toInt() }
}
