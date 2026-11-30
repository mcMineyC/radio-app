package dev.selfhostedradio.app.ui

import androidx.compose.ui.graphics.luminance
import dev.selfhostedradio.app.ui.theme.ThemeSeeds
import dev.selfhostedradio.app.ui.theme.seedColorScheme
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {
    @Test
    fun `every preset generates distinct light and dark schemes`() {
        val primaries = ThemeSeeds.PRESETS.map { (_, seed) ->
            val light = seedColorScheme(seed, dark = false)
            val dark = seedColorScheme(seed, dark = true)
            assertTrue("light surface should be light", light.surface.luminance() > 0.5f)
            assertTrue("dark surface should be dark", dark.surface.luminance() < 0.2f)
            assertNotEquals(light.primary, dark.primary)
            light.primary
        }
        assertTrue("presets should give different primaries", primaries.toSet().size == primaries.size)
    }

    @Test
    fun `text on primary stays readable`() {
        for ((name, seed) in ThemeSeeds.PRESETS) for (dark in listOf(false, true)) {
            val s = seedColorScheme(seed, dark)
            val (a, b) = s.primary.luminance() to s.onPrimary.luminance()
            val contrast = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
            assertTrue("$name dark=$dark contrast $contrast", contrast >= 4.5f)
        }
    }
}
