package de.cinelite.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap

internal actual fun coil3.Bitmap.toCompose(): ImageBitmap = asComposeImageBitmap()
internal actual fun ImageBitmap.toCoil(): coil3.Bitmap = asSkiaBitmap()

/** Goes with its object: memory is not short on these devices. */
internal actual fun coil3.Bitmap.free() = Unit
