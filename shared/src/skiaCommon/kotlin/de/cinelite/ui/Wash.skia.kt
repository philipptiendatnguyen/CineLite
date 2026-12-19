package de.cinelite.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap

internal actual fun coil3.Bitmap.toCompose(): ImageBitmap = asComposeImageBitmap()
internal actual fun ImageBitmap.toCoil(): coil3.Bitmap = asSkiaBitmap()
