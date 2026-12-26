package com.everythingmedia.app.ui.addons

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.everythingmedia.app.data.local.db.AddonEntity
import com.everythingmedia.app.data.local.db.RepoEntity
import com.everythingmedia.app.data.repository.AddonUrls
import com.everythingmedia.app.domain.model.AddonPreset
import com.everythingmedia.app.domain.model.AddonPresets
import com.everythingmedia.app.domain.model.AddonStatus
import com.everythingmedia.app.ui.theme.SurfaceDark
import com.everythingmedia.app.ui.theme.TextPrimary
import com.everythingmedia.app.ui.theme.TextSecondary
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddonsScreen(
    navController: NavController,
    initialRepoUrl: String = "",
    viewModel: AddonsViewModel = hiltViewModel(),
) {
    val addons by viewModel.addons.collectAsStateWithLifecycle()
    val repos by viewModel.repos.collectAsStateWithLifecycle()
    val statuses by viewModel.statuses.collectAsStateWithLifecycle()
    val presetStates by viewModel.presetStates.collectAsStateWithLifecycle()
    val presets = remember { AddonPresets.adult }
    val context = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }
    var showAddDialog by remember { mutableStateOf(false) }
    var addUrl by remember { mutableStateOf("") }
    var addType by remember { mutableIntStateOf(0) }
    var dialogError by remember { mutableStateOf<String?>(null) }
    var repoLinkHandled by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(initialRepoUrl) {
        if (repoLinkHandled || initialRepoUrl.isBlank()) return@LaunchedEffect
        repoLinkHandled = true
        val repo = initialRepoUrl.trim()
        if (repo.toHttpUrlOrNull() != null) {
            // Ask the user to confirm external repository links instead of silently saving them.
            addUrl = repo
            addType = 1
            dialogError = null
            showAddDialog = true
        } else {
            Toast.makeText(context, "Invalid repository link", Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Addons & Repositories") },
                actions = {
                    IconButton(onClick = { navController.navigate("settings") }) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = {
                addUrl = ""
                addType = 0
                dialogError = null
                showAddDialog = true
            }) {
                Icon(Icons.Default.Add, contentDescription = "Add")
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding)) {
            TabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Addons") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Presets") })
                Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("Repositories") })
            }
            when (tab) {
                0 -> {
                    if (addons.isEmpty()) {
                        EmptyMessage("No addons yet. Tap + to add a Stremio addon manifest URL.")
                    } else {
                        LazyColumn(Modifier.fillMaxSize().padding(8.dp)) {
                            items(addons, key = { it.id }, contentType = { "addon" }) { addon ->
                                AddonRow(addon, statuses[addon.id], viewModel)
                            }
                        }
                    }
                }
                1 -> {
                    LazyColumn(Modifier.fillMaxSize().padding(8.dp)) {
                        item(key = "presets-warning") {
                            Text(
                                "Adult (18+) presets. Nothing is installed or enabled until you tap Install.",
                                color = TextSecondary,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                            )
                        }
                        items(presets, key = { it.id }, contentType = { "preset" }) { preset ->
                            val baseUrl = remember(preset.transportUrl) {
                                AddonUrls.baseOrNull(preset.transportUrl)
                            }
                            val existing = addons.firstOrNull { addon ->
                                addon.baseUrl.trimEnd('/') == baseUrl ||
                                    addon.id.trimEnd('/') == baseUrl
                            }
                            AddonPresetRow(
                                preset = preset,
                                existing = existing,
                                state = presetStates[preset.id],
                                onInstall = { viewModel.installPreset(preset) },
                            )
                        }
                    }
                }
                else -> {
                    if (repos.isEmpty()) {
                        EmptyMessage("No repositories yet. Repository plugins are stored and toggleable; plugin loading is not enabled in this build.")
                    } else {
                        LazyColumn(Modifier.fillMaxSize().padding(8.dp)) {
                            items(repos, key = { it.id }, contentType = { "repo" }) { repo ->
                                RepoRow(repo, viewModel)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text(if (addType == 0) "Add Addon" else "Add Repository") },
            text = {
                Column {
                    Row {
                        FilterChip(selected = addType == 0, onClick = { addType = 0; dialogError = null }, label = { Text("Addon") })
                        Spacer(Modifier.width(8.dp))
                        FilterChip(selected = addType == 1, onClick = { addType = 1; dialogError = null }, label = { Text("Repo") })
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = addUrl,
                        onValueChange = { addUrl = it; dialogError = null },
                        label = { Text("URL") },
                        singleLine = true,
                    )
                    dialogError?.let { message ->
                        Spacer(Modifier.height(6.dp))
                        Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (addType == 0) {
                            "Try Cinemeta: https://v3-cinemeta.strem.io/manifest.json"
                        } else {
                            "Enter an http(s) repository descriptor URL."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val url = addUrl.trim()
                    if (url.toHttpUrlOrNull() == null) {
                        dialogError = "Enter a valid http(s) URL"
                    } else if (addType == 0) {
                        viewModel.addAddon(url)
                        addUrl = ""
                        showAddDialog = false
                    } else {
                        if (viewModel.addRepo(url)) {
                            addUrl = ""
                            showAddDialog = false
                        } else {
                            dialogError = "Enter a valid http(s) URL"
                        }
                    }
                }) { Text("Add", maxLines = 1) }
            },
            dismissButton = { TextButton(onClick = { showAddDialog = false }) { Text("Cancel", maxLines = 1) } },
        )
    }
}

@Composable
private fun EmptyMessage(message: String) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(message, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun AddonRow(addon: AddonEntity, status: AddonStatus?, vm: AddonsViewModel) {
    Card(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(addon.name, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                    Text(addon.manifestUrl, style = MaterialTheme.typography.bodySmall, color = TextSecondary, maxLines = 1)
                }
                Switch(checked = addon.isEnabled, onCheckedChange = { vm.toggleAddon(addon) })
                IconButton(onClick = { vm.removeAddon(addon.id) }) {
                    Icon(Icons.Default.Delete, contentDescription = "Remove")
                }
            }
            Spacer(Modifier.height(8.dp))
            AssistChip(
                onClick = { vm.inspect(addon) },
                label = {
                    Text(
                        status?.label ?: "Checking...",
                        color = if (status?.error != null) MaterialTheme.colorScheme.error else TextSecondary,
                    )
                },
            )
        }
    }
}

@Composable
fun AddonPresetRow(
    preset: AddonPreset,
    existing: AddonEntity?,
    state: PresetInstallState?,
    onInstall: () -> Unit,
) {
    val installedAndEnabled = existing?.isEnabled == true || state?.installed == true
    Card(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(preset.name, style = MaterialTheme.typography.bodyLarge, color = TextPrimary)
                        if (preset.isAdult) {
                            Spacer(Modifier.width(8.dp))
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ) {
                                Text(
                                    "18+ ADULT",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    Text(preset.description, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                }
            }
            Text(
                "Types: ${preset.supportedTypes.joinToString(", ")}",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
            )
            Text(
                "Catalogs: ${preset.catalogs.joinToString(", ") { it.name }}",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                maxLines = 2,
            )
            Text(
                preset.transportUrl,
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                maxLines = 1,
            )
            state?.error?.let { message ->
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onInstall,
                    enabled = !installedAndEnabled && state?.installing != true,
                    modifier = Modifier.heightIn(min = 40.dp),
                ) {
                    if (state?.installing == true) {
                        CircularProgressIndicator(
                            modifier = Modifier.width(16.dp).height(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        when {
                            state?.installing == true -> "Installing..."
                            state?.error != null -> "Retry"
                            installedAndEnabled -> "Enabled"
                            existing != null -> "Enable"
                            else -> "Install"
                        },
                        maxLines = 1,
                    )
                }
                if (installedAndEnabled) {
                    Spacer(Modifier.width(8.dp))
                    Text("Installed", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                }
            }
        }
    }
}

@Composable
fun RepoRow(repo: RepoEntity, vm: AddonsViewModel) {
    Card(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(repo.name, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                Text(repo.repoUrl, style = MaterialTheme.typography.bodySmall, color = TextSecondary, maxLines = 1)
            }
            Switch(checked = repo.isEnabled, onCheckedChange = { vm.toggleRepo(repo) })
            IconButton(onClick = { vm.removeRepo(repo.id) }) {
                Icon(Icons.Default.Delete, contentDescription = "Remove")
            }
        }
    }
}
