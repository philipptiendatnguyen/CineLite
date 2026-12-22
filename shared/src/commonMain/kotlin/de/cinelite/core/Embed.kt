package de.cinelite.core

import okio.ByteString.Companion.encodeUtf8
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.appendPathSegments
import kotlinx.serialization.Serializable

/** What to play: a movie, a TV episode or an anime episode (AniList id). */
@Serializable
data class PlayTarget(
    val media: Media,
    val season: Int = 1,
    val episode: Int = 1,
    val startSeconds: Long = 0,
    val anilistId: Long? = null
) {
    val mediaKey: String get() = media.key
    val isEpisodic: Boolean get() = media.type == "tv" || anilistId != null
}

data class EmbedOptions(
    val color: String = "D4A86A",
    val autoplay: Boolean = true,
    val nextEpisode: Boolean = true,
    val episodeSelector: Boolean = true,
    val autoplayNextEpisode: Boolean = true,
    val progress: Long = 0
)

/**
 * Route/query builder for the user-configured embed provider (no provider is built in):
 * `/movie/{tmdbId}`, `/tv/{tmdbId}/{season}/{episode}`, `/anime/{anilistId}/{episode}`.
 */
object Embed {
    /** Minimal player page for a plain stream, for desktop web views that would download the file instead. */
    fun streamPage(url: String, start: Long): String {
        val safe = url.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")
        val html = "<!doctype html><meta name=\"referrer\" content=\"no-referrer\"><style>html,body{margin:0;height:100%;background:#000}video{display:block;width:100%;height:100%}</style>" +
            "<video src=\"$safe#t=$start\" controls autoplay></video>"
        return "data:text/html;base64," + html.encodeUtf8().base64()
    }

    /** Normalizes user input ("example.org/de/" -> "https://example.org/de"); null if unusable. */
    fun normalizeBase(raw: String?): String? {
        val t = raw?.trim().orEmpty()
        if (t.isEmpty()) return null
        val withScheme = if ("://" in t) t else "https://$t"
        val url = runCatching { Url(withScheme) }.getOrNull() ?: return null
        if (url.protocol.name != "https" && url.protocol.name != "http") return null
        if (url.host.isBlank() || '.' !in url.host) return null
        val path = url.encodedPath.trimEnd('/')
        val port = if (url.specifiedPort != 0 && url.specifiedPort != url.protocol.defaultPort) ":${url.specifiedPort}" else ""
        return "${url.protocol.name}://${url.host}$port$path"
    }

    /** Registrable host used to lock main-frame navigation (subdomains allowed). */
    fun lockHost(base: String): String? = runCatching { Url(base).host.lowercase().removePrefix("www.") }.getOrNull()

    fun hostAllowed(host: String?, lock: String?): Boolean {
        if (lock == null) return true
        val h = host?.lowercase() ?: return false
        return h == lock || h.endsWith(".$lock")
    }

    fun url(base: String, t: PlayTarget, o: EmbedOptions): String {
        val b = URLBuilder(normalizeBase(base) ?: base)   // defensive: no trailing / double slashes
        when {
            t.anilistId != null -> b.appendPathSegments("anime", "${t.anilistId}", "${t.episode}")
            t.media.type == "tv" -> b.appendPathSegments("tv", "${t.media.id}", "${t.season}", "${t.episode}")
            else -> b.appendPathSegments("movie", "${t.media.id}")
        }
        val q = b.parameters
        q.append("color", o.color.removePrefix("#").uppercase())
        q.append("autoplay", "${o.autoplay}")
        if (t.isEpisodic) {
            q.append("nextEpisode", "${o.nextEpisode}")
            q.append("episodeSelector", "${o.episodeSelector}")
            q.append("autoplayNextEpisode", "${o.autoplayNextEpisode}")
        }
        if (o.progress > 5) q.append("progress", "${o.progress}")
        return b.buildString()
    }
}

/** Defense-in-depth ad/tracker shield shared by every platform's embed player. */
object AdShield {
    private val domains = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
        "ads.google.com", "google-analytics.com", "googletagmanager.com", "analytics.google.com",
        "connect.facebook.net", "pixel.facebook.com",
        "adnxs.com", "adsrvr.org", "rubiconproject.com", "pubmatic.com", "openx.net",
        "casalemedia.com", "smartadserver.com", "criteo.com", "criteo.net",
        "taboola.com", "outbrain.com", "mgid.com", "revcontent.com", "zergnet.com",
        "popads.net", "popcash.net", "popmyads.com", "propellerads.com", "propellerclick.com",
        "onclickads.net", "onclkds.com", "adsterra.com", "highperformanceformat.com",
        "hilltopads.net", "hilltopads.com", "exoclick.com", "exosrv.com", "juicyads.com",
        "trafficjunky.net", "trafficfactory.biz", "clickadu.com", "ad-maven.com", "admaven.com",
        "adcash.com", "revenuehits.com", "histats.com", "scorecardresearch.com", "quantserve.com",
        "hotjar.com", "mixpanel.com", "segment.io", "amplitude.com",
        "mc.yandex.ru", "an.yandex.ru", "adsco.re", "adtng.com", "tsyndicate.com",
        "bncloudfl.com", "tzegilo.com", "fleraprt.com", "gleersoaph.net", "whukroal.net",
        "bytogeticr.com", "limurol.com", "shukriya90.com"
    )

    fun hostBlocked(host: String?): Boolean {
        var h = host?.lowercase() ?: return false
        while (true) {
            if (h in domains) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
        }
    }

    fun urlBlocked(host: String?, path: String?): Boolean {
        if (hostBlocked(host)) return true
        val p = path?.lowercase() ?: return false
        return p.contains("adsbygoogle") || p.contains("/popunder") || p.contains("/pop.js") || p.contains("pagead/")
    }

    fun urlBlocked(url: String): Boolean {
        val u = runCatching { Url(url) }.getOrNull() ?: return false
        return urlBlocked(u.host, u.encodedPath)
    }
}
