package com.everythingmedia.app.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.everythingmedia.app.domain.model.SourceType
import com.everythingmedia.app.domain.model.StreamLink
import com.everythingmedia.app.domain.model.StreamQualityCategory
import com.everythingmedia.app.domain.model.StreamQualityParser
import com.everythingmedia.app.domain.model.StreamSort
import com.everythingmedia.app.source.StreamResolution
import com.everythingmedia.app.ui.theme.AccentViolet
import com.everythingmedia.app.ui.theme.Obsidian
import com.everythingmedia.app.ui.theme.SurfaceDark
import com.everythingmedia.app.ui.theme.SurfaceElevated
import com.everythingmedia.app.ui.theme.TextPrimary
import com.everythingmedia.app.ui.theme.TextSecondary
import androidx.compose.ui.platform.LocalContext
import com.everythingmedia.app.ui.theme.BorderSubtle
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StreamPickerSheet(
    streams: List<StreamLink>,
    onDismiss: () -> Unit,
    onPlay: (StreamLink) -> Unit,
    onDownload: (StreamLink) -> Unit,
    diagnostics: StreamResolution.FetchDiagnostics? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedQuality by remember { mutableStateOf<StreamQualityCategory?>(null) }
    var sort by remember { mutableStateOf(StreamSort.BEST_QUALITY) }

    // Provider grouping: ordered by the deterministic stream sort (addon priority/name), each
    // chip carries a count badge. The selection falls back to "All" when its provider disappears.
    val providerChips = remember(streams) { StreamResolution.groupProviders(streams) }
    var selectedProviderKey by remember { mutableStateOf<String?>(null) }
    val effectiveProviderKey = selectedProviderKey?.takeIf { key ->
        providerChips.any { it.key == key }
    }

    val providerFiltered = remember(streams, effectiveProviderKey) {
        StreamResolution.filterByProvider(streams, effectiveProviderKey)
    }
    val filtered = providerFiltered.filter { s ->
        selectedQuality == null || StreamQualityParser.parse(s) == selectedQuality
    }
    val sorted = StreamQualityParser.sort(filtered, sort)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF0E0E16),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Pick Stream", style = MaterialTheme.typography.titleLarge, color = TextPrimary, fontWeight = FontWeight.Bold)
            Text("${streams.size} streams from ${providerChips.size} provider${if (providerChips.size == 1) "" else "s"}", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            StreamDiagnostics(diagnostics)

            LazyColumn {
                item {
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            FilterChip(
                                selected = effectiveProviderKey == null,
                                onClick = { selectedProviderKey = null },
                                label = { Text("All (${streams.size})", maxLines = 1) },
                            )
                        }
                        providerChips.forEach { chip ->
                            item {
                                FilterChip(
                                    selected = effectiveProviderKey == chip.key,
                                    onClick = { selectedProviderKey = if (effectiveProviderKey == chip.key) null else chip.key },
                                    label = { Text("${chip.label} (${chip.count})", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                )
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(8.dp)) }
                item {
                    androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            FilterChip(
                                selected = selectedQuality == null,
                                onClick = { selectedQuality = null },
                                label = { Text("All (${providerFiltered.size})", maxLines = 1) },
                            )
                        }
                        StreamQualityCategory.values().forEach { cat ->
                            val count = providerFiltered.count { StreamQualityParser.parse(it) == cat }
                            item {
                                FilterChip(
                                    selected = selectedQuality == cat,
                                    onClick = { selectedQuality = cat },
                                    label = { Text("${cat.label} ($count)", maxLines = 1) },
                                    enabled = count > 0,
                                )
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(8.dp)) }
                item {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StreamSort.values().forEach { s ->
                            AssistChip(
                                onClick = { sort = s },
                                label = { Text(s.label) },
                                colors = if (sort == s) androidx.compose.material3.AssistChipDefaults.assistChipColors(containerColor = AccentViolet.copy(alpha = 0.25f)) else androidx.compose.material3.AssistChipDefaults.assistChipColors(),
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(8.dp)) }
                items(sorted, key = { StreamResolution.rowKey(it) }, contentType = { "stream" }) { stream ->
                    StreamRowCard(stream, onPlay = { onPlay(stream) }, onDownload = { onDownload(stream) })
                    Spacer(Modifier.height(8.dp))
                }
                if (sorted.isEmpty()) {
                    item { Text("No streams for this filter", color = TextSecondary) }
                }
            }
        }
    }
}

@Composable
private fun StreamRowCard(stream: StreamLink, onPlay: () -> Unit, onDownload: () -> Unit) {
    val context = LocalContext.current
    val quality = StreamQualityParser.parse(stream)
    val badgeColor = when (quality) {
        StreamQualityCategory.UHD -> Color(0xFF7C5CFC)
        StreamQualityCategory.FHD -> Color(0xFF00D4FF)
        StreamQualityCategory.HD -> Color(0xFF22C55E)
        StreamQualityCategory.SD480 -> Color(0xFFF59E0B)
        StreamQualityCategory.SD360 -> Color(0xFF94A3B8)
        StreamQualityCategory.CAM -> Color(0xFFEF4444)
        StreamQualityCategory.OTHER -> Color(0xFF64748B)
    }
    CardContainer {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stream.providerName.ifBlank { "Addon" }, style = MaterialTheme.typography.labelMedium, color = AccentViolet, fontWeight = FontWeight.SemiBold)
                Box(Modifier.background(badgeColor.copy(alpha = 0.2f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp)) {
                    Text(quality.label, style = MaterialTheme.typography.labelSmall, color = badgeColor, fontWeight = FontWeight.Bold)
                }
            }
            Text(stream.name.ifBlank { "Stream" }, style = MaterialTheme.typography.bodyMedium, color = TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                stream.quality?.let { AssistChip(onClick = {}, label = { Text(it) }) }
                stream.codec?.let { AssistChip(onClick = {}, label = { Text(it) }) }
                stream.source?.let { AssistChip(onClick = {}, label = { Text(it) }) }
                stream.sizeBytes?.let { AssistChip(onClick = {}, label = { Text("${String.format(Locale.US, "%.2f", it / (1024.0 * 1024.0 * 1024.0))} GB") }) }
            }
            val torrent = stream.sourceType == SourceType.TORRENT
            if (torrent) {
                Text("Torrent stream \u2014 use an external torrent client", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            } else if (stream.url == null) {
                Text("This stream has no playable URL", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
            val adaptive = stream.url?.let { com.everythingmedia.app.download.DownloadStorage.isAdaptiveStream(it) } == true
            if (!torrent && adaptive) {
                Text("Adaptive HLS/DASH stream \u2014 download is not supported for segmented streams", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            }
            val playable = stream.url != null && !torrent
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onPlay,
                    enabled = playable,
                    modifier = Modifier.heightIn(min = 40.dp),
                ) { Text("Play", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                OutlinedButton(
                    onClick = { stream.url?.let { com.everythingmedia.app.player.ExternalPlayer.launch(context, it, stream.name, stream.headers) } },
                    enabled = playable,
                    modifier = Modifier.heightIn(min = 40.dp),
                ) { Text("External", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                OutlinedButton(
                    onClick = onDownload,
                    enabled = playable && !adaptive,
                    modifier = Modifier.heightIn(min = 40.dp),
                ) { Text("Download", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                OutlinedButton(
                    onClick = { stream.url?.let { com.everythingmedia.app.player.ExternalPlayer.downloadExternal(context, it, stream.name, stream.headers) } },
                    enabled = playable,
                    modifier = Modifier.heightIn(min = 40.dp),
                ) { Text("Ext. Download", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

/**
 * Per-request diagnostic summary (visible in debug/diagnostics mode). Shows the compact
 * queried/responded/empty/timed-out/failed counters plus an expandable per-provider breakdown
 * so no silently skipped or dropped provider can go unnoticed.
 */
@Composable
private fun StreamDiagnostics(diagnostics: StreamResolution.FetchDiagnostics?) {
    val d = diagnostics ?: return
    var showDetails by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            "${d.responded}/${d.providersQueried} responded \u00b7 ${d.empty} empty \u00b7 " +
                "${d.timedOut} timed out \u00b7 ${d.failed} failed \u00b7 " +
                "${d.rawTotal} raw \u00b7 ${d.dedupTotal} kept",
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
        )
        if (d.details.isNotEmpty()) {
            FilterChip(
                selected = showDetails,
                onClick = { showDetails = !showDetails },
                label = { Text("Per-provider details") },
            )
            if (showDetails) {
                d.details.forEach { result ->
                    val status = when {
                        result.timedOut -> "Timed out"
                        result.error != null -> "Failed: ${result.error}"
                        result.raw == 0 -> "Empty"
                        result.raw != result.kept -> "${result.raw} raw \u00b7 ${result.kept} kept"
                        else -> "${result.raw} streams"
                    }
                    Text(
                        "${result.addonName.ifBlank { result.addonId.ifBlank { "Addon" } }}: $status",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (result.timedOut || result.error != null) {
                            Color(0xFFEF4444)
                        } else {
                            TextSecondary
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CardContainer(content: @Composable () -> Unit) {
    androidx.compose.material3.Card(
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = SurfaceDark),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().border(1.dp, BorderSubtle, RoundedCornerShape(12.dp)),
    ) { content() }
}
