package de.cinelite.ui

import coil3.Image
import coil3.toBitmap

internal actual fun Image.meanColor(): Int {
    val b = toBitmap()
    var r = 0
    var g = 0
    var bl = 0
    var n = 0
    for (y in 0 until b.height step 2) for (x in 0 until b.width step 2) {
        val c = b.getColor(x, y)
        r += c shr 16 and 255
        g += c shr 8 and 255
        bl += c and 255
        n++
    }
    if (n == 0) return 0
    return (255 shl 24) or (r / n shl 16) or (g / n shl 8) or (bl / n)
}
