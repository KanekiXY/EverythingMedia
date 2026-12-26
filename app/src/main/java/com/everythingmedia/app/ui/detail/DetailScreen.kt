package com.everythingmedia.app.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.scale
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import android.net.Uri
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.everythingmedia.app.domain.model.Episode
import com.everythingmedia.app.domain.model.EpisodeOrdering
import com.everythingmedia.app.domain.model.MediaMeta
import com.everythingmedia.app.domain.model.MediaTypeNormalizer
import com.everythingmedia.app.domain.model.StreamLink
import com.everythingmedia.app.player.PlayerPayload
import com.everythingmedia.app.player.PlayerPayloadCodec
import com.everythingmedia.app.player.PlayerSubtitle
import com.everythingmedia.app.source.StreamResolution
import com.everythingmedia.app.ui.theme.Obsidian
import com.everythingmedia.app.ui.theme.SurfaceDark
import com.everythingmedia.app.ui.theme.TextPrimary
import com.everythingmedia.app.ui.theme.TextSecondary
import java.util.Locale

@Composable
fun DetailScreen(
    navController: NavController,
    type: String,
    id: String,
    providerId: String,
    episodeId: String = "",
    viewModel: DetailViewModel = hiltViewModel(),
) {
    LaunchedEffect(type, id, providerId, episodeId) {
        viewModel.load(type, id, providerId, episodeId)
    }
    val meta by viewModel.meta.collectAsStateWithLifecycle()
    val streams by viewModel.streams.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
    val isStreamsLoading by viewModel.isStreamsLoading.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val selectedEpisode by viewModel.selectedEpisode.collectAsStateWithLifecycle()
    val streamDiagnostics by viewModel.streamDiagnostics.collectAsStateWithLifecycle()
    val isOnline by viewModel.isOnline.collectAsStateWithLifecycle()

    val m = meta
    if (isLoading || (m == null && isStreamsLoading)) {
        DetailLoadingSkeleton()
        return
    }

    if (m == null) {
        if (streams.isNotEmpty()) {
            StreamsOnlyDetail(
                requestType = type,
                mediaId = id,
                streams = streams,
                diagnostics = streamDiagnostics,
                onRetry = { viewModel.load(type, id, providerId, episodeId) },
                onPlay = { stream ->
                    val streamUrl = stream.url ?: return@StreamsOnlyDetail
                    val payload = buildPlayerPayload(
                        meta = null,
                        requestType = type,
                        fallbackId = id,
                        fallbackTitle = id,
                        stream = stream,
                        streamUrl = streamUrl,
                        episode = null,
                    )
                    val encoded = PlayerPayloadCodec.encode(payload)
                    navController.navigate("player?payload=${Uri.encode(encoded)}")
                },
                onDownload = { stream -> viewModel.downloadStream(stream) },
            )
            return
        }
        Box(Modifier.fillMaxSize().background(Obsidian).padding(24.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(
                    imageVector = if (!isOnline) Icons.Filled.WifiOff else Icons.Filled.ErrorOutline,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(48.dp),
                )
                Text(
                    text = if (!isOnline) "No Internet Connection" else (error ?: "Title not found"),
                    color = TextPrimary,
                    style = MaterialTheme.typography.titleMedium,
                )
                if (!isOnline) {
                    Text(
                        "Connect to the internet and try again.",
                        color = TextSecondary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { viewModel.load(type, id, providerId, episodeId) },
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) { Text("Retry", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                    if (!isOnline) {
                        OutlinedButton(
                            onClick = { navController.navigate("downloads") },
                            modifier = Modifier.heightIn(min = 44.dp),
                        ) { Text("Downloads", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }
        return
    }

    val imageContext = LocalContext.current
    val backdropUrl = m.background?.takeIf { it.isNotBlank() } ?: m.poster?.takeIf { it.isNotBlank() }
    val backdropModel = remember(backdropUrl) {
        backdropUrl?.let { url ->
            ImageRequest.Builder(imageContext)
                .data(url)
                .size(Size(1080, 640))
                .crossfade(200)
                .build()
        }
    }
    val posterUrl = m.poster?.takeIf { it.isNotBlank() }
    val posterModel = remember(posterUrl, m.id) {
        posterUrl?.let { url ->
            ImageRequest.Builder(imageContext)
                .data(url)
                .size(Size(300, 450))
                .crossfade(200)
                .build()
        }
    }

    var expandedSynopsis by remember { mutableStateOf(false) }
    var showStreamSheet by remember { mutableStateOf(false) }

    val seasonKeys = remember(m.videos) { EpisodeOrdering.seasons(m.videos) }
    var selectedSeason by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(seasonKeys, selectedEpisode) {
        val episodeSeason = selectedEpisode?.let { it.season ?: 0 }?.takeIf { it in seasonKeys }
        if (selectedSeason == null || selectedSeason !in seasonKeys || episodeSeason != null) {
            selectedSeason = episodeSeason ?: seasonKeys.firstOrNull()
        }
    }
    Box(Modifier.fillMaxSize().background(Obsidian)) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 80.dp)) {
        item {
            com.everythingmedia.app.ui.common.OfflineBanner(isOnline = isOnline, onRetry = { viewModel.load(type, id, providerId, episodeId) }, onDownloads = { navController.navigate("downloads") })
        }
        item {
            Box(Modifier.fillMaxWidth().height(320.dp).background(SurfaceDark)) {
                if (backdropModel != null) {
                    AsyncImage(
                        model = backdropModel,
                        contentDescription = m.name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(listOf(Color.Transparent, Obsidian)),
                    )
                )
                if (posterModel != null) {
                    AsyncImage(
                        model = posterModel,
                        contentDescription = m.name,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(16.dp)
                            .size(width = 100.dp, height = 150.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(SurfaceDark),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
        }
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(m.name, style = MaterialTheme.typography.headlineSmall, color = TextPrimary, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    m.year?.let { AssistChip(onClick = {}, label = { Text(it.toString()) }) }
                    m.runtime?.let { AssistChip(onClick = {}, label = { Text(it) }) }
                    m.rating?.let { AssistChip(onClick = { }, label = { Text("★ ${String.format(Locale.US, "%.1f", it)}") }) }
                }
                if (m.genres.isNotEmpty()) {
                    Text(m.genres.joinToString(" · "), color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                }
                val description = m.description?.takeIf { it.isNotBlank() }
                if (description != null) {
                    Text(
                        description,
                        color = TextSecondary,
                        maxLines = if (expandedSynopsis) Int.MAX_VALUE else 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (description.length > 180) {
                        TextButton(onClick = { expandedSynopsis = !expandedSynopsis }) {
                            Text(if (expandedSynopsis) "Show less" else "Read more")
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { viewModel.addToLibrary() }, modifier = Modifier.heightIn(min = 40.dp)) { Text("Add to Library", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                    OutlinedButton(onClick = { viewModel.addToWatchlist() }, modifier = Modifier.heightIn(min = 40.dp)) { Text("Watchlist", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                }
            }
        }

        if (m.videos.isNotEmpty()) {
            item {
                Text("Episodes", style = MaterialTheme.typography.titleMedium, color = TextPrimary, modifier = Modifier.padding(16.dp))
            }
            item {
                LazyRow(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(seasonKeys, key = { it }) { season ->
                        FilterChip(
                            selected = selectedSeason == season,
                            onClick = { selectedSeason = season },
                            label = { Text(if (season == 0) "Specials" else "Season $season") },
                        )
                    }
                }
            }
            item {
                AnimatedContent(
                    targetState = selectedSeason,
                    transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(220)) },
                    label = "seasonEpisodes",
                ) { targetSeason ->
                    // Render from the animation's target season so the outgoing season keeps its
                    // own episode list while cross-fading instead of flashing the new list.
                    val seasonEpisodes = remember(m.videos, targetSeason) {
                        targetSeason?.let { EpisodeOrdering.episodesForSeason(m.videos, it) }
                            ?: emptyList()
                    }
                    LazyRow(
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(seasonEpisodes, key = { it.id }, contentType = { "episode" }) { episode ->
                            EpisodeCard(episode, selectedEpisode?.id == episode.id) {
                                viewModel.selectEpisode(episode)
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }

        item {
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { showStreamSheet = true },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 40.dp),
            ) {
                Text("Open Stream Picker (${streams.size})", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    if (showStreamSheet) {
        StreamPickerSheet(
            streams = streams,
            diagnostics = streamDiagnostics,
            onDismiss = { showStreamSheet = false },
            onPlay = { stream ->
                val streamUrl = stream.url ?: return@StreamPickerSheet
                val payload = buildPlayerPayload(
                    meta = m,
                    requestType = m.requestType,
                    fallbackId = id,
                    fallbackTitle = m.name,
                    stream = stream,
                    streamUrl = streamUrl,
                    episode = selectedEpisode,
                )
                val encoded = PlayerPayloadCodec.encode(payload)
                showStreamSheet = false
                navController.navigate("player?payload=${Uri.encode(encoded)}")
            },
            onDownload = { stream -> viewModel.downloadStream(stream) },
        )
    }
}
}

@Composable
private fun StreamsOnlyDetail(
    requestType: String,
    mediaId: String,
    streams: List<StreamLink>,
    diagnostics: StreamResolution.FetchDiagnostics? = null,
    onRetry: () -> Unit,
    onPlay: (StreamLink) -> Unit,
    onDownload: (StreamLink) -> Unit,
) {
    var showStreamSheet by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Obsidian).padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "Metadata unavailable",
                color = TextPrimary,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                "${MediaTypeNormalizer.routeType(requestType)} \u00b7 $mediaId",
                color = TextSecondary,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${streams.size} stream${if (streams.size == 1) "" else "s"} available",
                color = TextSecondary,
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { showStreamSheet = true },
                    modifier = Modifier.heightIn(min = 44.dp),
                ) { Text("Open Streams (${streams.size})", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                OutlinedButton(
                    onClick = onRetry,
                    modifier = Modifier.heightIn(min = 44.dp),
                ) { Text("Retry", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
    if (showStreamSheet) {
        StreamPickerSheet(
            streams = streams,
            diagnostics = diagnostics,
            onDismiss = { showStreamSheet = false },
            onPlay = { stream ->
                showStreamSheet = false
                onPlay(stream)
            },
            onDownload = onDownload,
        )
    }
}

private fun buildPlayerPayload(
    meta: MediaMeta?,
    requestType: String,
    fallbackId: String,
    fallbackTitle: String,
    stream: StreamLink,
    streamUrl: String,
    episode: Episode?,
): PlayerPayload {
    val mediaId = meta?.id?.takeIf { it.isNotBlank() } ?: fallbackId
    val canonicalType = meta?.type?.name?.lowercase()
        ?: MediaTypeNormalizer.parseFilterType(requestType)?.name?.lowercase()
        ?: requestType.lowercase()
    val rawType = meta?.requestType?.takeIf { it.isNotBlank() }
        ?: MediaTypeNormalizer.routeType(requestType)
    val isAdult = meta?.isAdultContent ?: MediaTypeNormalizer.isAdultType(rawType)
    return PlayerPayload(
        url = streamUrl,
        title = meta?.name?.takeIf { it.isNotBlank() } ?: fallbackTitle.ifBlank { fallbackId },
        headers = stream.headers,
        imdbId = mediaId.takeIf { it.startsWith("tt") },
        season = episode?.season,
        episode = episode?.episode,
        subtitles = stream.subtitles
            .filter { it.url.isNotBlank() }
            .map { sub ->
                PlayerSubtitle(
                    url = sub.url,
                    lang = sub.lang.ifBlank { "und" },
                    label = sub.label,
                )
            },
        mediaId = mediaId,
        episodeId = episode?.id,
        episodeTitle = episode?.title,
        mediaType = canonicalType,
        rawType = rawType,
        isAdult = isAdult,
        addonName = stream.providerName.takeIf { it.isNotBlank() },
        transportUrl = stream.transportUrl.takeIf { it.isNotBlank() },
        genres = meta?.genres.orEmpty(),
        poster = meta?.poster,
        providerId = stream.providerId,
        introStartMs = episode?.introStartMs,
        introEndMs = episode?.introEndMs,
        outroStartMs = episode?.outroStartMs,
    )
}

@Composable
private fun DetailLoadingSkeleton() {
    val transition = rememberInfiniteTransition(label = "detailSkeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.22f,
        targetValue = 0.48f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
        label = "detailSkeletonAlpha",
    )
    val block = SurfaceDark.copy(alpha = alpha)
    LazyColumn(Modifier.fillMaxSize().background(Obsidian)) {
        item {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(320.dp)
                    .background(block),
            )
        }
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.fillMaxWidth(0.6f).height(26.dp).clip(RoundedCornerShape(6.dp)).background(block))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(3) {
                        Box(Modifier.size(64.dp, 28.dp).clip(RoundedCornerShape(14.dp)).background(block))
                    }
                }
                repeat(3) { index ->
                    Box(
                        Modifier
                            .fillMaxWidth(if (index == 2) 0.7f else 1f)
                            .height(12.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(block),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(132.dp, 40.dp).clip(RoundedCornerShape(20.dp)).background(block))
                    Box(Modifier.size(108.dp, 40.dp).clip(RoundedCornerShape(20.dp)).background(block))
                }
            }
        }
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.fillMaxWidth(0.3f).height(18.dp).clip(RoundedCornerShape(4.dp)).background(block))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    repeat(3) {
                        Box(
                            Modifier
                                .width(220.dp)
                                .height(130.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(block),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeCard(episode: Episode, selected: Boolean, onClick: () -> Unit) {
    val interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, label = "scale")
    val context = LocalContext.current
    val thumbnailModel = remember(episode.thumbnail) {
        episode.thumbnail?.takeIf { it.isNotBlank() }?.let { url ->
            ImageRequest.Builder(context).data(url).size(Size(440, 248)).crossfade(200).build()
        }
    }
    Card(
        onClick = onClick,
        interactionSource = interactionSource,
        modifier = Modifier.width(220.dp).scale(scale).clip(RoundedCornerShape(12.dp)),
        colors = CardDefaults.cardColors(containerColor = if (selected) SurfaceDark else SurfaceDark.copy(alpha = 0.6f)),
        border = if (selected) androidx.compose.foundation.BorderStroke(1.dp, com.everythingmedia.app.ui.theme.AccentViolet) else null,
    ) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(SurfaceDark)) {
                if (thumbnailModel != null) {
                    AsyncImage(
                        model = thumbnailModel,
                        contentDescription = episode.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Text("No image", color = TextSecondary, modifier = Modifier.align(Alignment.Center))
                }
            }
            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "E${episode.episode?.toString()?.padStart(2, '0') ?: "?"} \u00b7 ${episode.title}",
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                )
                val releasedDate = com.everythingmedia.app.util.ReleaseDateFormatter.format(episode.released)
                Text(
                    listOfNotNull(releasedDate, episode.runtime).joinToString(" \u00b7 "),
                    color = TextSecondary,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                )
                if (!episode.overview.isNullOrBlank()) {
                    Text(
                        episode.overview,
                        color = TextSecondary,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun StreamRow(stream: StreamLink, onPlay: (String) -> Unit, onDownload: () -> Unit = {}) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stream.name.ifBlank { "Stream" }, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                Text(
                    listOfNotNull(stream.quality, stream.codec, stream.audio, stream.source, stream.sizeBytes?.let { "${it / 1024 / 1024} MB" }, stream.providerName)
                        .joinToString(" • "),
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
            }
            IconButton(onClick = { stream.url?.let(onPlay) }) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Play", tint = TextPrimary)
            }
            IconButton(onClick = onDownload) {
                Icon(Icons.Default.Download, contentDescription = "Download", tint = TextPrimary)
            }
        }
    }
}
