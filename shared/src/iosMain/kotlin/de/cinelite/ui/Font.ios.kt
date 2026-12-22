package de.cinelite.ui

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontWeight
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.dataWithContentsOfFile
import androidx.compose.ui.text.platform.Font as dataFont

/** The files are part of the app bundle (project.yml); without them the system font steps in. */
@OptIn(ExperimentalForeignApi::class)
internal actual fun bundledFont(name: String, weight: Int): Font? = NSBundle.mainBundle.pathForResource(name, "ttf")
    ?.let { NSData.dataWithContentsOfFile(it) }
    ?.let { d -> d.bytes?.reinterpret<ByteVar>()?.readBytes(d.length.toInt()) }
    ?.let { dataFont(name, it, FontWeight(weight)) }
