package dev.selfhostedradio.app.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.toPath
import dev.selfhostedradio.app.R
import dev.selfhostedradio.app.data.NowPlaying
import dev.selfhostedradio.app.data.Station
import dev.selfhostedradio.app.data.StreamInfo

@Composable
fun StationCard(
    station: Station,
    nowPlaying: NowPlaying?,
    selectedStream: StreamInfo,
    playing: Boolean,
    buffering: Boolean,
    playerError: String?,
    onTogglePlay: () -> Unit,
    onSelectStream: (StreamInfo) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val container by animateColorAsState(
        if (playing) colors.primaryContainer else colors.surfaceContainerHigh,
        MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "container",
    )
    val onContainer = if (playing) colors.onPrimaryContainer else colors.onSurface
    val track = nowPlaying?.displayTrack

    Card(
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = container, contentColor = onContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlayButton(
                    playing = playing,
                    buffering = buffering,
                    label = station.name,
                    onClick = onTogglePlay,
                )
                Spacer(Modifier.width(20.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            station.name,
                            style = MaterialTheme.typography.labelLargeEmphasized,
                            color = if (playing) colors.primary else colors.onSurfaceVariant,
                        )
                        AnimatedVisibility(playing) {
                            Text(
                                "  ON AIR",
                                style = MaterialTheme.typography.labelSmallEmphasized,
                                color = colors.primary,
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        track?.title?.ifBlank { null } ?: if (nowPlaying == null) "Loading…" else "—",
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    track?.byline?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            val details = listOfNotNull(
                track?.performers?.joinToString(", ") { it.name },
                track?.album,
                // KSGN: current item is a jingle/show, the title above is the last song.
                nowPlaying?.track?.takeIf { it != track }?.title?.let { "Now: $it" },
            ).filter { it.isNotBlank() }
            if (details.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text(
                    details.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (playing) onContainer.copy(alpha = 0.8f) else colors.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val error = playerError ?: nowPlaying?.error
            if (error != null) {
                Spacer(Modifier.height(8.dp))
                Text(error, style = MaterialTheme.typography.bodySmall, color = colors.error)
            }

            if (station.streams.size > 1) {
                Spacer(Modifier.height(16.dp))
                StreamPicker(station.streams, selectedStream, onSelectStream)
            }
        }
    }
}

/** Connected button group (M3 Expressive) for choosing codec/bitrate. */
@Composable
private fun StreamPicker(streams: List<StreamInfo>, selected: StreamInfo, onSelect: (StreamInfo) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        streams.forEachIndexed { i, stream ->
            ToggleButton(
                checked = stream.id == selected.id,
                onCheckedChange = { onSelect(stream) },
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    streams.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                modifier = Modifier.semantics { contentDescription = "${stream.label} kbps stream" },
            ) {
                Text(stream.label)
            }
        }
    }
}

/**
 * Big play/stop button. Idle it's a circle; playing it morphs into a slowly
 * spinning 9-sided cookie (an M3 Expressive shape).
 */
@Composable
private fun PlayButton(playing: Boolean, buffering: Boolean, label: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val morph = remember { Morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided) }
    val progress by animateFloatAsState(
        if (playing) 1f else 0f,
        MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "morph",
    )
    // Only spin (and redraw every frame) while playing; read in the draw phase to skip recomposition.
    val angle: State<Float>? = if (playing) {
        rememberInfiniteTransition(label = "spin")
            .animateFloat(0f, 360f, infiniteRepeatable(tween(12_000, easing = LinearEasing)), label = "angle")
    } else {
        null
    }
    val fill = colors.primary
    val path = remember { android.graphics.Path() }
    val matrix = remember { android.graphics.Matrix() }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(76.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = if (playing) "Stop $label" else "Play $label"
                stateDescription = when {
                    buffering -> "Connecting"
                    playing -> "Playing"
                    else -> "Stopped"
                }
            }
            .drawBehind {
                path.rewind()
                morph.toPath(progress, path)
                matrix.reset()
                matrix.setScale(size.width, size.height)
                angle?.let { matrix.postRotate(it.value * progress, size.width / 2, size.height / 2) }
                path.transform(matrix)
                drawPath(path.asComposePath(), fill)
            },
    ) {
        if (buffering) {
            LoadingIndicator(Modifier.size(44.dp), color = colors.onPrimary)
        } else {
            Icon(
                painterResource(if (playing) R.drawable.ic_stop else R.drawable.ic_play),
                contentDescription = null,
                tint = colors.onPrimary,
                modifier = Modifier.size(36.dp),
            )
        }
    }
}
