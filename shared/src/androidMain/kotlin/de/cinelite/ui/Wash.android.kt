package de.cinelite.ui

import android.graphics.Bitmap
import coil3.Image
import coil3.toBitmap

internal actual fun Image.meanColor(): Int {
    // Hardware bitmaps cannot be read, so shrink a software copy to one pixel.
    val soft = toBitmap().copy(Bitmap.Config.ARGB_8888, false)
    return Bitmap.createScaledBitmap(soft, 1, 1, true).getPixel(0, 0)
}
