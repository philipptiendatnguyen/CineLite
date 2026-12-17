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

    fun bridge(sendExpr: String): String = """
        (function(){
          if (window.__cineBridge) return; window.__cineBridge = 1;
          function send(o){ try { var s = JSON.stringify(o); $sendExpr; } catch(e){} }
          window.addEventListener('message', function(ev){
            try {
              var m = (typeof ev.data === 'string') ? JSON.parse(ev.data) : ev.data;
              if (!m) return;
              var d = m.data;
              if (typeof d === 'string') { try { d = JSON.parse(d); } catch(e){ d = null; } }
              if (m.type === 'PLAYER_EVENT' && d) { send({type:'player', data:d}); }
              else if (m.type === 'MEDIA_DATA' && d) { send({type:'media', data:d}); }
              else if (typeof m.currentTime === 'number') { send({type:'player', data:m}); }
            } catch(e){}
          }, false);
          setInterval(function(){
            try {
              var v = document.querySelector('video');
              if (v && v.duration > 0) {
                send({type:'player', data:{event:(v.paused ? 'pause' : 'timeupdate'), currentTime:v.currentTime, duration:v.duration}});
              }
            } catch(e){}
          }, 5000);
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

    private val CONTROL = """
        function(cmd, delta){
          var vids = [];
          try { document.querySelectorAll('video').forEach(function(v){ vids.push(v); }); } catch(e){}
          try {
            document.querySelectorAll('iframe').forEach(function(f){
              try { f.contentDocument.querySelectorAll('video').forEach(function(v){ vids.push(v); }); } catch(e){}
            });
          } catch(e){}
          if (vids.length > 0) {
            var v = vids[0];
            try {
              if (cmd === 'toggle') { if (v.paused) { v.play(); } else { v.pause(); } }
              else if (cmd === 'play') { v.play(); }
              else if (cmd === 'pause') { v.pause(); }
              else { v.currentTime = Math.max(0, v.currentTime + delta); }
              return 'ok';
            } catch(e){}
          }
          try {
            var command = (cmd === 'toggle') ? 'togglePlay' : cmd;
            var payload = JSON.stringify({ type: 'PLAYER_COMMAND', command: command, delta: delta });
            document.querySelectorAll('iframe').forEach(function(f){
              try { f.contentWindow.postMessage(payload, '*'); } catch(e){}
            });
          } catch(e){}
          return 'fallback';
        }
    """.trimIndent()

    /** cmd: toggle | play | pause | seek (delta seconds). */
    fun control(cmd: String, delta: Int): String = "($CONTROL)('$cmd',$delta)"
}

/** One normalized update from the embed (PLAYER_EVENT or MEDIA_DATA). */
data class PlayerUpdate(
    val event: String,
    val currentTime: Double,
    val duration: Double,
    val season: Int?,
    val episode: Int?
) {
    val paused: Boolean?
        get() = when (event) {
            "pause", "ended", "complete" -> true
            "play", "playing", "timeupdate", "seeked" -> false
            else -> null
        }
    val terminal: Boolean get() = event == "pause" || event == "ended" || event == "complete"
}

object PlayerEvents {
    /** Parses a bridge payload; [tmdbId] selects the matching MEDIA_DATA entry. */
    fun parse(payload: String, tmdbId: Long): PlayerUpdate? = runCatching {
        val root = LenientJson.parseToJsonElement(payload).jsonObject
        val data = root["data"] as? JsonObject ?: root
        when (root["type"]?.prim()) {
            "media" -> parseMediaData(data, tmdbId)
            else -> parsePlayerEvent(data)
        }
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
