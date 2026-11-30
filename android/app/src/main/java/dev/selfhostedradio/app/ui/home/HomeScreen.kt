package dev.selfhostedradio.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.selfhostedradio.app.R
import dev.selfhostedradio.app.data.SourceMode
import dev.selfhostedradio.app.data.StationsState

@Composable
fun HomeScreen(viewModel: HomeViewModel, onOpenSettings: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("Radio") },
                subtitle = {
                    Text(
                        when (state.settings.mode) {
                            SourceMode.LOCAL -> "On-device extraction"
                            SourceMode.SERVER -> "Server · " + (state.settings.serverName ?: state.settings.serverUrl ?: "not set")
                        },
                    )
                },
                actions = {
                    IconButton(onClick = onOpenSettings, shapes = IconButtonDefaults.shapes()) {
                        Icon(painterResource(R.drawable.ic_settings), contentDescription = "Settings")
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        when (val s = state.stations) {
            StationsState.Loading -> Centered(padding) {
                LoadingIndicator(Modifier.size(64.dp))
            }

            StationsState.NeedsServer -> Centered(padding) {
                EmptyState(
                    icon = R.drawable.ic_dns,
                    title = "Pick a server",
                    body = "Server mode is on, but no server is selected yet. Find one on your network or enter its address.",
                    action = "Choose server",
                    onAction = onOpenSettings,
                )
            }

            is StationsState.Error -> Centered(padding) {
                EmptyState(
                    icon = R.drawable.ic_radio,
                    title = "Couldn't load stations",
                    body = s.message,
                    action = "Try again",
                    onAction = viewModel::refresh,
                    secondaryAction = if (state.settings.mode == SourceMode.SERVER) "Settings" to onOpenSettings else null,
                )
            }

            // Adaptive grid: one column on phones/portrait, two on tablets/landscape.
            is StationsState.Loaded -> LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 340.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(
                    start = 16.dp, end = 16.dp,
                    top = padding.calculateTopPadding() + 8.dp,
                    bottom = padding.calculateBottomPadding() + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                for ((network, channels) in state.groups) {
                    if (network.isNotEmpty()) {
                        item(key = "header-$network", span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                network,
                                style = MaterialTheme.typography.titleMediumEmphasized,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                            )
                        }
                    }
                    items(channels, key = { it.id }) { station ->
                    val selected = state.selectedStream(station)
                    val isCurrent = state.player.stationId == station.id
                    StationCard(
                        station = station,
                        nowPlaying = state.nowPlaying[station.id],
                        selectedStream = selected,
                        playing = isCurrent && state.player.active,
                        buffering = isCurrent && state.player.buffering,
                        playerError = state.player.error.takeIf { isCurrent },
                        onTogglePlay = { viewModel.togglePlay(station) },
                        onSelectStream = { viewModel.selectStream(station, it) },
                    )
                    }
                }
            }
        }
    }
}

@Composable
private fun Centered(padding: PaddingValues, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().padding(padding).padding(24.dp), contentAlignment = Alignment.Center) { content() }
}

@Composable
internal fun EmptyState(
    icon: Int,
    title: String,
    body: String,
    action: String,
    onAction: () -> Unit,
    secondaryAction: Pair<String, () -> Unit>? = null,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .size(112.dp)
                .background(MaterialTheme.colorScheme.primaryContainer, MaterialShapes.Cookie9Sided.toShape()),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(icon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(48.dp),
            )
        }
        Spacer(Modifier.height(24.dp))
        Text(title, style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            body,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onAction, shapes = ButtonDefaults.shapes()) { Text(action) }
        secondaryAction?.let { (label, onClick) ->
            Spacer(Modifier.height(8.dp))
            FilledTonalButton(onClick = onClick, shapes = ButtonDefaults.shapes()) { Text(label) }
        }
    }
}
