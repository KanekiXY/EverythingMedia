package com.everythingmedia.app.ui.downloads

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.everythingmedia.app.data.local.db.DownloadEntity
import com.everythingmedia.app.player.ExternalPlayer
import com.everythingmedia.app.player.PlayerPayload
import com.everythingmedia.app.player.PlayerPayloadCodec
import com.everythingmedia.app.ui.theme.TextSecondary
import com.everythingmedia.app.util.FormatUtils

@Composable
fun DownloadsScreen(navController: NavController, viewModel: DownloadsViewModel = hiltViewModel()) {
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("Active", "Paused", "Completed", "Failed")
    val filtered = remember(downloads, selectedTab) {
        when (selectedTab) {
            0 -> downloads.filter { it.status == "queued" || it.status == "downloading" }
            1 -> downloads.filter { it.status == "paused" }
            2 -> downloads.filter { it.status == "completed" }
            else -> downloads.filter { it.status == "failed" || it.status == "cancelled" }
        }
    }

    Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = selectedTab) {
            tabs.forEachIndexed { index, title ->
                val count = remember(downloads, index) {
                    when (index) {
                        0 -> downloads.count { it.status == "queued" || it.status == "downloading" }
                        1 -> downloads.count { it.status == "paused" }
                        2 -> downloads.count { it.status == "completed" }
                        else -> downloads.count { it.status == "failed" || it.status == "cancelled" }
                    }
                }
                Tab(
                    selected = selectedTab == index,
                    onClick = { selectedTab = index },
                    text = {
                        Text(
                            if (count > 0) "$title ($count)" else title,
                            maxLines = 1,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    },
                )
            }
        }
        if (filtered.isEmpty()) {
            EmptyDownloadsState(selectedTab, hasAnyDownloads = downloads.isNotEmpty())
        } else {
            LazyColumn(
                Modifier.fillMaxSize().padding(horizontal = 12.dp),
                contentPadding = PaddingValues(top = 8.dp, bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(filtered, key = { it.id }, contentType = { "download" }) { d ->
                    DownloadRow(d, viewModel, navController)
                }
            }
        }
    }
}

@Composable
private fun EmptyDownloadsState(tab: Int, hasAnyDownloads: Boolean) {
    val (icon: ImageVector, title: String, body: String) = when {
        tab == 0 && !hasAnyDownloads -> Triple(
            Icons.Filled.DownloadDone,
            "No downloads yet",
            "Choose a stream from any title and tap Download to save it for offline viewing.",
        )
        tab == 0 -> Triple(Icons.Filled.DownloadDone, "Nothing downloading", "Queued and active downloads appear here.")
        tab == 1 -> Triple(Icons.Filled.CloudOff, "No paused downloads", "Paused downloads keep their progress and can be resumed anytime.")
        tab == 2 -> Triple(Icons.Filled.DownloadDone, "No completed downloads", "Finished downloads are listed here and play without a connection.")
        else -> Triple(Icons.Filled.FolderOff, "No failed downloads", "Failed or cancelled downloads can be retried from here.")
    }
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(icon, contentDescription = null, tint = TextSecondary.copy(alpha = 0.7f), modifier = Modifier.size(48.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
fun DownloadRow(d: DownloadEntity, vm: DownloadsViewModel, navController: NavController?) {
    val context = LocalContext.current
    var resolving by remember(d.id) { mutableStateOf(false) }
    val progress = if (d.totalBytes > 0L) {
        (d.downloadedBytes.toFloat() / d.totalBytes.toFloat()).coerceIn(0f, 1f)
    } else {
        null
    }
    val statusLabel = when (d.status) {
        "queued" -> "Queued"
        "downloading" -> "Downloading"
        "paused" -> "Paused"
        "completed" -> "Completed"
        "failed" -> "Failed"
        "cancelled" -> "Cancelled"
        else -> d.status
    }
    val statusColor = when (d.status) {
        "completed" -> Color(0xFF22C55E)
        "failed", "cancelled" -> MaterialTheme.colorScheme.error
        "paused" -> Color(0xFFF59E0B)
        else -> MaterialTheme.colorScheme.primary
    }

    fun openInternal(target: ResolvedDownload) {
        val payload = PlayerPayload(
            url = target.uri.toString(),
            title = target.fileName,
            mediaId = d.mediaId,
            episodeId = d.episodeId,
            mediaType = d.mediaType?.takeIf { it.isNotBlank() } ?: d.rawType.takeIf { it.isNotBlank() },
            rawType = d.rawType.takeIf { it.isNotBlank() },
            isAdult = d.isAdult,
            genres = d.genres.split('|').map { it.trim() }.filter { it.isNotEmpty() },
        )
        val encoded = PlayerPayloadCodec.encode(payload)
        if (navController != null) {
            navController.navigate("player?payload=${Uri.encode(encoded)}")
        } else {
            ExternalPlayer.launch(context, target.uri.toString(), d.fileName)
        }
    }

    fun openExternal(target: ResolvedDownload) {
        ExternalPlayer.launch(context, target.uri.toString(), d.fileName)
    }

    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    d.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                )
                Text(
                    statusLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            if (progress == null && d.status == "downloading") {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                val shown = progress ?: if (d.status == "completed") 1f else 0f
                LinearProgressIndicator(
                    progress = { shown },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(6.dp))
            val downloaded = FormatUtils.formatBytes(d.downloadedBytes) ?: "0 B"
            val totalPart = if (d.totalBytes > 0L) {
                " / ${FormatUtils.formatBytes(d.totalBytes) ?: "?"}"
            } else {
                ""
            }
            val speedPart = if (d.status == "downloading" && d.speedBytesPerSec > 0L) {
                " \u00b7 ${FormatUtils.formatBytes(d.speedBytesPerSec) ?: "0 B"}/s"
            } else {
                ""
            }
            val etaPart = if (d.status == "downloading" && d.etaSeconds > 0L) {
                " \u00b7 ${FormatUtils.formatDuration(d.etaSeconds)} left"
            } else {
                ""
            }
            val locationPart = if (d.status == "completed" && !d.outputUri.isNullOrBlank()) {
                " \u00b7 Shared folder"
            } else {
                ""
            }
            Text(
                "$downloaded$totalPart$speedPart$etaPart$locationPart",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (d.status) {
                    "downloading", "queued" -> Button(
                        onClick = { vm.pause(d) },
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) { Text("Pause", maxLines = 1) }
                    "paused" -> Button(
                        onClick = { vm.resume(d) },
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) { Text("Resume", maxLines = 1) }
                    "failed", "cancelled" -> Button(
                        onClick = { vm.retry(d) },
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) { Text("Retry", maxLines = 1) }
                    "completed" -> {
                        Button(
                            enabled = !resolving,
                            onClick = {
                                resolving = true
                                vm.resolvePlayback(d) { target ->
                                    resolving = false
                                    if (target == null) {
                                        Toast.makeText(context, "Downloaded file is no longer available", Toast.LENGTH_SHORT).show()
                                    } else {
                                        try {
                                            openInternal(target)
                                        } catch (_: Exception) {
                                            Toast.makeText(context, "Could not open file", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.heightIn(min = 44.dp),
                        ) { Text(if (resolving) "Opening\u2026" else "Play", maxLines = 1) }
                        OutlinedButton(
                            enabled = !resolving,
                            onClick = {
                                resolving = true
                                vm.resolvePlayback(d) { target ->
                                    resolving = false
                                    if (target == null) {
                                        Toast.makeText(context, "Downloaded file is no longer available", Toast.LENGTH_SHORT).show()
                                    } else {
                                        try {
                                            openExternal(target)
                                        } catch (_: Exception) {
                                            Toast.makeText(context, "Could not open file", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.heightIn(min = 44.dp),
                        ) { Text("External", maxLines = 1) }
                    }
                }
                if (d.status in listOf("downloading", "queued", "paused")) {
                    OutlinedButton(
                        onClick = { vm.cancel(d) },
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) { Text("Cancel", maxLines = 1) }
                }
                OutlinedButton(
                    onClick = { vm.delete(d) },
                    modifier = Modifier.heightIn(min = 44.dp),
                ) { Text("Delete", maxLines = 1) }
            }
        }
    }
}
