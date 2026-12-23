package de.cinelite.ui

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontWeight
import de.cinelite.shared.R

internal actual fun bundledFont(name: String, weight: Int): Font? = Font(
    when (name) { "dm_sans_400" -> R.font.dm_sans_400; "dm_sans_500" -> R.font.dm_sans_500; "dm_sans_700" -> R.font.dm_sans_700; else -> R.font.fraunces_600 },
    FontWeight(weight)
)

internal actual fun coil3.Bitmap.toCompose(): ImageBitmap = asImageBitmap()

/** Moved to graphics memory here, on the worker thread, so the first frame that shows it uploads nothing; the copy in main memory goes at once. */
internal actual fun ImageBitmap.toCoil(): coil3.Bitmap {
    val soft = asAndroidBitmap()
    return (if (Build.VERSION.SDK_INT >= 26) soft.copy(Bitmap.Config.HARDWARE, false)?.also { soft.recycle() } else null) ?: soft
}

/** Left alone, the pixels stay until the next garbage collection: about 10 MB more at the peak on the projector. */
internal actual fun coil3.Bitmap.free() = recycle()
