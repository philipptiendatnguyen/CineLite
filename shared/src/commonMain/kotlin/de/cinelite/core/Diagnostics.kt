package de.cinelite.core

private val secretParam = Regex("""(api_key|apikey|x-emby-token|token|access_token|refresh_token|client_secret|pin)=[^&\s\]]+""", RegexOption.IGNORE_CASE)
private val bearer = Regex("""Bearer\s+\S+""", RegexOption.IGNORE_CASE)

/** Removes credentials that exception messages may carry (request URLs with api_key, auth headers). */
fun maskSecrets(text: String): String = text.replace(secretParam) { "${it.groupValues[1]}=***" }.replace(bearer, "Bearer ***")

/**
 * Compact on-screen diagnostic: `STAGE · host/path · HTTP 401 – message` or `STAGE · host/path · UnknownHostException: …`.
 * Never contains a key or token.
 */
fun Throwable.diagnostic(stage: String): String {
    val path = (this as? TmdbCallException)?.path
    val cause = (this as? TmdbCallException)?.cause ?: this
    val what = when (cause) {
        is TmdbException -> "HTTP ${cause.code} – ${cause.message}"
        else -> {
            val name = cause::class.simpleName ?: "Fehler"
            val msg = cause.message?.lineSequence()?.firstOrNull()?.take(140)
            if (msg.isNullOrBlank()) name else "$name: $msg"
        }
    }
    return maskSecrets(buildString {
        append(stage)
        if (path != null) append(" · api.themoviedb.org/3/").append(path)
        append(" · ").append(what)
    })
}
