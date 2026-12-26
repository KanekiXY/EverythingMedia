package com.everythingmedia.app.player

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.everythingmedia.app.ui.theme.AccentViolet
import com.everythingmedia.app.ui.theme.TextPrimary
import com.everythingmedia.app.ui.theme.TextSecondary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToLong

private const val DELAY_RANGE_MS = 2_000f
private const val DELAY_STEPS = 39 // 100 ms increments across ±2 s

/**
 * Captions sheet: embedded / addon text tracks, OpenSubtitles search, local .srt/.vtt files and
 * a subtitle delay offset applied to sideloaded subtitles.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubtitlePickerSheet(
    imdbId: String?,
    season: Int?,
    episode: Int?,
    viewModel: PlayerViewModel,
    textTracks: List<TextTrackInfo> = emptyList(),
    delayMs: Long = 0L,
    delayEnabled: Boolean = false,
    onDismiss: () -> Unit,
    onAttach: (url: String, language: String?, label: String?) -> Unit,
    onSelectTextTrack: (TextTrackInfo) -> Unit = {},
    onDisableTextTracks: () -> Unit = {},
    onDelayChange: (Long) -> Unit = {},
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var results by remember { mutableStateOf<List<SubtitleResult>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var resolvingId by remember { mutableStateOf<String?>(null) }
    var language by remember { mutableStateOf<String?>(null) }
    var delayValue by remember(delayMs) { mutableStateOf(delayMs.toFloat()) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            } catch (_: SecurityException) {
                // Some providers grant only a temporary read permission; that is still usable this session.
            }
            val label = uri.lastPathSegment
                ?.substringAfterLast('/')
                ?.takeIf { it.isNotBlank() }
            onAttach(uri.toString(), null, label)
        }
    }

    LaunchedEffect(imdbId, season, episode, language) {
        loading = true
        error = null
        try {
            results = viewModel.searchSubtitles(imdbId, season, episode, language)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            results = emptyList()
            error = "Could not load subtitles"
        } finally {
            loading = false
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 560.dp).padding(horizontal = 16.dp)) {
            item {
                Text("Subtitles", style = MaterialTheme.typography.titleLarge, color = TextPrimary)
                Spacer(Modifier.height(12.dp))
            }

            if (textTracks.isNotEmpty()) {
                item {
                    Text("Tracks", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                }
                items(textTracks, key = { "track-${it.textGroupIndex}-${it.trackIndex}" }) { track ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = track.supported) { onSelectTextTrack(track) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                track.displayName(),
                                color = TextPrimary,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (track.selected) {
                            Icon(Icons.Filled.Check, contentDescription = "Selected", tint = AccentViolet)
                        }
                    }
                }
                if (textTracks.any { it.selected }) {
                    item {
                        TextButton(onClick = onDisableTextTracks) {
                            Text("Disable Subtitles", color = TextSecondary)
                        }
                    }
                }
                item { Spacer(Modifier.height(4.dp)) }
            }

            item {
                Text("Subtitle Delay", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                Text(
                    if (delayEnabled) {
                        "Applied to the active sideloaded subtitle (SRT / VTT): " +
                            formatDelay(delayValue.roundToLong())
                    } else {
                        "Pick a subtitle first to enable the delay offset."
                    },
                    color = TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                )
                Slider(
                    value = delayValue,
                    onValueChange = { delayValue = it },
                    valueRange = -DELAY_RANGE_MS..DELAY_RANGE_MS,
                    steps = DELAY_STEPS,
                    enabled = delayEnabled,
                    onValueChangeFinished = {
                        onDelayChange(delayValue.roundToLong() / 100L * 100L)
                    },
                )
                Spacer(Modifier.height(4.dp))
            }

            item {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf("en", "es", "fr", "de", "it").forEach { lang ->
                        FilterChip(
                            selected = language == lang,
                            onClick = { language = if (language == lang) null else lang },
                            label = { Text(lang.uppercase()) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Button(onClick = { picker.launch(arrayOf("*/*")) }) {
                    Text("Pick local .srt/.vtt/.ass")
                }
            }

            if (loading) {
                item { Text("Loading...", color = TextSecondary) }
            } else {
                error?.let { message ->
                    item { Text(message, color = MaterialTheme.colorScheme.error) }
                }
                if (imdbId.isNullOrBlank()) {
                    item {
                        Text(
                            "No IMDb ID available for online subtitle search. Pick a local subtitle file instead.",
                            color = TextSecondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                items(results, key = { it.id }, contentType = { "subtitle" }) { sub ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                buildString {
                                    append(sub.language.uppercase())
                                    if (sub.hearingImpaired) append(" \u00b7 HI")
                                    if (sub.forced) append(" \u00b7 Forced")
                                },
                                color = TextPrimary,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            sub.release?.let {
                                Text(
                                    it,
                                    color = TextSecondary,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            enabled = resolvingId == null,
                            onClick = {
                                if (resolvingId == null) {
                                    resolvingId = sub.fileId
                                    scope.launch {
                                        try {
                                            val link = viewModel.resolveSubtitle(sub.fileId)
                                            if (link != null) {
                                                val label = buildString {
                                                    append(
                                                        TrackSelectionDefaults.languageDisplayName(sub.language)
                                                            ?: sub.language.uppercase(Locale.ROOT),
                                                    )
                                                    if (sub.hearingImpaired) append(" \u00b7 HI")
                                                    if (sub.forced) append(" \u00b7 Forced")
                                                }
                                                onAttach(link, sub.language, label)
                                            } else {
                                                error = "Could not get subtitle link"
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            error = "Could not get subtitle link"
                                        } finally {
                                            resolvingId = null
                                        }
                                    }
                                }
                            },
                        ) {
                            Text(if (resolvingId == sub.fileId) "..." else "Use", maxLines = 1)
                        }
                    }
                }
                if (results.isEmpty() && error == null && !imdbId.isNullOrBlank()) {
                    item {
                        Text(
                            "No subtitles found. Check your OpenSubtitles API key in Settings, or pick a local file.",
                            color = TextSecondary,
                        )
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

private fun TextTrackInfo.displayName(): String {
    val lang = TrackSelectionDefaults.languageDisplayName(
        TrackSelectionDefaults.resolveLanguage(language, label) ?: language,
    )
    return label?.takeIf { it.isNotBlank() }
        ?: lang
        ?: "Track ${trackIndex + 1}"
}

private fun formatDelay(delayMs: Long): String =
    String.format(Locale.US, "%+.1f s", delayMs / 1000f)
