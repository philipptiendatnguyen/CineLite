package de.cinelite.core

import kotlin.math.abs

/** QR code (byte mode, error correction M, versions 1 to 10) for setup and login addresses. ISO/IEC 18004. */
class QrCode private constructor(val size: Int, private val dark: Array<BooleanArray>) {
    operator fun get(x: Int, y: Int): Boolean = dark[y][x]

    companion object {
        // Per version 1..10 at level M: total codewords, error-correction codewords per block, block count.
        private val TOTAL = intArrayOf(26, 44, 70, 100, 134, 172, 196, 242, 292, 346)
        private val ECC = intArrayOf(10, 16, 26, 18, 24, 16, 18, 22, 22, 26)
        private val BLOCKS = intArrayOf(1, 1, 1, 2, 2, 4, 4, 4, 5, 5)
        private val ALIGN = arrayOf(
            intArrayOf(), intArrayOf(6, 18), intArrayOf(6, 22), intArrayOf(6, 26), intArrayOf(6, 30), intArrayOf(6, 34),
            intArrayOf(6, 22, 38), intArrayOf(6, 24, 42), intArrayOf(6, 26, 46), intArrayOf(6, 28, 50)
        )

        fun encode(text: String): QrCode {
            val data = text.encodeToByteArray()
            val version = (1..10).firstOrNull { v -> data.size * 8 + 4 + (if (v < 10) 8 else 16) <= dataCodewords(v) * 8 }
                ?: throw IllegalArgumentException("Text too long for a QR code")
            return Builder(version).build(codewords(data, version))
        }

        private fun dataCodewords(v: Int) = TOTAL[v - 1] - ECC[v - 1] * BLOCKS[v - 1]

        private fun codewords(data: ByteArray, v: Int): IntArray {
            val bits = ArrayList<Int>()
            fun put(value: Int, n: Int) { for (i in n - 1 downTo 0) bits.add(value shr i and 1) }
            put(4, 4)
            put(data.size, if (v < 10) 8 else 16)
            data.forEach { put(it.toInt() and 0xFF, 8) }
            val capacity = dataCodewords(v) * 8
            put(0, minOf(4, capacity - bits.size))
            put(0, (8 - bits.size % 8) % 8)
            var pad = 0xEC
            while (bits.size < capacity) { put(pad, 8); pad = pad xor 0xEC xor 0x11 }
            val raw = IntArray(capacity / 8) { i -> (0 until 8).fold(0) { a, b -> a shl 1 or bits[i * 8 + b] } }

            // Split into blocks (the last ones are one codeword longer), add error correction, interleave.
            val n = BLOCKS[v - 1]
            val ecc = ECC[v - 1]
            val short = raw.size / n
            val longFrom = n - raw.size % n
            val gen = divisor(ecc)
            var at = 0
            val blocks = List(n) { i ->
                val len = short + if (i >= longFrom) 1 else 0
                raw.copyOfRange(at, at + len).also { at += len }
            }
            val codes = blocks.map { remainder(it, gen) }
            val out = ArrayList<Int>()
            for (i in 0..short) blocks.forEach { if (i < it.size) out.add(it[i]) }
            for (i in 0 until ecc) codes.forEach { out.add(it[i]) }
            return out.toIntArray()
        }

        private fun mul(x: Int, y: Int): Int {
            var z = 0
            for (i in 7 downTo 0) { z = (z shl 1) xor ((z ushr 7) * 0x11D); z = z xor ((y ushr i and 1) * x) }
            return z
        }

        private fun divisor(degree: Int): IntArray {
            val r = IntArray(degree).also { it[degree - 1] = 1 }
            var root = 1
            repeat(degree) {
                for (j in r.indices) { r[j] = mul(r[j], root); if (j + 1 < degree) r[j] = r[j] xor r[j + 1] }
                root = mul(root, 2)
            }
            return r
        }

        private fun remainder(data: IntArray, div: IntArray): IntArray {
            val r = IntArray(div.size)
            data.forEach { b ->
                val f = b xor r[0]
                r.copyInto(r, 0, 1); r[r.size - 1] = 0
                for (i in r.indices) r[i] = r[i] xor mul(div[i], f)
            }
            return r
        }
    }

    private class Builder(private val version: Int) {
        private val size = version * 4 + 17
        private val m = Array(size) { BooleanArray(size) }
        private val fixed = Array(size) { BooleanArray(size) }

        private fun set(x: Int, y: Int, on: Boolean) { m[y][x] = on; fixed[y][x] = true }

        fun build(code: IntArray): QrCode {
            for (i in 0 until size) { set(6, i, i % 2 == 0); set(i, 6, i % 2 == 0) }
            finder(3, 3); finder(size - 4, 3); finder(3, size - 4)
            val a = ALIGN[version - 1]
            for (i in a.indices) for (j in a.indices) {
                val corner = (i == 0 && j == 0) || (i == 0 && j == a.lastIndex) || (i == a.lastIndex && j == 0)
                if (!corner) for (dy in -2..2) for (dx in -2..2) set(a[i] + dx, a[j] + dy, maxOf(abs(dx), abs(dy)) != 1)
            }
            format(0)
            versionBits()
            place(code)
            var best = 0
            var bestScore = Int.MAX_VALUE
            for (mask in 0..7) {
                apply(mask); format(mask)
                val s = penalty()
                if (s < bestScore) { bestScore = s; best = mask }
                apply(mask)
            }
            apply(best); format(best)
            return QrCode(size, m)
        }

        private fun finder(cx: Int, cy: Int) {
            for (dy in -4..4) for (dx in -4..4) {
                val x = cx + dx
                val y = cy + dy
                val d = maxOf(abs(dx), abs(dy))
                if (x in 0 until size && y in 0 until size) set(x, y, d != 2 && d != 4)
            }
        }

        private fun format(mask: Int) {
            val data = mask // level M has the format bits 00
            var rem = data
            repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
            val bits = (data shl 10 or rem) xor 0x5412
            fun bit(i: Int) = bits ushr i and 1 != 0
            for (i in 0..5) set(8, i, bit(i))
            set(8, 7, bit(6)); set(8, 8, bit(7)); set(7, 8, bit(8))
            for (i in 9..14) set(14 - i, 8, bit(i))
            for (i in 0..7) set(size - 1 - i, 8, bit(i))
            for (i in 8..14) set(8, size - 15 + i, bit(i))
            set(8, size - 8, true)
        }

        private fun versionBits() {
            if (version < 7) return
            var rem = version
            repeat(12) { rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25) }
            val bits = version shl 12 or rem
            for (i in 0..17) {
                val on = bits ushr i and 1 != 0
                val a = size - 11 + i % 3
                val b = i / 3
                set(a, b, on); set(b, a, on)
            }
        }

        private fun place(code: IntArray) {
            var i = 0
            var right = size - 1
            while (right >= 1) {
                if (right == 6) right = 5
                for (v in 0 until size) for (j in 0..1) {
                    val x = right - j
                    val y = if ((right + 1) and 2 == 0) size - 1 - v else v
                    if (!fixed[y][x] && i < code.size * 8) { m[y][x] = code[i ushr 3] ushr (7 - (i and 7)) and 1 != 0; i++ }
                }
                right -= 2
            }
        }

        private fun apply(mask: Int) {
            for (y in 0 until size) for (x in 0 until size) if (!fixed[y][x]) {
                val flip = when (mask) {
                    0 -> (x + y) % 2; 1 -> y % 2; 2 -> x % 3; 3 -> (x + y) % 3
                    4 -> (x / 3 + y / 2) % 2; 5 -> x * y % 2 + x * y % 3
                    6 -> (x * y % 2 + x * y % 3) % 2; else -> ((x + y) % 2 + x * y % 3) % 2
                } == 0
                if (flip) m[y][x] = !m[y][x]
            }
        }

        private fun penalty(): Int {
            var score = 0
            for (dir in 0..1) for (a in 0 until size) {
                var run = 0
                var last = false
                var window = 0
                for (b in 0 until size) {
                    val on = if (dir == 0) m[a][b] else m[b][a]
                    if (b > 0 && on == last) { run++; if (run == 5) score += 3 else if (run > 5) score++ } else { run = 1; last = on }
                    window = (window shl 1 or if (on) 1 else 0) and 0x7FF
                    if (b >= 10 && (window == 0x05D || window == 0x5D0)) score += 40
                }
            }
            var count = 0
            for (y in 0 until size) for (x in 0 until size) {
                if (m[y][x]) count++
                if (x + 1 < size && y + 1 < size && m[y][x] == m[y][x + 1] && m[y][x] == m[y + 1][x] && m[y][x] == m[y + 1][x + 1]) score += 3
            }
            return score + abs(count * 20 - size * size * 10) / (size * size) * 10
        }
    }
}
