package de.cinelite.ui

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import de.cinelite.shared.R

internal actual val SerifFont: FontFamily = FontFamily(Font(R.font.cinelite_serif))

internal actual fun coil3.Bitmap.toCompose(): ImageBitmap = asImageBitmap()

/** Moved to graphics memory here, on the worker thread, so the first frame that shows it uploads nothing. */
internal actual fun ImageBitmap.toCoil(): coil3.Bitmap {
    val soft = asAndroidBitmap()
    return (if (Build.VERSION.SDK_INT >= 26) soft.copy(Bitmap.Config.HARDWARE, false) else null) ?: soft
}
