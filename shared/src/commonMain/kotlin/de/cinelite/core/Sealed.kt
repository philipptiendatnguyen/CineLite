package de.cinelite.core

import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import kotlin.random.Random

/** Random bytes from the operating system's secure generator. */
expect fun secureRandom(size: Int): ByteArray

/**
 * Password encryption for config files and device links, the same on every platform.
 * Key: PBKDF2-HMAC-SHA256. Cipher: HMAC-SHA256 in counter mode, then HMAC-SHA256 over salt and
 * ciphertext (encrypt-then-MAC), so a wrong password or a changed byte is always detected.
 */
object Sealed {
    private const val MAGIC = "CLS1"
    private const val ITERATIONS = 60_000
    private const val SALT = 16
    private const val TAG = 32

    fun pbkdf2(password: String, salt: ByteString, iterations: Int, length: Int): ByteString {
        val key = password.encodeUtf8()
        val out = Buffer()
        var block = 1
        while (out.size < length) {
            var u = Buffer().write(salt).writeInt(block).readByteString().hmacSha256(key)
            val acc = u.toByteArray()
            repeat(iterations - 1) {
                u = u.hmacSha256(key)
                for (i in acc.indices) acc[i] = (acc[i].toInt() xor u[i].toInt()).toByte()
            }
            out.write(acc)
            block++
        }
        return out.readByteString(length.toLong())
    }

    private fun stream(data: ByteString, key: ByteString): ByteString {
        val bytes = data.toByteArray()
        var counter = 0
        var i = 0
        while (i < bytes.size) {
            val pad = Buffer().writeInt(counter++).readByteString().hmacSha256(key)
            var j = 0
            while (j < pad.size && i < bytes.size) { bytes[i] = (bytes[i].toInt() xor pad[j].toInt()).toByte(); i++; j++ }
        }
        return bytes.toByteString()
    }

    fun seal(text: String, password: String): String {
        val salt = secureRandom(SALT).toByteString()
        val keys = pbkdf2(password, salt, ITERATIONS, 64)
        val body = stream(text.encodeUtf8(), keys.substring(0, 32))
        val tag = Buffer().write(salt).write(body).readByteString().hmacSha256(keys.substring(32))
        return MAGIC + Buffer().write(salt).write(body).write(tag).readByteString().base64()
    }

    /** Null when the password is wrong or the text was damaged. */
    fun open(sealed: String, password: String): String? {
        val t = sealed.trim()
        if (!t.startsWith(MAGIC)) return null
        val raw = t.removePrefix(MAGIC).decodeBase64() ?: return null
        if (raw.size < SALT + TAG) return null
        val salt = raw.substring(0, SALT)
        val body = raw.substring(SALT, raw.size - TAG)
        val keys = pbkdf2(password, salt, ITERATIONS, 64)
        val want = Buffer().write(salt).write(body).readByteString().hmacSha256(keys.substring(32))
        var diff = 0
        for (i in 0 until TAG) diff = diff or (want[i].toInt() xor raw[raw.size - TAG + i].toInt())
        return if (diff == 0) stream(body, keys.substring(0, 32)).utf8() else null
    }
}

/** Short codes people type with a remote: no 0/O, 1/I/L. */
object Codes {
    const val ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

    fun new(length: Int): String {
        val sb = StringBuilder()
        while (sb.length < length) for (b in secureRandom(length)) {
            val v = b.toInt() and 0xFF
            // Values past the last full multiple would favour the first letters.
            if (v < 256 - 256 % ALPHABET.length && sb.length < length) sb.append(ALPHABET[v % ALPHABET.length])
        }
        return sb.toString()
    }

    fun pin(): String = Random.nextInt(1000, 10_000).toString()
    fun clean(raw: String): String = raw.uppercase().filter { it in ALPHABET }
}
