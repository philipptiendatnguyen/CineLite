package de.cinelite.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import de.cinelite.core.ratingText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The last [size] frame times in ms. */
internal class FrameLog(private val size: Int = 240) {
    private val ms = FloatArray(size)
    private var n = 0
    fun add(v: Float) { ms[n++ % size] = v }

    /** "58 FPS  ·  Ø 14,2 ms  ·  3 % Ruckler"; a frame above 16.7 ms misses its slot at 60 Hz. */
    fun text(): String {
        val a = ms.take(n.coerceAtMost(size))
        if (a.isEmpty()) return "wartet auf Bilder"
        val mean = a.average()
        return "${(1000 / mean.coerceAtLeast(16.67)).toInt()} FPS  ·  Ø ${ratingText(mean)} ms  ·  ${a.count { it > 16.9f } * 100 / a.size} % Ruckler"
    }
}

/** Hidden switch in the settings: frame times and memory of this device. */
@Composable
fun Telemetry(modifier: Modifier = Modifier) {
    val host = LocalHost.current
    var line by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val log = FrameLog()
        val stop = host.watchFrames(log::add)
        // Without a source of its own the frame clock has to run all the time, so idle frames count as well.
        if (stop == null) launch { var last = 0L; while (true) withFrameNanos { if (last > 0) log.add((it - last) / 1e6f); last = it } }
        // Counting memory takes a while, so it stays off the main thread and is not done every second.
        launch {
            while (true) {
                val mb = withContext(Dispatchers.Default) { host.usedMemoryMb() }
                repeat(5) { line = listOfNotNull(log.text(), mb?.let { "$it MB" }).joinToString("  ·  "); delay(1_000) }
            }
        }
        try { awaitCancellation() } finally { stop?.invoke() }
    }
    Text(line, style = Txt.Meta, color = Obsidian.Text, modifier = modifier.padding(12.dp).background(Obsidian.Glass, CardShape).padding(horizontal = 10.dp, vertical = 5.dp).clearAndSetSemantics { })
}
