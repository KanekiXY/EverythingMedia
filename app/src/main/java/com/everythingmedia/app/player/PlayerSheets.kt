package com.everythingmedia.app.player

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Size
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.everythingmedia.app.domain.model.Episode
import com.everythingmedia.app.ui.theme.AccentViolet
import com.everythingmedia.app.ui.theme.SurfaceDark
import com.everythingmedia.app.ui.theme.SurfaceElevated
import com.everythingmedia.app.ui.theme.TextPrimary
import com.everythingmedia.app.ui.theme.TextSecondary
import com.everythingmedia.app.util.ReleaseDateFormatter
import kotlin.math.roundToInt

// -----------------------------------------------------------------------------------------------
// Embedded audio track selection
// -----------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AudioTracksSheet(
    tracks: List<AudioTrackInfo>,
    onSelect: (AudioTrackInfo) -> Unit,
    onDisableAudio: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("Audio Tracks", style = MaterialTheme.typography.titleLarge, color = TextPrimary)
            if (tracks.isEmpty()) {
                Text(
                    "No embedded audio tracks detected",
                    color = TextSecondary,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            tracks.forEach { track ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = track.supported) { onSelect(track) }
                        .defaultMinSize(minHeight = 48.dp)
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
                        track.detail()?.let {
                            Text(
                                it,
                                color = TextSecondary,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (track.selected) {
                        Icon(Icons.Filled.Check, contentDescription = "Selected", tint = AccentViolet)
                    }
                }
            }
            if (tracks.isNotEmpty()) {
                TextButton(onClick = onDisableAudio) {
                    Text("Disable Audio", color = TextSecondary)
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

private fun AudioTrackInfo.displayName(): String {
    val lang = TrackSelectionDefaults.languageDisplayName(
        TrackSelectionDefaults.resolveLanguage(language, label) ?: language,
    )
    return label?.takeIf { it.isNotBlank() }
        ?: lang
        ?: "Track ${trackIndex + 1}"
}

private fun AudioTrackInfo.detail(): String? {
    val lang = TrackSelectionDefaults.languageDisplayName(
        TrackSelectionDefaults.resolveLanguage(language, label) ?: language,
    )
    val labelText = label?.trim().orEmpty()
    return buildList {
        if (lang != null && !labelText.contains(lang, ignoreCase = true)) add(lang)
        if (channels > 0) add("$channels ch")
    }.takeIf { it.isNotEmpty() }?.joinToString(" \u00b7 ")
}

// -----------------------------------------------------------------------------------------------
// Playback speed
// -----------------------------------------------------------------------------------------------

private val PLAYBACK_SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaybackSpeedSheet(
    currentSpeed: Float,
    onSelect: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("Playback Speed", style = MaterialTheme.typography.titleLarge, color = TextPrimary)
            PLAYBACK_SPEEDS.forEach { speed ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onSelect(speed) }
                        .defaultMinSize(minHeight = 48.dp)
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${speed}x",
                        color = TextPrimary,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    if (speed == currentSpeed) {
                        Icon(Icons.Filled.Check, contentDescription = "Selected", tint = AccentViolet)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

// -----------------------------------------------------------------------------------------------
// Episodes drawer (series / anime) with in-player quality picker
// -----------------------------------------------------------------------------------------------

/** State of the in-player quality list for the episode selected in the drawer. */
sealed interface QualityPickerState {
    data object Idle : QualityPickerState
    data object Loading : QualityPickerState
    data class Ready(val options: List<StreamQualityOption>) : QualityPickerState
    data class Error(val message: String) : QualityPickerState
}

/**
 * Edge-anchored slide-over panel. It overlays the player without replacing it, so the video
 * stays visible (and keeps playing) while browsing episodes. Selecting an episode transitions
 * the same panel to a quality picker scoped to that episode.
 *
 * Dismissal: backdrop tap, swipe toward the anchored edge, close button, or back press
 * (back inside the quality step returns to the episode list first).
 */
@Composable
fun EpisodesDrawer(
    visible: Boolean,
    season: Int?,
    currentEpisodeId: String?,
    episodes: List<Episode>,
    loading: Boolean,
    error: String?,
    onRetryEpisodes: () -> Unit,
    qualityEpisode: Episode?,
    qualityState: QualityPickerState,
    currentUrl: String?,
    onEpisodeClick: (Episode) -> Unit,
    onQualitySelect: (Episode, StreamQualityOption) -> Unit,
    onQualityBack: () -> Unit,
    onQualityRetry: () -> Unit,
    onDismiss: () -> Unit,
    title: String = "Episodes",
    subtitle: String = "Pick an episode to switch source or quality",
    nextEpisode: Episode? = null,
    startingEpisodeId: String? = null,
    nextError: String? = null,
    onPlayNext: ((Episode) -> Unit)? = null,
) {
    BackHandler(enabled = visible) {
        if (qualityEpisode != null) onQualityBack() else onDismiss()
    }

    val configuration = LocalConfiguration.current
    val drawerWidth = remember(configuration.screenWidthDp) {
        (configuration.screenWidthDp * 0.88f).coerceAtMost(380f).dp
    }

    Box(Modifier.fillMaxSize()) {
        // Backdrop scrim: dims the video edge without hiding it; tapping dismisses the drawer.
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(180)),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.52f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
        }

        AnimatedVisibility(
            visible = visible,
            enter = slideInHorizontally(tween(260)) { it } + fadeIn(tween(180)),
            exit = slideOutHorizontally(tween(220)) { it } + fadeOut(tween(140)),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            val dismissThresholdPx = with(LocalDensity.current) { 72.dp.toPx() }
            var dragOffsetX by remember { mutableFloatStateOf(0f) }
            Surface(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(drawerWidth)
                    .offsetX { dragOffsetX.roundToInt() }
                    .pointerInput(visible) {
                        detectHorizontalDragGestures(
                            onDragStart = { dragOffsetX = 0f },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                dragOffsetX = (dragOffsetX + dragAmount).coerceAtLeast(0f)
                            },
                            onDragEnd = {
                                if (dragOffsetX >= dismissThresholdPx) onDismiss()
                                dragOffsetX = 0f
                            },
                            onDragCancel = { dragOffsetX = 0f },
                        )
                    },
                shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp),
                color = SurfaceDark,
                tonalElevation = 6.dp,
                shadowElevation = 16.dp,
            ) {
                AnimatedContent(
                    targetState = qualityEpisode,
                    transitionSpec = {
                        (fadeIn(tween(180)) + slideInHorizontally(tween(220)) { it / 5 }) togetherWith
                            (fadeOut(tween(120)) + slideOutHorizontally(tween(180)) { -it / 5 })
                    },
                    label = "episodesDrawerContent",
                ) { target ->
                    Column(
                        Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(
                                playerSafeAreaInsets().only(
                                    WindowInsetsSides.End + WindowInsetsSides.Top + WindowInsetsSides.Bottom,
                                ),
                            )
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        if (target == null) {
                            EpisodesListContent(
                                season = season,
                                currentEpisodeId = currentEpisodeId,
                                episodes = episodes,
                                loading = loading,
                                error = error,
                                onRetry = onRetryEpisodes,
                                onEpisodeClick = onEpisodeClick,
                                onClose = onDismiss,
                                title = title,
                                subtitle = subtitle,
                                nextEpisode = nextEpisode,
                                startingEpisodeId = startingEpisodeId,
                                nextError = nextError,
                                onPlayNext = onPlayNext,
                            )
                        } else {
                            QualityPickerContent(
                                episode = target,
                                state = qualityState,
                                currentUrl = currentUrl,
                                onSelect = { option -> onQualitySelect(target, option) },
                                onBack = onQualityBack,
                                onRetry = onQualityRetry,
                                onClose = onDismiss,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Anchored-edge offset helper (kept tiny so drag offsets never trigger layout passes). */
private fun Modifier.offsetX(pixels: () -> Int): Modifier =
    this.then(Modifier.graphicsLayer { translationX = pixels().toFloat() })

@Composable
private fun EpisodesListContent(
    season: Int?,
    currentEpisodeId: String?,
    episodes: List<Episode>,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onEpisodeClick: (Episode) -> Unit,
    onClose: () -> Unit,
    title: String,
    subtitle: String,
    nextEpisode: Episode?,
    startingEpisodeId: String?,
    nextError: String?,
    onPlayNext: ((Episode) -> Unit)?,
) {
    val seasons = remember(episodes) { episodes.mapNotNull { it.season }.distinct().sorted() }
    var selectedSeason by remember(season, seasons) { mutableStateOf(season) }
    val filtered = remember(episodes, selectedSeason) {
        if (selectedSeason == null) episodes else episodes.filter { it.season == selectedSeason }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(selectedSeason, episodes) {
        if (filtered.isEmpty()) return@LaunchedEffect
        val currentIndex = filtered.indexOfFirst { it.id == currentEpisodeId }
        if (currentIndex > 0) listState.scrollToItem(currentIndex) else listState.scrollToItem(0)
    }

    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = TextPrimary)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
            )
        }
        IconButton(onClick = onClose) {
            Icon(Icons.Filled.Close, contentDescription = "Close episodes", tint = TextPrimary)
        }
    }

    if (nextEpisode != null && onPlayNext != null) {
        Spacer(Modifier.height(8.dp))
        UpNextCard(
            episode = nextEpisode,
            starting = startingEpisodeId == nextEpisode.id,
            error = nextError,
            onPlay = { onPlayNext(nextEpisode) },
        )
    }

    if (seasons.size > 1) {
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            seasons.forEach { seasonNumber ->
                FilterChip(
                    selected = selectedSeason == seasonNumber,
                    onClick = { selectedSeason = seasonNumber },
                    label = { Text(if (seasonNumber == 0) "Specials" else "Season $seasonNumber") },
                )
            }
        }
    }

    Spacer(Modifier.height(8.dp))
    when {
        loading -> DrawerSkeletonList(count = 6)

        error != null -> DrawerMessage(
            icon = Icons.Filled.ErrorOutline,
            title = "Couldn't load episodes",
            body = error,
            primaryLabel = "Retry",
            onPrimary = onRetry,
        )

        episodes.isEmpty() && filtered.isEmpty() -> DrawerMessage(
            icon = Icons.Filled.Movie,
            title = "No episodes found",
            body = "This title doesn't list individual episodes for its current metadata source.",
            primaryLabel = "Retry",
            onPrimary = onRetry,
        )

        else -> LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(filtered, key = { it.id }, contentType = { "episode" }) { episode ->
                EpisodeRow(
                    episode = episode,
                    isCurrent = episode.id == currentEpisodeId,
                    onClick = { onEpisodeClick(episode) },
                )
            }
        }
    }
}

/** Compact next-episode callout in the Up Next drawer with instant handoff state. */
@Composable
private fun UpNextCard(
    episode: Episode,
    starting: Boolean,
    error: String?,
    onPlay: () -> Unit,
) {
    val code = episode.episode?.let { "E${it.toString().padStart(2, '0')}" }
    val heading = listOfNotNull(code, episode.title.takeIf { it.isNotBlank() })
        .joinToString(" \u00b7 ")
        .ifBlank { "Next episode" }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = SurfaceElevated,
    ) {
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    Icons.Filled.SkipNext,
                    contentDescription = null,
                    tint = AccentViolet,
                    modifier = Modifier.size(20.dp),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "UP NEXT",
                        style = MaterialTheme.typography.labelSmall,
                        color = AccentViolet,
                        maxLines = 1,
                    )
                    Text(
                        heading,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Button(
                    onClick = onPlay,
                    enabled = !starting,
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                ) {
                    if (starting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Text(if (error != null) "Retry" else "Play")
                    }
                }
            }
            if (error != null) {
                Text(
                    error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun EpisodeRow(
    episode: Episode,
    isCurrent: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val background = if (isCurrent) AccentViolet.copy(alpha = 0.16f) else Color.Transparent
    val thumbnailModel = remember(episode.thumbnail) {
        episode.thumbnail?.takeIf { it.isNotBlank() }?.let { url ->
            ImageRequest.Builder(context)
                .data(url)
                .size(Size(264, 150))
                .crossfade(150)
                .build()
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .clickable(onClick = onClick)
            .defaultMinSize(minHeight = 64.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            episode.episode?.let { "E${it.toString().padStart(2, '0')}" } ?: "\u00b7\u00b7",
            color = if (isCurrent) AccentViolet else TextSecondary,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.width(34.dp),
        )
        if (thumbnailModel != null) {
            AsyncImage(
                model = thumbnailModel,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(88.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(SurfaceElevated),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                episode.title.ifBlank { "Episode ${episode.episode ?: ""}".trim() },
                color = TextPrimary,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = buildList {
                episode.released?.let { ReleaseDateFormatter.format(it) ?: it }?.let(::add)
                episode.runtime?.takeIf { it.isNotBlank() }?.let(::add)
                if (isCurrent) add("Now playing")
            }.joinToString(" \u00b7 ")
            if (meta.isNotBlank()) {
                Text(
                    meta,
                    color = if (isCurrent) AccentViolet else TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (isCurrent) {
            Icon(Icons.Filled.Check, contentDescription = "Now playing", tint = AccentViolet)
        }
    }
}

@Composable
private fun QualityPickerContent(
    episode: Episode,
    state: QualityPickerState,
    currentUrl: String?,
    onSelect: (StreamQualityOption) -> Unit,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
) {
    val episodeCode = episode.episode?.let { "E${it.toString().padStart(2, '0')}" }
    val heading = listOfNotNull(episodeCode, episode.title.takeIf { it.isNotBlank() })
        .joinToString(" \u00b7 ")
        .ifBlank { "Episode" }

    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back to episodes",
                tint = TextPrimary,
            )
        }
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(
                "Choose Quality",
                style = MaterialTheme.typography.titleLarge,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                heading,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onClose) {
            Icon(Icons.Filled.Close, contentDescription = "Close quality picker", tint = TextPrimary)
        }
    }
    Spacer(Modifier.height(8.dp))

    when (state) {
        QualityPickerState.Idle, QualityPickerState.Loading -> {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Finding sources for ${episodeCode ?: "this episode"}\u2026",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(2.dp))
                DrawerSkeletonList(count = 4, height = 58)
            }
        }

        is QualityPickerState.Error -> DrawerMessage(
            icon = Icons.Filled.ErrorOutline,
            title = "No sources to play",
            body = state.message,
            primaryLabel = "Retry",
            onPrimary = onRetry,
            secondaryLabel = "Back to episodes",
            onSecondary = onBack,
        )

        is QualityPickerState.Ready -> {
            if (state.options.size == 1) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(SurfaceElevated)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Filled.Info, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(16.dp))
                    Text(
                        "Only one source was found for this episode.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                    )
                }
                Spacer(Modifier.height(8.dp))
            } else {
                val qualityCount = state.options.count { !it.isAuto }
                Text(
                    "${state.options.firstOrNull()?.streamCount ?: state.options.size} sources \u00b7 " +
                        "$qualityCount quality option${if (qualityCount == 1) "" else "s"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
                Spacer(Modifier.height(6.dp))
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(state.options, key = { it.key }, contentType = { "qualityOption" }) { option ->
                    QualityOptionRow(
                        option = option,
                        isPlaying = !currentUrl.isNullOrBlank() && option.stream.url == currentUrl,
                        onClick = { onSelect(option) },
                    )
                }
            }
        }
    }
}

@Composable
private fun QualityOptionRow(
    option: StreamQualityOption,
    isPlaying: Boolean,
    onClick: () -> Unit,
) {
    val container = if (isPlaying) AccentViolet.copy(alpha = 0.18f) else SurfaceElevated.copy(alpha = 0.7f)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(container)
            .clickable(onClick = onClick)
            .defaultMinSize(minHeight = 62.dp)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .width(48.dp)
                .height(30.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(AccentViolet.copy(alpha = if (option.isAuto) 0.32f else 0.20f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                option.badge,
                style = MaterialTheme.typography.labelMedium,
                color = TextPrimary,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            option.stream.providerName.takeIf { it.isNotBlank() }?.let { addon ->
                Text(
                    addon,
                    color = AccentViolet,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    option.label,
                    color = TextPrimary,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (option.isAuto) {
                    Text(
                        "Recommended",
                        color = AccentViolet,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                }
            }
            option.detail?.takeIf { it.isNotBlank() }?.let { detail ->
                Text(
                    detail,
                    color = TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (isPlaying) {
            Icon(Icons.Filled.Check, contentDescription = "Currently playing", tint = AccentViolet)
        } else {
            Icon(Icons.Filled.PlayArrow, contentDescription = "Play ${option.label}", tint = TextSecondary)
        }
    }
}

@Composable
private fun DrawerMessage(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(40.dp))
        Spacer(Modifier.height(10.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = TextPrimary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Text(body, style = MaterialTheme.typography.bodySmall, color = TextSecondary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Button(onClick = onPrimary, modifier = Modifier.defaultMinSize(minHeight = 44.dp)) { Text(primaryLabel) }
        if (secondaryLabel != null && onSecondary != null) {
            TextButton(onClick = onSecondary) { Text(secondaryLabel, color = TextSecondary) }
        }
    }
}

/**
 * One shared pulse animation drives every skeleton row. Previously each row owned its own
 * infinite transition (4-6 concurrent frame callbacks for a single loading list).
 */
@Composable
private fun DrawerSkeletonList(
    count: Int,
    height: Int = 60,
) {
    val transition = rememberInfiniteTransition(label = "drawerSkeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.55f,
        animationSpec = infiniteRepeatable(
            animation = tween(750),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "drawerSkeletonAlpha",
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(count) { DrawerSkeletonRow(height = height, alpha = alpha) }
    }
}

@Composable
private fun DrawerSkeletonRow(
    height: Int = 60,
    alpha: Float = 0.4f,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(height.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(SurfaceElevated.copy(alpha = alpha))
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .size(44.dp, 28.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(SurfaceDark.copy(alpha = 0.6f)),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(
                Modifier
                    .fillMaxWidth(0.7f)
                    .height(12.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(SurfaceDark.copy(alpha = 0.5f)),
            )
            Box(
                Modifier
                    .fillMaxWidth(0.45f)
                    .height(9.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(SurfaceDark.copy(alpha = 0.35f)),
            )
        }
    }
}
