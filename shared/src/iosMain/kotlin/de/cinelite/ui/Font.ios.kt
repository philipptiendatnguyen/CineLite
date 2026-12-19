package de.cinelite.ui

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.Font
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.dataWithContentsOfFile

/** Part of the app bundle (project.yml); without it the system serif steps in. */
@OptIn(ExperimentalForeignApi::class)
internal actual val SerifFont: FontFamily = NSBundle.mainBundle.pathForResource("cinelite_serif", "ttf")
    ?.let { NSData.dataWithContentsOfFile(it) }
    ?.let { d -> d.bytes?.reinterpret<ByteVar>()?.readBytes(d.length.toInt()) }
    ?.let { FontFamily(Font("CineLiteSerif", it)) } ?: FontFamily.Serif
