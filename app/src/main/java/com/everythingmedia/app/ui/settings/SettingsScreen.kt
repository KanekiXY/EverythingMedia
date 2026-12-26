package com.everythingmedia.app.ui.settings

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.everythingmedia.app.data.preferences.OrientationMode
import com.everythingmedia.app.domain.model.SkipIntroConfig
import com.everythingmedia.app.ui.theme.TextSecondary

@Composable
fun SettingsScreen(
    navController: NavController,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val wifiOnly by viewModel.wifiOnlyDownloads.collectAsStateWithLifecycle()
    val showAdult by viewModel.adultContentEnabled.collectAsStateWithLifecycle()
    val homeCatalogGroups by viewModel.homeCatalogGroups.collectAsStateWithLifecycle()
    val videoOrientation by viewModel.videoOrientation.collectAsStateWithLifecycle()
    val skipIntroConfig by viewModel.skipIntroConfig.collectAsStateWithLifecycle()
    val openSubtitlesConfigured by viewModel.openSubtitlesKeyConfigured.collectAsStateWithLifecycle()
    val debridConfigured by viewModel.debridTokenConfigured.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val downloadLocation by viewModel.downloadLocation.collectAsStateWithLifecycle()
    val completedDownloads by viewModel.completedDownloadCount.collectAsStateWithLifecycle()
    val migration by viewModel.downloadMigration.collectAsStateWithLifecycle()

    var openSubtitlesKey by remember { mutableStateOf("") }
    var debridToken by remember { mutableStateOf("") }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) viewModel.exportBackup(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importBackup(uri)
    }
    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) viewModel.onDownloadFolderSelected(uri)
    }

    LaunchedEffect(message) {
        message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.consumeMessage()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        Text("Settings", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Sources, playback, downloads, security and backups",
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary,
        )
        Spacer(Modifier.height(4.dp))

        SettingsSectionHeader("Library & Sources")
        SettingsCard {
            ListItem(
                headlineContent = { Text("Addons & Repositories") },
                supportingContent = { Text("Manage installed sources") },
                trailingContent = {
                    TextButton(onClick = { navController.navigate("addons") }) { Text("Open") }
                },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            ListItem(
                headlineContent = { Text("NSFW / Adult Content") },
                supportingContent = { Text("Show adult addons, catalogs, Home rows, search results and library. Applies immediately.") },
                trailingContent = {
                    Switch(checked = showAdult, onCheckedChange = viewModel::setAdultContentEnabled)
                },
            )
        }

        SettingsSectionHeader("Home Catalogs")
        SettingsCard {
            ListItem(
                headlineContent = { Text("Manage Catalogs") },
                supportingContent = { Text("Choose which addon catalogs appear as rows on Home") },
                trailingContent = {
                    TextButton(
                        onClick = viewModel::resetHomeCatalogs,
                        enabled = homeCatalogGroups.any { group -> group.catalogs.any { !it.visible } },
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) { Text("Reset to all") }
                },
            )
            if (homeCatalogGroups.isEmpty()) {
                Text(
                    "Install an addon to see its Home catalogs here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                )
            } else {
                homeCatalogGroups.forEach { group ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                group.addonName,
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            if (group.addonIsAdult) {
                                CatalogTypeBadge(type = "ADULT", isAdult = true)
                            }
                        }
                        group.catalogs.forEach { catalog ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    catalog.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                CatalogTypeBadge(type = catalog.type, isAdult = catalog.isAdult)
                                Spacer(Modifier.width(8.dp))
                                Switch(
                                    checked = catalog.visible,
                                    onCheckedChange = { viewModel.setHomeCatalogVisible(catalog.key, it) },
                                )
                            }
                        }
                    }
                }
            }
        }

        SettingsSectionHeader("Downloads")
        SettingsCard {
            ListItem(
                leadingContent = {
                    Icon(
                        Icons.Filled.FolderOpen,
                        contentDescription = null,
                        tint = if (downloadLocation.isCustom && !downloadLocation.available) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                },
                headlineContent = {
                    Text(if (downloadLocation.isCustom) "Downloads Location \u00b7 Shared Folder" else "Downloads Location")
                },
                supportingContent = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            downloadLocation.folderName,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (downloadLocation.detail.isNotBlank()) {
                            Text(
                                downloadLocation.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary,
                            )
                        }
                    }
                },
            )
            Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!downloadLocation.available) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            Icons.Filled.WarningAmber,
                            contentDescription = "Folder unavailable",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            "Access to this folder was revoked or its storage is disconnected. " +
                                "New downloads will stay in internal storage until you pick a folder again.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { folderPicker.launch(null) },
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) { Text(if (downloadLocation.isCustom) "Change Folder" else "Choose Folder") }
                    if (downloadLocation.isCustom) {
                        OutlinedButton(
                            onClick = viewModel::useInternalDownloadStorage,
                            modifier = Modifier.heightIn(min = 44.dp),
                        ) { Text("Use Internal Storage") }
                    }
                }
                if (completedDownloads > 0) {
                    OutlinedButton(
                        onClick = viewModel::moveCompletedDownloads,
                        enabled = !migration.running && downloadLocation.available,
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) {
                        Text(
                            if (migration.running) {
                                "Moving downloads\u2026 ${migration.done}/${migration.total.coerceAtLeast(completedDownloads)}"
                            } else {
                                "Move Existing Downloads ($completedDownloads)"
                            },
                        )
                    }
                }
                if (migration.running) {
                    if (migration.total > 0) {
                        LinearProgressIndicator(
                            progress = { migration.done.toFloat() / migration.total.coerceAtLeast(1) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                Text(
                    "Downloads are prepared in private storage and copied into the chosen folder once " +
                        "complete. Moving existing downloads keeps the original copy until each file " +
                        "has been verified.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            ListItem(
                headlineContent = { Text("Wi-Fi Only Downloads") },
                supportingContent = { Text("Only download while on an unmetered connection") },
                trailingContent = {
                    Switch(checked = wifiOnly, onCheckedChange = viewModel::setWifiOnlyDownloads)
                },
            )
        }

        SettingsSectionHeader("Playback / Video Player")
        SettingsCard {
            ListItem(
                headlineContent = { Text("Orientation Lock") },
                supportingContent = {
                    Text("Persistent across all videos and restarts. The player deck can lock, unlock or switch orientation at any time.")
                },
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OrientationMode.entries.forEach { mode ->
                    FilterChip(
                        selected = videoOrientation == mode,
                        onClick = { viewModel.setVideoOrientation(mode) },
                        label = { Text(mode.label, maxLines = 1) },
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            ListItem(
                headlineContent = { Text("Skip Intro") },
                supportingContent = {
                    Text("Show a Skip Intro button during detected intros. Falls back to the window below for series without timestamp metadata.")
                },
                trailingContent = {
                    Switch(
                        checked = skipIntroConfig.enabled,
                        onCheckedChange = viewModel::setSkipIntroEnabled,
                    )
                },
            )
            SkipIntroWindowEditor(
                config = skipIntroConfig,
                onSave = viewModel::setSkipIntroWindow,
            )
        }

        SettingsSectionHeader("Storage & Performance")
        SettingsCard {
            ListItem(
                headlineContent = { Text("Catalog Cache") },
                supportingContent = { Text("Cached catalogs are loaded from disk on startup for faster browsing") },
                trailingContent = {
                    OutlinedButton(
                        onClick = { viewModel.clearCatalogCache() },
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) { Text("Clear") }
                },
            )
        }

        SettingsSectionHeader("Secure Tokens")
        Text(
            "Stored encrypted with an Android Keystore AES-GCM key; excluded from backups.",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
        )
        OutlinedTextField(
            value = openSubtitlesKey,
            onValueChange = { openSubtitlesKey = it },
            label = { Text("OpenSubtitles API Key") },
            supportingText = {
                Text(if (openSubtitlesConfigured) "Configured" else "Not configured")
            },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    viewModel.saveOpenSubtitlesKey(openSubtitlesKey)
                    openSubtitlesKey = ""
                },
                modifier = Modifier.heightIn(min = 44.dp),
            ) { Text("Save Key") }
            if (openSubtitlesConfigured) {
                OutlinedButton(
                    onClick = { viewModel.saveOpenSubtitlesKey("") },
                    modifier = Modifier.heightIn(min = 44.dp),
                ) { Text("Clear") }
            }
        }

        OutlinedTextField(
            value = debridToken,
            onValueChange = { debridToken = it },
            label = { Text("Optional Debrid Token") },
            supportingText = {
                Text(
                    if (debridConfigured) {
                        "Configured \u00b7 debrid stream resolution is not implemented in this build"
                    } else {
                        "Stored securely \u00b7 debrid stream resolution is not implemented in this build"
                    }
                )
            },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    viewModel.saveDebridToken(debridToken)
                    debridToken = ""
                },
                modifier = Modifier.heightIn(min = 44.dp),
            ) { Text("Save Token") }
            if (debridConfigured) {
                OutlinedButton(
                    onClick = { viewModel.saveDebridToken("") },
                    modifier = Modifier.heightIn(min = 44.dp),
                ) { Text("Clear") }
            }
        }

        SettingsSectionHeader("Backup / Restore")
        Text(
            "Exports addons, repositories and settings as JSON. API keys, tokens and folder permissions are never included.",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { exportLauncher.launch("everything-media-backup.json") },
                modifier = Modifier.heightIn(min = 44.dp),
            ) { Text("Export") }
            OutlinedButton(
                onClick = { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                modifier = Modifier.heightIn(min = 44.dp),
            ) { Text("Import") }
        }
        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun SkipIntroWindowEditor(
    config: SkipIntroConfig,
    onSave: (Long, Long) -> Unit,
) {
    var startText by remember(config.fallbackStartMs) {
        mutableStateOf((config.fallbackStartMs / 1000L).toString())
    }
    var endText by remember(config.fallbackEndMs) {
        mutableStateOf((config.fallbackEndMs / 1000L).toString())
    }
    var error by remember { mutableStateOf<String?>(null) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "Fallback Intro Window (series without metadata)",
            style = MaterialTheme.typography.labelLarge,
            color = TextSecondary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = startText,
                onValueChange = {
                    startText = it.filter(Char::isDigit).take(5)
                    error = null
                },
                label = { Text("Start (s)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = endText,
                onValueChange = {
                    endText = it.filter(Char::isDigit).take(5)
                    error = null
                },
                label = { Text("End (s)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    val startSeconds = startText.toLongOrNull()
                    val endSeconds = endText.toLongOrNull()
                    val maxSeconds = SkipIntroConfig.MAX_WINDOW_MS / 1000L
                    if (startSeconds == null || endSeconds == null ||
                        startSeconds < 0L || endSeconds <= startSeconds || endSeconds > maxSeconds
                    ) {
                        error = "Enter valid seconds: end must be after start and within 30 minutes."
                    } else {
                        error = null
                        onSave(startSeconds * 1000L, endSeconds * 1000L)
                    }
                },
                modifier = Modifier.align(Alignment.CenterVertically).heightIn(min = 44.dp),
            ) { Text("Save") }
        }
        Text(
            "Used when an episode has no intro markers. Defaults to 0–90 seconds.",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
        )
        error?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun CatalogTypeBadge(type: String, isAdult: Boolean) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (isAdult) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        contentColor = if (isAdult) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        },
    ) {
        Text(
            text = type.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun SettingsSectionHeader(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 12.dp, start = 4.dp),
    )
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
    ) {
        Column(content = content)
    }
}
