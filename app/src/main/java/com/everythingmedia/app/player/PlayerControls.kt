package com.everythingmedia.app.player

import android.app.MediaRouteButton
import android.content.Context
import android.media.MediaRouter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.ScreenLockLandscape
import androidx.compose.material.icons.filled.ScreenLockPortrait
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.VolumeDown
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.everythingmedia.app.data.preferences.OrientationMode
import com.everythingmedia.app.ui.theme.AccentViolet
import com.everythingmedia.app.ui.theme.AccentVioletLight
import com.everythingmedia.app.util.FormatUtils
import kotlin.math.roundToInt

private val TopScrim = Brush.verticalGradient(
    0f to Color.Black.copy(alpha = 0.80f),
    1f to Color.Transparent,
)
private val BottomScrim = Brush.verticalGradient(
    0f to Color.Transparent,
    1f to Color.Black.copy(alpha = 0.85f),
)

// -----------------------------------------------------------------------------------------------
// Top bar: back, title / season-episode, cast route, overflow
// -----------------------------------------------------------------------------------------------

@Composable
fun PlayerTopBar(
    title: String,
    episodeLabel: String?,
    onBack: () -> Unit,
    onSubtitles: () -> Unit,
    onAudio: () -> Unit,
    onAspect: () -> Unit,
    onSpeed: () -> Unit,
    onExternalPlayer: () -> Unit,
    onExternalDownload: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Box(
        modifier
            .fillMaxWidth()
            .background(TopScrim)
            .windowInsetsPadding(
                WindowInsets.displayCutout.only(
                    WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                ),
            ),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White,
                )
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                    title.ifBlank { "Player" },
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                episodeLabel?.let {
                    Text(
                        it,
                        color = Color.White.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                }
            }
            CastRouteButton()
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = "More options", tint = Color.White)
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Subtitles") },
                    leadingIcon = { Icon(Icons.Filled.ClosedCaption, null) },
                    onClick = {
                        menuOpen = false
                        onSubtitles()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Audio Tracks") },
                    leadingIcon = { Icon(Icons.Filled.GraphicEq, null) },
                    onClick = {
                        menuOpen = false
                        onAudio()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Aspect Ratio") },
                    leadingIcon = { Icon(Icons.Filled.AspectRatio, null) },
                    onClick = {
                        menuOpen = false
                        onAspect()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Playback Speed") },
                    leadingIcon = { Icon(Icons.Filled.Speed, null) },
                    onClick = {
                        menuOpen = false
                        onSpeed()
                    },
                )
                DropdownMenuItem(
                    text = { Text("External Player") },
                    leadingIcon = { Icon(Icons.Filled.OpenInNew, null) },
                    onClick = {
                        menuOpen = false
                        onExternalPlayer()
                    },
                )
                DropdownMenuItem(
                    text = { Text("External Download") },
                    leadingIcon = { Icon(Icons.Filled.Download, null) },
                    onClick = {
                        menuOpen = false
                        onExternalDownload()
                    },
                )
            }
        }
    }
}

/**
 * Framework media route button so casting works without the androidx.mediarouter dependency.
 * Only composed while a remote route is available; the system chooser dialog is shown on tap.
 */
@Composable
private fun CastRouteButton(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val router = remember(context) {
        context.getSystemService(Context.MEDIA_ROUTER_SERVICE) as MediaRouter
    }
    var routesAvailable by remember { mutableStateOf(router.routeCount > 1) }
    DisposableEffect(router) {
        val callback = object : MediaRouter.Callback() {
            // Android 15 made these callbacks abstract; on older devices only add/remove fire
            // with the same signatures, which is enough for availability tracking.
            override fun onRouteSelected(router: MediaRouter, type: Int, route: MediaRouter.RouteInfo) {
                routesAvailable = router.routeCount > 1
            }

            override fun onRouteUnselected(router: MediaRouter, type: Int, route: MediaRouter.RouteInfo) = Unit

            override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) {
                routesAvailable = router.routeCount > 1
            }

            override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) {
                routesAvailable = router.routeCount > 1
            }

            override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = Unit

            override fun onRouteGrouped(
                router: MediaRouter,
                route: MediaRouter.RouteInfo,
                group: MediaRouter.RouteGroup,
                index: Int,
            ) = Unit

            override fun onRouteUngrouped(
                router: MediaRouter,
                route: MediaRouter.RouteInfo,
                group: MediaRouter.RouteGroup,
            ) = Unit

            override fun onRouteVolumeChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = Unit
        }
        router.addCallback(CAST_ROUTE_TYPES, callback)
        onDispose { router.removeCallback(callback) }
    }
    if (!routesAvailable) return
    AndroidView(
        factory = { ctx ->
            MediaRouteButton(ctx).apply { routeTypes = CAST_ROUTE_TYPES }
        },
        modifier = modifier.size(44.dp),
    )
}

// -----------------------------------------------------------------------------------------------
// Center: -10s / play-pause / +10s
// -----------------------------------------------------------------------------------------------

@Composable
fun PlayerCenterControls(
    isPlaying: Boolean,
    onReplay: () -> Unit,
    onForward: () -> Unit,
    onTogglePlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(28.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onReplay, modifier = Modifier.size(52.dp)) {
            Icon(
                Icons.Filled.Replay10,
                contentDescription = "Back 10 seconds",
                tint = Color.White,
                modifier = Modifier.size(38.dp),
            )
        }
        FilledIconButton(
            onClick = onTogglePlay,
            modifier = Modifier.size(76.dp),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = Color.White.copy(alpha = 0.16f),
                contentColor = Color.White,
            ),
        ) {
            Icon(
                if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (isPlaying) "Pause" else "Play",
                modifier = Modifier.size(42.dp),
            )
        }
        IconButton(onClick = onForward, modifier = Modifier.size(52.dp)) {
            Icon(
                Icons.Filled.Forward10,
                contentDescription = "Forward 10 seconds",
                tint = Color.White,
                modifier = Modifier.size(38.dp),
            )
        }
    }
}

// -----------------------------------------------------------------------------------------------
// Bottom: thin scrub bar + times, then the horizontally scrollable icon deck
// -----------------------------------------------------------------------------------------------

@Composable
fun PlayerBottomControls(
    positionMs: () -> Long,
    durationMs: Long,
    isPlaying: Boolean,
    isSeries: Boolean,
    aspectMode: AspectMode,
    playbackSpeed: Float,
    orientationMode: OrientationMode,
    subtitlesActive: Boolean,
    onScrub: (Long) -> Unit,
    onTogglePlay: () -> Unit,
    onSubtitles: () -> Unit,
    onAudio: () -> Unit,
    onAspect: () -> Unit,
    onExternalPlayer: () -> Unit,
    onExternalDownload: () -> Unit,
    onSpeed: () -> Unit,
    onEpisodes: () -> Unit,
    onToggleOrientationLock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .background(BottomScrim)
            .windowInsetsPadding(
                WindowInsets.displayCutout.only(
                    WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal,
                ),
            )
            .padding(top = 20.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Isolated so the 4 Hz position ticker only recomposes the seek bar/times, not the deck.
        PlayerSeekSection(
            positionMs = positionMs,
            durationMs = durationMs,
            onScrub = onScrub,
        )
        Spacer(Modifier.height(4.dp))
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            contentPadding = PaddingValues(horizontal = 10.dp),
        ) {
            item {
                DeckIcon(
                    icon = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    label = if (isPlaying) "Pause" else "Play",
                    onClick = onTogglePlay,
                )
            }
            if (isSeries) {
                item {
                    DeckIcon(
                        icon = Icons.Filled.PlaylistPlay,
                        label = "Episodes",
                        onClick = onEpisodes,
                    )
                }
            }
            item {
                DeckIcon(
                    icon = Icons.Filled.ClosedCaption,
                    label = "Subtitles",
                    active = subtitlesActive,
                    onClick = onSubtitles,
                )
            }
            item {
                DeckIcon(icon = Icons.Filled.GraphicEq, label = "Audio", onClick = onAudio)
            }
            item {
                val locked = orientationMode != OrientationMode.AUTO
                val icon = when (orientationMode) {
                    OrientationMode.AUTO -> Icons.Filled.ScreenRotation
                    OrientationMode.LANDSCAPE -> Icons.Filled.ScreenLockLandscape
                    OrientationMode.PORTRAIT -> Icons.Filled.ScreenLockPortrait
                }
                val label = when (orientationMode) {
                    OrientationMode.AUTO -> "Auto Rotate"
                    OrientationMode.LANDSCAPE -> "Landscape"
                    OrientationMode.PORTRAIT -> "Portrait"
                }
                val description = when (orientationMode) {
                    OrientationMode.AUTO -> "Auto rotate, orientation unlocked"
                    OrientationMode.LANDSCAPE -> "Landscape, orientation locked"
                    OrientationMode.PORTRAIT -> "Portrait, orientation locked"
                }
                DeckIcon(
                    icon = icon,
                    label = label,
                    active = locked,
                    contentDescription = description,
                    stateDescription = if (locked) "Locked" else "Unlocked",
                    onClick = onToggleOrientationLock,
                )
            }
            item {
                DeckIcon(
                    icon = Icons.Filled.AspectRatio,
                    label = "Aspect",
                    active = aspectMode != AspectMode.FIT,
                    onClick = onAspect,
                )
            }
            item {
                DeckIcon(
                    icon = Icons.Filled.Speed,
                    label = "Speed",
                    active = playbackSpeed != 1f,
                    onClick = onSpeed,
                )
            }
            item {
                DeckIcon(icon = Icons.Filled.OpenInNew, label = "External", onClick = onExternalPlayer)
            }
            item {
                DeckIcon(icon = Icons.Filled.Download, label = "Download", onClick = onExternalDownload)
            }
        }
    }
}

/**
 * Single-row deck icon: crisp icon plus one-line label, 54x52dp min touch target. The merged
 * clickable node exposes one explicit description and optional toggle state for TalkBack.
 */
@Composable
private fun DeckIcon(
    icon: ImageVector,
    label: String,
    active: Boolean = false,
    contentDescription: String = label,
    stateDescription: String? = null,
    onClick: () -> Unit,
) {
    val tint = if (active) AccentVioletLight else Color.White
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .semantics {
                role = Role.Button
                this.contentDescription = contentDescription
                if (stateDescription != null) this.stateDescription = stateDescription
            }
            .defaultMinSize(minWidth = 54.dp, minHeight = 52.dp)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Text(
            label,
            color = tint,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Seek bar + elapsed/remaining labels; reads the high-frequency position callback locally. */
@Composable
private fun PlayerSeekSection(
    positionMs: () -> Long,
    durationMs: Long,
    onScrub: (Long) -> Unit,
) {
    val currentPositionMs = positionMs().coerceAtLeast(0L)
    Column(Modifier.padding(horizontal = 16.dp)) {
        ThinSeekBar(
            positionMs = currentPositionMs,
            durationMs = durationMs,
            onScrub = onScrub,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                FormatUtils.formatMillis(currentPositionMs),
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
            )
            Text(
                if (durationMs > 0L) {
                    "−${FormatUtils.formatMillis((durationMs - currentPositionMs).coerceAtLeast(0L))} / " +
                        FormatUtils.formatMillis(durationMs)
                } else {
                    "--:--"
                },
                color = Color.White.copy(alpha = 0.7f),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

/** Thin Stremio-style scrub bar with a draggable thumb and live seek callbacks. */
@Composable
private fun ThinSeekBar(
    positionMs: Long,
    durationMs: Long,
    onScrub: (Long) -> Unit,
) {
    var dragPositionMs by remember { mutableStateOf<Long?>(null) }
    val shown = dragPositionMs ?: positionMs.coerceAtLeast(0L)
    val fraction = if (durationMs > 0L) (shown.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val trackHeight = 3.dp
    val thumbSize = 14.dp

    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(32.dp)
            .pointerInput(durationMs) {
                fun positionToMs(x: Float): Long {
                    if (durationMs <= 0L) return 0L
                    val f = (x / size.width).coerceIn(0f, 1f)
                    return (f * durationMs).toLong()
                }
                detectDragGestures(
                    onDragStart = { offset ->
                        val ms = positionToMs(offset.x)
                        dragPositionMs = ms
                        onScrub(ms)
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val ms = positionToMs(change.position.x)
                        dragPositionMs = ms
                        onScrub(ms)
                    },
                    onDragEnd = { dragPositionMs = null },
                    onDragCancel = { dragPositionMs = null },
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(trackHeight)
                .clip(RoundedCornerShape(2.dp))
                .background(Color.White.copy(alpha = 0.30f)),
        )
        Box(
            Modifier
                .fillMaxWidth(fraction)
                .height(trackHeight)
                .clip(RoundedCornerShape(2.dp))
                .background(AccentViolet),
        )
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .offset(x = (maxWidth - thumbSize) * fraction)
                .size(thumbSize)
                .clip(CircleShape)
                .background(if (dragPositionMs != null) AccentVioletLight else Color.White),
        )
    }
}

// -----------------------------------------------------------------------------------------------
// Gesture feedback HUD: translucent pill with icon + percentage / seek position
// -----------------------------------------------------------------------------------------------

@Composable
fun PlayerHudOverlay(hudState: State<PlayerHud?>, modifier: Modifier = Modifier) {
    val hud = hudState.value
    AnimatedVisibility(
        visible = hud != null,
        enter = fadeIn(animationSpec = tween(120)),
        exit = fadeOut(animationSpec = tween(220)),
        modifier = modifier,
    ) {
        hud?.let { HudPill(it) }
    }
}

@Composable
private fun HudPill(hud: PlayerHud) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color(0xB3121120),
        shadowElevation = 8.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (hud) {
                is PlayerHud.Brightness -> {
                    Icon(
                        Icons.Filled.BrightnessHigh,
                        contentDescription = "Brightness",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                    HudValue("Brightness", "${(hud.value * 100).roundToInt()}%", hud.value)
                }

                is PlayerHud.Volume -> {
                    val icon = when {
                        hud.value <= 0f -> Icons.Filled.VolumeOff
                        hud.value < 0.5f -> Icons.Filled.VolumeDown
                        else -> Icons.Filled.VolumeUp
                    }
                    Icon(
                        icon,
                        contentDescription = "Volume",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp),
                    )
                    HudValue("Volume", "${(hud.value * 100).roundToInt()}%", hud.value)
                }

                is PlayerHud.Seek -> {
                    Icon(
                        Icons.Filled.Forward10,
                        contentDescription = "Seek",
                        tint = AccentVioletLight,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        "${FormatUtils.formatMillis(hud.positionMs)} / " +
                            FormatUtils.formatMillis(hud.durationMs),
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                is PlayerHud.Label -> {
                    hud.icon?.let {
                        Icon(it, contentDescription = null, tint = AccentVioletLight, modifier = Modifier.size(22.dp))
                    }
                    Text(
                        hud.text,
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun HudValue(label: String, percent: String, fraction: Float) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                color = Color.White.copy(alpha = 0.85f),
                style = MaterialTheme.typography.labelMedium,
            )
            Text(
                percent,
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .width(120.dp)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp)),
            color = AccentViolet,
            trackColor = Color.White.copy(alpha = 0.2f),
        )
    }
}

private const val CAST_ROUTE_TYPES = MediaRouter.ROUTE_TYPE_LIVE_AUDIO or
    MediaRouter.ROUTE_TYPE_LIVE_VIDEO or MediaRouter.ROUTE_TYPE_USER
