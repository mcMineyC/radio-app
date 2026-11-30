package dev.selfhostedradio.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamicColorScheme
import com.materialkolor.dynamiccolor.ColorSpec
import dev.selfhostedradio.app.data.ThemeMode

object ThemeSeeds {
    /** Warm "on air" red-orange; the default where wallpaper colors aren't available (Android 9-11). */
    const val BRAND = 0xFFB3401E.toInt()

    val PRESETS: List<Pair<String, Int>> = listOf(
        "Ember" to BRAND,
        "Rose" to 0xFFC2185B.toInt(),
        "Grape" to 0xFF7B1FA2.toInt(),
        "Indigo" to 0xFF3F51B5.toInt(),
        "Ocean" to 0xFF0277BD.toInt(),
        "Teal" to 0xFF00796B.toInt(),
        "Forest" to 0xFF2E7D32.toInt(),
        "Gold" to 0xFFF9A825.toInt(),
        "Slate" to 0xFF546E7A.toInt(),
    )

    /** Wallpaper-based color (Material You) exists from Android 12. */
    val wallpaperAvailable get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
}

@Composable
@ReadOnlyComposable
fun isDarkTheme(mode: ThemeMode): Boolean = when (mode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

/**
 * Full M3 color scheme generated from one seed color (Material Color Utilities,
 * 2025 spec as used by M3 Expressive, TonalSpot like Android's wallpaper theming).
 */
fun seedColorScheme(seedArgb: Int, dark: Boolean): ColorScheme = dynamicColorScheme(
    seedColor = Color(seedArgb),
    isDark = dark,
    style = PaletteStyle.TonalSpot,
    specVersion = ColorSpec.SpecVersion.SPEC_2025,
)

/**
 * @param seed seed color (ARGB), or null for wallpaper colors on Android 12+
 *   (and the brand seed below that).
 */
@Composable
fun RadioTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    seed: Int? = null,
    content: @Composable () -> Unit,
) {
    val dark = isDarkTheme(mode)
    val context = LocalContext.current
    val colors = when {
        seed == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        else -> {
            val s = seed ?: ThemeSeeds.BRAND
            remember(s, dark) { seedColorScheme(s, dark) }
        }
    }
    MaterialExpressiveTheme(
        colorScheme = colors,
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}
