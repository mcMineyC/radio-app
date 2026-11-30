package dev.selfhostedradio.app.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.selfhostedradio.app.R
import dev.selfhostedradio.app.data.Quality
import dev.selfhostedradio.app.data.SourceMode
import dev.selfhostedradio.app.discovery.DiscoveredServer
import dev.selfhostedradio.app.discovery.ProbeStatus

@Composable
fun SettingsScreen(viewModel: SettingsViewModel, onBack: () -> Unit) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val discovery by viewModel.discovery.collectAsStateWithLifecycle()
    val manual by viewModel.manual.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Section("Stream source") {
                ModePicker(settings.mode, viewModel::setMode)
                Spacer(Modifier.height(12.dp))
                Text(
                    when (settings.mode) {
                        SourceMode.LOCAL ->
                            "The app finds KSGN and KUSC's streams and metadata itself. Nothing else to set up."
                        SourceMode.SERVER ->
                            "Streams and live metadata come from your selfhosted-radio server."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Section("Default quality") {
                QualityPicker(settings.defaultQuality, viewModel::setDefaultQuality)
                Spacer(Modifier.height(12.dp))
                Text(
                    "Each channel plays at this bitrate (kbps). If a channel doesn't offer it, the next higher " +
                        "bitrate is used, or the channel's highest. Picking a stream on a channel's card overrides " +
                        "it for that channel until you change this.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Section("Appearance") {
                AppearanceSettings(
                    mode = settings.themeMode,
                    seed = settings.themeSeed,
                    onMode = viewModel::setThemeMode,
                    onSeed = viewModel::setThemeSeed,
                    onPreviewSeed = viewModel::previewSeed,
                )
            }

            AnimatedVisibility(settings.mode == SourceMode.SERVER) {
                Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    Section(
                        "Servers on your network",
                        trailing = {
                            if (discovery.wideAreaScanning || (discovery.mdnsActive && discovery.servers.isEmpty())) {
                                LoadingIndicator(Modifier.size(28.dp))
                            }
                        },
                    ) {
                        ServerList(
                            servers = discovery.servers,
                            selectedUrl = settings.serverUrl,
                            selectedName = settings.serverName,
                            onSelect = viewModel::select,
                        )
                    }

                    Section("Add by address") {
                        ManualEntry(manual, viewModel::connectManual)
                    }

                    Section("Other subnets") {
                        CrossSubnetHelp(settings.dnsSdDomain, viewModel::setDnsSdDomain)
                    }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String, trailing: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(32.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMediumEmphasized,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            trailing()
        }
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
private fun ModePicker(mode: SourceMode, onChange: (SourceMode) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        val options = listOf(
            Triple(SourceMode.LOCAL, "On device", R.drawable.ic_phone),
            Triple(SourceMode.SERVER, "Server", R.drawable.ic_dns),
        )
        options.forEachIndexed { i, (m, label, icon) ->
            ToggleButton(
                checked = mode == m,
                onCheckedChange = { onChange(m) },
                shapes = if (i == 0) ButtonGroupDefaults.connectedLeadingButtonShapes()
                else ButtonGroupDefaults.connectedTrailingButtonShapes(),
                modifier = Modifier.weight(1f),
            ) {
                Icon(painterResource(if (mode == m) R.drawable.ic_check else icon), contentDescription = null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(label)
            }
        }
    }
}

@Composable
private fun QualityPicker(selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        Quality.OPTIONS.forEachIndexed { i, q ->
            ToggleButton(
                checked = q == selected,
                onCheckedChange = { onSelect(q) },
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    Quality.OPTIONS.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                modifier = Modifier.semantics {
                    contentDescription = if (q == Quality.HIGHEST) "Highest available" else "$q kilobits per second"
                },
            ) { Text(Quality.label(q)) }
        }
    }
}

@Composable
private fun ServerList(
    servers: List<DiscoveredServer>,
    selectedUrl: String?,
    selectedName: String?,
    onSelect: (DiscoveredServer) -> Unit,
) {
    val rows = buildList {
        addAll(servers)
        // Keep showing the selected server even if discovery can't see it (e.g. entered by hand).
        if (selectedUrl != null && servers.none { it.url == selectedUrl }) {
            add(DiscoveredServer(selectedName ?: "Saved server", selectedUrl, emptySet(), status = ProbeStatus.Ok("")))
        }
    }
    // M3 Expressive segmented list: separate tiles, rounded as a group.
    Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        if (rows.isEmpty()) {
            SegmentedListItem(
                shapes = ListItemDefaults.segmentedShapes(0, 1),
                supportingContent = { Text("Make sure the server is running and this phone is on the same network.") },
            ) { Text("Looking for servers…") }
        }
        rows.forEachIndexed { i, server ->
            val selected = server.url == selectedUrl
            val usable = server.status is ProbeStatus.Ok
            SegmentedListItem(
                onClick = { if (!selected) onSelect(server) },
                enabled = usable || selected,
                shapes = ListItemDefaults.segmentedShapes(i, rows.size),
                colors = if (selected) {
                    ListItemDefaults.segmentedColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                } else {
                    ListItemDefaults.segmentedColors()
                },
                leadingContent = {
                    Icon(
                        painterResource(if (selected) R.drawable.ic_check else R.drawable.ic_dns),
                        contentDescription = if (selected) "Selected" else null,
                        tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                supportingContent = {
                    Column {
                        Text(server.url)
                        when (val st = server.status) {
                            ProbeStatus.Checking -> Text("Checking…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            is ProbeStatus.Failed -> Text("Unreachable: ${st.reason}", color = MaterialTheme.colorScheme.error)
                            is ProbeStatus.Ok -> Unit
                        }
                    }
                },
                trailingContent = {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        server.methods.forEach { m ->
                            SuggestionChip(onClick = {}, enabled = false, label = { Text(m.label) })
                        }
                    }
                },
            ) { Text(server.name) }
        }
    }
}

@Composable
private fun ManualEntry(state: ManualState, onConnect: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val checking = state is ManualState.Checking
    Column {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Server address") },
            placeholder = { Text("192.168.1.10:8080") },
            singleLine = true,
            isError = state is ManualState.Failed,
            supportingText = {
                Text((state as? ManualState.Failed)?.message ?: "Port defaults to 8080")
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (!checking) onConnect(text) }),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { onConnect(text) },
            enabled = text.isNotBlank() && !checking,
            shapes = ButtonDefaults.shapes(),
            modifier = Modifier.align(Alignment.End),
        ) {
            if (checking) {
                LoadingIndicator(Modifier.size(20.dp), color = MaterialTheme.colorScheme.onPrimary)
                Spacer(Modifier.width(8.dp))
            }
            Text("Connect")
        }
    }
}

@Composable
private fun CrossSubnetHelp(domain: String?, onDomainChange: (String) -> Unit) {
    var text by rememberSaveable(domain) { mutableStateOf(domain.orEmpty()) }
    val dirty = remember(text, domain) { text.trim().trim('.') != domain.orEmpty() }
    Column {
        Text(
            "mDNS only reaches this subnet. To find a server on another subnet or VLAN, either turn on " +
                "your router's mDNS reflector/gateway (it then shows up above as mDNS), or publish the " +
                "server in DNS (wide-area DNS-SD). The app checks this network's DNS automatically, " +
                "including the subnet's reverse zone. Add a domain here if your DHCP doesn't hand one out.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("DNS-SD domain") },
            placeholder = { Text("home.arpa") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDomainChange(text) }),
            trailingIcon = {
                if (dirty) {
                    IconButton(onClick = { onDomainChange(text) }) {
                        Icon(painterResource(R.drawable.ic_check), contentDescription = "Save domain")
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
