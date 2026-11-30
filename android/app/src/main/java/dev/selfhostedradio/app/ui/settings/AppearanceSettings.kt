package dev.selfhostedradio.app.ui.settings

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.selfhostedradio.app.R
import dev.selfhostedradio.app.data.ThemeMode
import dev.selfhostedradio.app.ui.theme.ThemeSeeds
import dev.selfhostedradio.app.ui.theme.isDarkTheme
import dev.selfhostedradio.app.ui.theme.seedColorScheme

/** Brightness (System / Light / Dark) + seed color (wallpaper, presets, custom hue). */
@Composable
internal fun AppearanceSettings(
    mode: ThemeMode,
    seed: Int?,
    onMode: (ThemeMode) -> Unit,
    onSeed: (Int?) -> Unit,
    onPreviewSeed: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        BrightnessPicker(mode, onMode)
        val dark = isDarkTheme(mode)
        ColorSwatches(seed, dark, onSeed)
        CustomHue(seed, onPreviewSeed, onDone = onSeed)
    }
}

@Composable
private fun BrightnessPicker(mode: ThemeMode, onMode: (ThemeMode) -> Unit) {
    val options = listOf(ThemeMode.SYSTEM to "System", ThemeMode.LIGHT to "Light", ThemeMode.DARK to "Dark")
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { i, (m, label) ->
            ToggleButton(
                checked = mode == m,
                onCheckedChange = { onMode(m) },
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                modifier = Modifier.weight(1f).semantics { contentDescription = "$label brightness" },
            ) {
                if (mode == m) {
                    Icon(painterResource(R.drawable.ic_check), contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                }
                Text(label)
            }
        }
    }
}

@Composable
private fun ColorSwatches(seed: Int?, dark: Boolean, onSeed: (Int?) -> Unit) {
    val context = LocalContext.current
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Wallpaper colors (Material You) on Android 12+; seed == null means "use them".
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val wallpaper = remember(dark) { if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context) }
            Swatch(name = "Wallpaper", scheme = wallpaper, selected = seed == null, onClick = { onSeed(null) })
        }
        // Below 12 there's no wallpaper option, so "no seed" means the brand color.
        val effective = seed ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) null else ThemeSeeds.BRAND
        for ((name, argb) in ThemeSeeds.PRESETS) {
            val scheme = remember(argb, dark) { seedColorScheme(argb, dark) }
            Swatch(name = name, scheme = scheme, selected = effective == argb, onClick = { onSeed(argb) })
        }
    }
}

/**
 * A preview of the generated scheme (primary / secondary / tertiary), like the
 * system wallpaper picker. Selected: an M3 Expressive "cookie" shape + check.
 */
@Composable
private fun Swatch(name: String, scheme: ColorScheme, selected: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 0.9f else 1f,
        MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "swatchScale",
    )
    val shape = if (selected) MaterialShapes.Cookie9Sided.toShape() else CircleShape
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(64.dp)
            .selectable(selected = selected, interactionSource = interaction, indication = null, role = Role.RadioButton, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = "$name color"
                stateDescription = if (selected) "Selected" else "Not selected"
            },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(56.dp).scale(scale).clip(shape).background(scheme.surfaceContainerHighest),
        ) {
            Canvas(Modifier.size(56.dp)) {
                // Top half primary, bottom-left secondary, bottom-right tertiary.
                drawRect(scheme.primary, size = Size(size.width, size.height / 2))
                drawRect(scheme.secondaryContainer, topLeft = Offset(0f, size.height / 2), size = Size(size.width / 2, size.height / 2))
                drawRect(scheme.tertiaryContainer, topLeft = Offset(size.width / 2, size.height / 2), size = Size(size.width / 2, size.height / 2))
            }
            if (selected) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(26.dp).clip(CircleShape).background(scheme.primaryContainer),
                ) {
                    Icon(painterResource(R.drawable.ic_check), null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(18.dp))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            name,
            style = if (selected) MaterialTheme.typography.labelMediumEmphasized else MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

private val RAINBOW = (0..12).map { Color.hsv(it * 30f % 360f, 0.75f, 0.85f) }

private fun hueOf(argb: Int): Float {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(argb, hsv)
    return hsv[0]
}

private fun seedForHue(hue: Float): Int = Color.hsv(hue.coerceIn(0f, 359.9f), 0.75f, 0.75f).toArgb()

/** Any hue: the scheme is regenerated live while dragging (throttled) and saved on release. */
@Composable
private fun CustomHue(seed: Int?, onPreview: (Int) -> Unit, onDone: (Int) -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val dragging by interaction.collectIsDraggedAsState()
    val state = remember { SliderState(value = hueOf(seed ?: ThemeSeeds.BRAND), trackRange = 0f..360f) }
    // Follow outside changes (preset taps) but never fight the user's drag.
    LaunchedEffect(seed) { if (!dragging && seed != null) state.value = hueOf(seed) }
    val isCustom = seed != null && ThemeSeeds.PRESETS.none { it.second == seed }

    Column {
        Text(
            if (isCustom) "Custom color" else "Custom color (drag to pick any hue)",
            style = MaterialTheme.typography.labelLarge,
            color = if (isCustom) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            state = state,
            onValueChange = {
                state.value = it
                onPreview(seedForHue(it))
            },
            onValueChangeFinished = { onDone(seedForHue(state.value)) },
            interactionSource = interaction,
            track = {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(16.dp)
                        .clip(CircleShape)
                        .background(Brush.horizontalGradient(RAINBOW)),
                )
            },
            modifier = Modifier.semantics { contentDescription = "Custom color hue" },
        )
    }
}
