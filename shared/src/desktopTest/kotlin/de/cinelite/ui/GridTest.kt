package de.cinelite.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertTrue

class GridTest {
    @Test
    fun pagesFollowUntilTheScreenIsFullAndNoFurther() {
        var count by mutableIntStateOf(20)
        val scene = ImageComposeScene(1600, 2400) {
            CompositionLocalProvider(LocalUi provides UiMetrics(48.dp, 60.dp, 24.dp, 118.dp, compact = false, tv = false)) {
                PosterGrid("t", onNearEnd = { count += 20 }) { items(count) { Box(Modifier.height(170.dp)) } }
            }
        }
        try {
            repeat(60) { scene.render(it * 16_000_000L) }
            // Nine in a row, twelve rows on screen.
            assertTrue(count in 120..160, "$count")
        } finally { scene.close() }
    }
}
