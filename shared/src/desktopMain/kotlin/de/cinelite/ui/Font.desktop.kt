package de.cinelite.ui

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font as fileFont

internal actual fun bundledFont(name: String, weight: Int): Font? = fileFont("font/$name.ttf", FontWeight(weight))
