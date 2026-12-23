package de.cinelite.core

import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// Compiled into both the Android and the desktop target.

actual fun secureRandom(size: Int): ByteArray = ByteArray(size).also { SecureRandom().nextBytes(it) }

actual fun localIpv4(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback && !it.isVirtual && !it.isPointToPoint }
        .sortedBy { n -> if (listOf("wlan", "eth", "en").any { n.name.startsWith(it) }) 0 else 1 }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }
        .map { it.hostAddress.orEmpty() }
        // Home routers hand out 192.168.x or 10.x; 172.16-31 is mostly virtual machines and containers.
        .sortedBy { if (it.startsWith("172.")) 1 else 0 }
}.getOrDefault(emptyList())

actual fun startSetupHost(onSubmit: suspend (SetupForm) -> String?): SetupHost? {
    val ip = localIpv4().firstOrNull() ?: return null
    return runCatching { LanSetupHost(ip, onSubmit) }.getOrNull()
}

/** One small HTTP server for one form: bound to the LAN address, PIN on every request, five wrong PINs end it. */
internal class LanSetupHost(ip: String, private val onSubmit: suspend (SetupForm) -> String?, lifetimeMs: Long = 5 * 60_000L) : SetupHost {
    private val socket = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(InetAddress.getByName(ip), 0), 8) }
    private val pool = Executors.newScheduledThreadPool(3) { r -> Thread(r, "cinelite-setup").apply { isDaemon = true } }
    private val wrong = AtomicInteger()
    override val pin = Codes.pin()
    override val url = "http://$ip:${socket.localPort}/?pin=$pin"

    init {
        pool.execute { while (!socket.isClosed) runCatching { socket.accept() }.onSuccess { s -> pool.execute { serve(s) } } }
        pool.schedule(::stop, lifetimeMs, TimeUnit.MILLISECONDS)
    }

    override fun stop() {
        runCatching { socket.close() }
        pool.shutdownNow()
    }

    private fun serve(s: Socket) = s.use { c ->
        runCatching {
            c.soTimeout = 10_000
            val input = BufferedInputStream(c.getInputStream())
            val request = readLine(input)?.split(' ') ?: return@runCatching
            var length = 0
            while (true) {
                val h = readLine(input)?.takeIf { it.isNotEmpty() } ?: break
                if (h.startsWith("content-length:", true)) length = h.substringAfter(':').trim().toIntOrNull() ?: 0
            }
            val method = request.getOrElse(0) { "" }
            val target = request.getOrElse(1) { "/" }
            val path = target.substringBefore('?')
            if (method == "GET" && path != "/") return@runCatching reply(c, 404, "text/plain", "")
            if (target.substringAfter("pin=", "").substringBefore('&') != pin) {
                reply(c, 403, "text/html", SetupPage.closed())
                if (wrong.incrementAndGet() >= 5) stop()
                return@runCatching
            }
            if (method == "GET") return@runCatching reply(c, 200, "text/html", SetupPage.html(pin))
            if (method != "POST" || path != "/save") return@runCatching reply(c, 404, "text/plain", "")
            if (length !in 1..MAX_BODY) return@runCatching reply(c, 413, "application/json", json("Die Dateien sind zu groß."))
            val body = ByteArray(length)
            var at = 0
            while (at < length) { val n = input.read(body, at, length - at); if (n < 0) break; at += n }
            val error = runCatching { SyncJson.decodeFromString(SetupForm.serializer(), body.decodeToString()) }
                .fold({ f -> runCatching { runBlocking { onSubmit(f) } }.getOrElse { maskSecrets(it.message ?: "Das hat nicht geklappt.") } }, { "Die Eingaben waren nicht lesbar." })
            // The door closes before the answer goes out: whoever has it must not get in a second time.
            if (error == null) socket.close()
            reply(c, 200, "application/json", json(error))
            if (error == null) stop()
        }
        // Hanging up with unread data cuts the line, and the answer may be lost on the way.
        runCatching {
            c.shutdownOutput()
            c.soTimeout = 1_000
            val rest = ByteArray(8_192)
            while (c.getInputStream().read(rest) >= 0) Unit
        }
        Unit
    }

    private fun json(error: String?) = if (error == null) "{\"ok\":true}" else "{\"error\":${kotlinx.serialization.json.JsonPrimitive(error)}}"

    private fun readLine(i: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = i.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length > 8_192) return null
            sb.append(b.toChar())
        }
    }

    private fun reply(s: Socket, code: Int, type: String, text: String) {
        val body = text.encodeToByteArray()
        s.getOutputStream().run {
            write(
                ("HTTP/1.1 $code OK\r\nContent-Type: $type; charset=utf-8\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\n" +
                    "Referrer-Policy: no-referrer\r\nX-Frame-Options: DENY\r\nConnection: close\r\n\r\n").encodeToByteArray()
            )
            write(body)
            flush()
        }
    }

    private companion object { const val MAX_BODY = 16 * 1024 * 1024 }
}
