package com.everythingmedia.app.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.ScreenLockLandscape
import androidx.compose.material.icons.filled.ScreenLockPortrait
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.everythingmedia.app.data.preferences.OrientationMode
import com.everythingmedia.app.domain.model.Episode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Aspect handling modes cycled from the deck. Fit/Fill/Stretch map to Media3 resize modes. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
enum class AspectMode(val label: String) {
    FIT("Fit"),
    FILL_CROP("Fill (Crop)"),
    STRETCH("Stretch"),
    RATIO_16_9("16:9"),
    RATIO_4_3("4:3");

    fun next(): AspectMode = entries[(ordinal + 1) % entries.size]

    fun resizeMode(): Int = when (this) {
        FIT, RATIO_16_9, RATIO_4_3 -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        FILL_CROP -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
    }

    /** Fixed container ratio for the override modes; null means fill the screen. */
    fun containerRatio(): Float? = when (this) {
        RATIO_16_9 -> 16f / 9f
        RATIO_4_3 -> 4f / 3f
        else -> null
    }
}

/** Compact translucent HUD pill shown during vertical gestures, scrubbing and quick actions. */
sealed class PlayerHud {
    data class Brightness(val value: Float) : PlayerHud()
    data class Volume(val value: Float) : PlayerHud()
    data class Seek(val positionMs: Long, val durationMs: Long) : PlayerHud()
    data class Label(val text: String, val icon: ImageVector? = null) : PlayerHud()
}

/** One embedded / addon audio track from the current media. */
data class AudioTrackInfo(
    val audioGroupIndex: Int,
    val trackIndex: Int,
    val label: String?,
    val language: String?,
    val channels: Int,
    val selected: Boolean,
    val supported: Boolean,
    val selectionFlags: Int = 0,
    val roleFlags: Int = 0,
)

/** One text track (embedded, addon or sideloaded subtitle) from the current media. */
data class TextTrackInfo(
    val textGroupIndex: Int,
    val trackIndex: Int,
    val label: String?,
    val language: String?,
    val selected: Boolean,
    val supported: Boolean,
    val selectionFlags: Int = 0,
    val roleFlags: Int = 0,
)

private enum class DragMode { NONE, BRIGHTNESS, VOLUME, SEEK }

/** Mutable refs captured by the long-lived gesture handler. */
private class GestureTracker {
    var lastTapUpTime = 0L
    var pendingToggle: Job? = null
    var lastSeekApply = 0L
    var hudHideJob: Job? = null
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun PlayerScreen(
    payload: PlayerPayload,
    onBack: () -> Unit,
    initialPositionMs: Long? = null,
    onSwitchPayload: (PlayerPayload, Long?) -> Unit = { _, _ -> },
    viewModel: PlayerViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val activity = remember(context) { context.findActivity() }
    val scope = rememberCoroutineScope()
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    val gestureTracker = remember { GestureTracker() }
    val savedOrientation by viewModel.videoOrientation.collectAsStateWithLifecycle()

    // When a handoff preserving position is requested (same episode, new quality) this is the
    // exact position to start from; otherwise stored resume progress is used for the episode.
    val explicitStart = initialPositionMs != null
    var lastPosition by rememberSaveable(payload.url) {
        mutableLongStateOf(initialPositionMs?.coerceAtLeast(0L) ?: 0L)
    }
    var isPlaying by remember(payload.url) { mutableStateOf(false) }
    var playbackError by remember(payload.url) { mutableStateOf<String?>(null) }
    // Position and HUD are read only inside dedicated child composables (seek bar section and
    // HUD overlay) so 4 Hz ticker updates / drag gestures never recompose the whole player.
    val positionState = remember(payload.url) { mutableLongStateOf(0L) }
    var durationMs by remember(payload.url) { mutableLongStateOf(C.TIME_UNSET) }
    var videoSize by remember(payload.url) { mutableStateOf<VideoSize?>(null) }
    var audioTracks by remember(payload.url) { mutableStateOf<List<AudioTrackInfo>>(emptyList()) }
    var textTracks by remember(payload.url) { mutableStateOf<List<TextTrackInfo>>(emptyList()) }

    // Presentation preferences survive in-player episode/quality handoffs.
    var aspectMode by remember { mutableStateOf(AspectMode.FIT) }
    var playbackSpeed by remember { mutableStateOf(1f) }
    var subtitleDelayMs by remember(payload.url) { mutableLongStateOf(0L) }
    var activeSubtitleUrl by remember(payload.url) { mutableStateOf<String?>(null) }
    var baseSubtitleUrl by remember(payload.url) { mutableStateOf<String?>(null) }
    var activeSubtitleLanguage by remember(payload.url) { mutableStateOf<String?>(null) }
    var activeSubtitleLabel by remember(payload.url) { mutableStateOf<String?>(null) }

    var showControls by remember { mutableStateOf(true) }
    var showSubtitles by remember { mutableStateOf(false) }
    var showAudioTracks by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }
    var showEpisodes by remember { mutableStateOf(false) }
    val hudState: MutableState<PlayerHud?> = remember { mutableStateOf(null) }
    var interactionTick by remember { mutableLongStateOf(0L) }

    // Episodes drawer + in-player quality picker state.
    var episodes by remember(payload.mediaId, payload.mediaType) { mutableStateOf<List<Episode>>(emptyList()) }
    var episodesLoading by remember(payload.mediaId, payload.mediaType) { mutableStateOf(false) }
    var episodesError by remember(payload.mediaId, payload.mediaType) { mutableStateOf<String?>(null) }
    var episodesRequestTick by remember(payload.mediaId, payload.mediaType) { mutableIntStateOf(0) }
    var qualityTarget by remember { mutableStateOf<Episode?>(null) }
    var qualityState by remember { mutableStateOf<QualityPickerState>(QualityPickerState.Idle) }
    var qualityRequestTick by remember { mutableIntStateOf(0) }

    // Building the playback key walks headers/subtitles, so keep it stable across recompositions.
    val playerKey = remember(payload) { payload.playbackKey() }
    val retainedPlayer = remember(playerKey) {
        viewModel.retainOrCreatePlayer(playerKey) {
            val headers = HashMap(payload.headers)
            val httpFactory = DefaultHttpDataSource.Factory()
                .setDefaultRequestProperties(headers)
                .setUserAgent(USER_AGENT)
                .setConnectTimeoutMs(15_000)
                .setReadTimeoutMs(30_000)
                .setAllowCrossProtocolRedirects(true)
            val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)
            val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)

            // Tuned load control: start sooner (1.5 s buffer) while retaining a deep 50 s buffer
            // for seeking/rebuffering; time is prioritized over byte size caps for variable
            // bitrate HLS/DASH streams.
            val loadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs = */ 15_000,
                    /* maxBufferMs = */ 50_000,
                    /* bufferForPlaybackMs = */ 1_500,
                    /* bufferForPlaybackAfterRebufferMs = */ 3_000,
                )
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
            val renderersFactory = DefaultRenderersFactory(context)
                .setEnableDecoderFallback(true)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)

            val initialSubtitles = payload.subtitles.mapNotNull { sub ->
                buildSubtitleConfig(
                    context = context,
                    url = sub.url,
                    language = sub.lang,
                    label = sub.label ?: TrackSelectionDefaults.languageDisplayName(sub.lang),
                    mimeType = sub.mimeType,
                    select = false,
                )
            }
            ExoPlayer.Builder(context)
                .setMediaSourceFactory(mediaSourceFactory)
                .setLoadControl(loadControl)
                .setRenderersFactory(renderersFactory)
                .setHandleAudioBecomingNoisy(true)
                .build()
                .apply {
                    // Seed language preferences before the first track selection so the initial
                    // audio/subtitle pick is close to the target before fine-grained overrides.
                    val prefs = TrackSelectionDefaults.preferencesFor(payload.mediaType, payload.genres)
                    trackSelectionParameters = trackSelectionParameters.buildUpon()
                        .setPreferredAudioLanguages(*prefs.audioLanguages.toTypedArray())
                        .setPreferredTextLanguages(*prefs.textLanguages.toTypedArray())
                        .build()
                    setMediaItem(buildMediaItem(payload.url, initialSubtitles))
                    val startAt = lastPosition
                    if (startAt > 0L) seekTo(startAt)
                    prepare()
                    setPlaybackSpeed(playbackSpeed)
                    playWhenReady = true
                }
        }
    }
    val exoPlayer = retainedPlayer.player
    val reusedPlayer = retainedPlayer.reused

    fun saveProgress(positionMs: Long = exoPlayer.currentPosition) {
        val duration = exoPlayer.duration
        if (duration != C.TIME_UNSET && duration > 0L) {
            viewModel.saveProgress(payload, positionMs, duration)
        }
    }

    fun loadSubtitleIntoPlayer(
        url: String,
        language: String?,
        label: String? = null,
        rememberAsBase: Boolean,
    ) {
        val config = buildSubtitleConfig(
            context = context,
            url = url,
            language = language,
            label = label,
            select = true,
        ) ?: return
        // Attaching/replacing a subtitle is an explicit user action: keep the automatic text
        // default from switching back to an English candidate on the next onTracksChanged.
        viewModel.markTextTrackManual(playerKey)
        val position = exoPlayer.currentPosition.coerceAtLeast(0L)
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .build()
        exoPlayer.setMediaItem(buildMediaItem(payload.url, listOf(config)), position)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
        activeSubtitleUrl = url
        activeSubtitleLanguage = language
        activeSubtitleLabel = label
        if (rememberAsBase) baseSubtitleUrl = url
    }

    /**
     * Applies the centralized language defaults (English audio/subtitles; Japanese audio for
     * anime) using explicit track overrides when a matching track exists and language
     * preferences/fallback otherwise. Manual user overrides and already-applied defaults are
     * skipped so the resulting onTracksChanged callback never loops.
     */
    fun applyAutomaticTracks(tracks: Tracks, audio: List<AudioTrackInfo>, text: List<TextTrackInfo>) {
        val session = viewModel.trackSession(playerKey)
        val plan = TrackSelectionDefaults.selectDefaultTracks(
            mediaType = payload.mediaType,
            genres = payload.genres,
            audioTracks = audio.map { it.toCandidate() },
            textTracks = text.map { it.toCandidate() },
        )
        if (!session.audioManual) {
            val desired = plan.audioTrack
            val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
            if (desired != null) {
                val group = groups.getOrNull(desired.groupIndex)
                val alreadySelected = audio.any {
                    it.audioGroupIndex == desired.groupIndex &&
                        it.trackIndex == desired.trackIndex &&
                        it.selected
                }
                if (group != null && !alreadySelected) {
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .setPreferredAudioLanguages(*plan.preferences.audioLanguages.toTypedArray())
                        .setOverrideForType(
                            TrackSelectionOverride(group.mediaTrackGroup, desired.trackIndex),
                        )
                        .build()
                }
                session.audioFallbackApplied = false
            } else if (audio.isNotEmpty() && !session.audioFallbackApplied) {
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                    .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                    .setPreferredAudioLanguages(*plan.preferences.audioLanguages.toTypedArray())
                    .build()
                session.audioFallbackApplied = true
            }
        }
        if (!session.textManual) {
            val desired = plan.textTrack
            val groups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
            if (desired != null) {
                val group = groups.getOrNull(desired.groupIndex)
                val alreadySelected = text.any {
                    it.textGroupIndex == desired.groupIndex &&
                        it.trackIndex == desired.trackIndex &&
                        it.selected
                }
                if (group != null && !alreadySelected) {
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                        .setPreferredTextLanguages(*plan.preferences.textLanguages.toTypedArray())
                        .setOverrideForType(
                            TrackSelectionOverride(group.mediaTrackGroup, desired.trackIndex),
                        )
                        .build()
                }
                session.textFallbackApplied = false
            } else if (text.isNotEmpty() && !session.textFallbackApplied) {
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                    .buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setPreferredTextLanguages(*plan.preferences.textLanguages.toTypedArray())
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, plan.textShouldBeDisabled)
                    .build()
                session.textFallbackApplied = true
            }
        }
    }

    fun showHudTemporarily(showMs: Long = 600L) {
        gestureTracker.hudHideJob?.cancel()
        gestureTracker.hudHideJob = scope.launch {
            delay(showMs)
            hudState.value = null
        }
    }

    fun currentBrightness(): Float {
        val window = activity?.window ?: return 0.5f
        val current = window.attributes.screenBrightness
        return if (current in 0f..1f) {
            current
        } else {
            try {
                Settings.System.getInt(
                    context.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS,
                ) / 255f
            } catch (_: Exception) {
                0.5f
            }
        }
    }

    fun applyBrightness(value: Float) {
        activity?.window?.let { window ->
            window.attributes = window.attributes.apply { screenBrightness = value }
        }
    }

    fun currentVolumeIndex(): Int = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)

    fun applyVolumeIndex(index: Int) {
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
    }

    // ---------------------------------------------------------------------------------------
    // Resume stored progress
    // ---------------------------------------------------------------------------------------
    LaunchedEffect(exoPlayer, payload.mediaId, payload.episodeId, reusedPlayer) {
        // Resume from stored progress for a newly started episode/stream. Skipped when the
        // player was retained across recreation or the handoff supplied an explicit position
        // (same-episode quality switches keep the exact playback position).
        if (!reusedPlayer && !explicitStart && lastPosition <= 0L && exoPlayer.currentPosition < 1_500L) {
            val saved = viewModel.resumePositionMs(payload.mediaId, payload.episodeId)
            if (saved > 0L) {
                exoPlayer.seekTo(saved)
                lastPosition = saved
                positionState.longValue = saved
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Player listener: state, duration, video size (with pixel aspect ratio), tracks, errors
    // ---------------------------------------------------------------------------------------
    DisposableEffect(exoPlayer, payload.url) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (!playing) saveProgress()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        val duration = exoPlayer.duration
                        if (duration != C.TIME_UNSET && duration > 0L) durationMs = duration
                    }
                    Player.STATE_ENDED -> {
                        showControls = true
                        val duration = exoPlayer.duration
                        if (duration != C.TIME_UNSET && duration > 0L) {
                            viewModel.saveProgress(payload, duration, duration)
                        }
                    }
                }
            }

            /**
             * Media3's AspectRatioFrameLayout already multiplies width by pixelWidthHeightRatio
             * for FIT/ZOOM, so anamorphic encodes are never squished. We keep the raw size so
             * the UI can react to rotation / dimension changes if needed.
             */
            override fun onVideoSizeChanged(size: VideoSize) {
                videoSize = size
            }

            override fun onTracksChanged(tracks: Tracks) {
                val audio = readAudioTracks(tracks)
                val text = readTextTracks(tracks)
                audioTracks = audio
                textTracks = text
                applyAutomaticTracks(tracks, audio, text)
            }

            override fun onPlayerError(error: PlaybackException) {
                playbackError = error.localizedMessage ?: "Playback error"
            }
        }
        // Re-sync UI state when a retained player is attached after activity recreation.
        isPlaying = exoPlayer.isPlaying
        playbackError = exoPlayer.playerError?.localizedMessage
        positionState.longValue = exoPlayer.currentPosition.coerceAtLeast(0L)
        val currentDuration = exoPlayer.duration
        if (currentDuration != C.TIME_UNSET && currentDuration > 0L) durationMs = currentDuration
        val currentSize = exoPlayer.videoSize
        if (currentSize.width > 0 && currentSize.height > 0) videoSize = currentSize
        val initialAudio = readAudioTracks(exoPlayer.currentTracks)
        val initialText = readTextTracks(exoPlayer.currentTracks)
        audioTracks = initialAudio
        textTracks = initialText
        applyAutomaticTracks(exoPlayer.currentTracks, initialAudio, initialText)
        if (reusedPlayer) playbackSpeed = exoPlayer.playbackParameters.speed
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            // Only persist progress while this player is still the active one. On a payload
            // handoff the ViewModel has already released it and persisted the exact position in
            // selectQuality(), so saving here would overwrite that with a released player's 0.
            if (viewModel.isCurrentPlayer(exoPlayer)) {
                val position = runCatching { exoPlayer.currentPosition }.getOrDefault(0L).coerceAtLeast(0L)
                lastPosition = position
                saveProgress(position)
            }
            // Player lifetime is owned by PlayerViewModel (released in onCleared or when a new
            // payload replaces it) so it survives activity recreation.
        }
    }

    // Persist progress when the app goes to the background while the player is still alive.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, exoPlayer, payload.url) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP && viewModel.isCurrentPlayer(exoPlayer)) {
                saveProgress()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // ---------------------------------------------------------------------------------------
    // Position ticker for the seek bar
    // ---------------------------------------------------------------------------------------
    LaunchedEffect(exoPlayer, isPlaying) {
        while (true) {
            if (isPlaying) {
                positionState.longValue = exoPlayer.currentPosition.coerceAtLeast(0L)
            }
            delay(250)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Edge-to-edge fullscreen: hidden system bars, transient swipe reveal, short-edge cutouts
    // ---------------------------------------------------------------------------------------
    DisposableEffect(activity) {
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        window?.let { WindowCompat.setDecorFitsSystemWindows(it, false) }
        controller?.apply {
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        val originalCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window?.attributes?.layoutInDisplayCutoutMode
        } else {
            null
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window?.let {
                it.attributes = it.attributes.apply {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window?.let {
                    it.attributes = it.attributes.apply {
                        layoutInDisplayCutoutMode = originalCutoutMode
                            ?: WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                    }
                }
            }
            window?.let {
                it.attributes = it.attributes.apply {
                    // Release the temporary window brightness override applied by gestures.
                    screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
            }
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // ---------------------------------------------------------------------------------------
    // Persistent orientation lock, applied on entry, on every change and from the deck toggle
    // ---------------------------------------------------------------------------------------
    LaunchedEffect(savedOrientation) {
        activity?.requestedOrientation = savedOrientation.toActivityOrientation()
    }

    // ---------------------------------------------------------------------------------------
    // Controls auto-hide after 4s of inactivity while playing (paused while overlays are open)
    // ---------------------------------------------------------------------------------------
    val overlayOpen = showSubtitles || showAudioTracks || showSpeed || showEpisodes
    LaunchedEffect(showControls, isPlaying, interactionTick, overlayOpen) {
        if (showControls && isPlaying && !overlayOpen) {
            delay(4000)
            showControls = false
        }
    }

    // ---------------------------------------------------------------------------------------
    // Actions wired to the deck
    // ---------------------------------------------------------------------------------------
    fun bumpInteraction() {
        interactionTick++
    }

    fun togglePlay() {
        bumpInteraction()
        if (exoPlayer.isPlaying) {
            exoPlayer.pause()
        } else {
            if (exoPlayer.playbackState == Player.STATE_ENDED) exoPlayer.seekTo(0L)
            playbackError = null
            exoPlayer.playWhenReady = true
            exoPlayer.play()
        }
    }

    fun seekBy(deltaMs: Long) {
        bumpInteraction()
        val duration = exoPlayer.duration
        val current = exoPlayer.currentPosition.coerceAtLeast(0L)
        val target = when {
            deltaMs < 0L -> (current + deltaMs).coerceAtLeast(0L)
            duration != C.TIME_UNSET && duration > 0L -> (current + deltaMs).coerceAtMost(duration)
            else -> current + deltaMs
        }
        exoPlayer.seekTo(target)
        positionState.longValue = target
    }

    fun cycleAspect() {
        bumpInteraction()
        aspectMode = aspectMode.next()
        hudState.value = PlayerHud.Label("Aspect · ${aspectMode.label}", Icons.Filled.AspectRatio)
        showHudTemporarily(900)
    }

    fun setSpeed(speed: Float) {
        bumpInteraction()
        playbackSpeed = speed
        exoPlayer.setPlaybackSpeed(speed)
        showSpeed = false
        hudState.value = PlayerHud.Label("${speed}x speed", Icons.Filled.Speed)
        showHudTemporarily(900)
    }

    fun selectAudioTrack(info: AudioTrackInfo) {
        bumpInteraction()
        viewModel.markAudioTrackManual(playerKey)
        val groups = exoPlayer.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        val group = groups.getOrNull(info.audioGroupIndex) ?: return
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .setOverrideForType(
                TrackSelectionOverride(group.mediaTrackGroup, info.trackIndex),
            )
            .build()
        showAudioTracks = false
    }

    fun disableAudioTrack() {
        bumpInteraction()
        viewModel.markAudioTrackManual(playerKey)
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .build()
        showAudioTracks = false
    }

    fun clearSideloadedSubtitleState() {
        subtitleDelayMs = 0L
        activeSubtitleUrl = null
        baseSubtitleUrl = null
        activeSubtitleLanguage = null
        activeSubtitleLabel = null
    }

    fun selectTextTrack(info: TextTrackInfo) {
        bumpInteraction()
        viewModel.markTextTrackManual(playerKey)
        val groups = exoPlayer.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        val group = groups.getOrNull(info.textGroupIndex) ?: return
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setOverrideForType(
                TrackSelectionOverride(group.mediaTrackGroup, info.trackIndex),
            )
            .build()
        clearSideloadedSubtitleState()
        showSubtitles = false
    }

    fun disableTextTracks() {
        bumpInteraction()
        viewModel.markTextTrackManual(playerKey)
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        clearSideloadedSubtitleState()
        showSubtitles = false
    }

    fun applySubtitleDelay(delayMs: Long) {
        bumpInteraction()
        val base = baseSubtitleUrl ?: return
        if (delayMs == 0L) {
            subtitleDelayMs = 0L
            loadSubtitleIntoPlayer(
                url = base,
                language = activeSubtitleLanguage,
                label = activeSubtitleLabel,
                rememberAsBase = true,
            )
            return
        }
        scope.launch {
            val shifted = viewModel.shiftSubtitleUrl(base, delayMs)
            if (shifted == null) {
                subtitleDelayMs = 0L
                hudState.value = PlayerHud.Label(
                    "Subtitle delay not supported for this format",
                    Icons.Filled.ClosedCaption,
                )
                showHudTemporarily(1_600)
            } else {
                subtitleDelayMs = delayMs
                loadSubtitleIntoPlayer(
                    url = shifted,
                    language = activeSubtitleLanguage,
                    label = activeSubtitleLabel,
                    rememberAsBase = false,
                )
            }
        }
    }

    fun launchExternalPlayer() {
        bumpInteraction()
        ExternalPlayer.launch(
            context = context,
            url = payload.url,
            title = payload.title,
            headers = payload.headers,
        )
    }

    fun launchExternalDownload() {
        bumpInteraction()
        ExternalPlayer.downloadExternal(
            context = context,
            url = payload.url,
            title = payload.title,
            headers = payload.headers,
        )
    }

    // ---------------------------------------------------------------------------------------
    // Episodes drawer + quality picker actions
    // ---------------------------------------------------------------------------------------
    fun closeEpisodesDrawer() {
        showEpisodes = false
        scope.launch {
            // Keep the current step rendered while the slide-out animation runs.
            delay(300)
            if (!showEpisodes) {
                qualityTarget = null
                qualityState = QualityPickerState.Idle
            }
        }
    }

    fun toggleOrientationLock() {
        bumpInteraction()
        val next = if (savedOrientation == OrientationMode.AUTO) {
            if (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                OrientationMode.LANDSCAPE
            } else {
                OrientationMode.PORTRAIT
            }
        } else {
            OrientationMode.AUTO
        }
        viewModel.setVideoOrientation(next)
        // Apply immediately; the DataStore flow update is reflected on the next frame too.
        activity?.requestedOrientation = next.toActivityOrientation()
        val icon = when (next) {
            OrientationMode.AUTO -> Icons.Filled.ScreenRotation
            OrientationMode.LANDSCAPE -> Icons.Filled.ScreenLockLandscape
            OrientationMode.PORTRAIT -> Icons.Filled.ScreenLockPortrait
        }
        hudState.value = PlayerHud.Label(
            when (next) {
                OrientationMode.AUTO -> "Orientation unlocked \u00b7 Auto rotate"
                OrientationMode.LANDSCAPE -> "Orientation locked \u00b7 Landscape"
                OrientationMode.PORTRAIT -> "Orientation locked \u00b7 Portrait"
            },
            icon,
        )
        showHudTemporarily(1_300)
    }

    fun selectQuality(episode: Episode, option: StreamQualityOption) {
        val stream = option.stream
        val newUrl = stream.url
        if (newUrl.isNullOrBlank()) return
        val sameEpisode = episode.id == payload.episodeId
        if (sameEpisode && newUrl == payload.url) {
            closeEpisodesDrawer()
            hudState.value = PlayerHud.Label("Already playing this source", Icons.Filled.HighQuality)
            showHudTemporarily(1_200)
            return
        }
        val currentPosition = runCatching { exoPlayer.currentPosition }.getOrDefault(0L).coerceAtLeast(0L)
        // Persist the outgoing stream's position before the ViewModel replaces the player.
        saveProgress(currentPosition)
        lastPosition = currentPosition
        val nextPayload = payload.forEpisode(episode, stream)
        val keepPosition = if (sameEpisode) currentPosition else null
        bumpInteraction()
        closeEpisodesDrawer()
        playbackError = null
        onSwitchPayload(nextPayload, keepPosition)
        val episodeCode = episode.episode?.let { "E${it.toString().padStart(2, '0')}" }
        hudState.value = PlayerHud.Label(
            listOfNotNull(option.label, episodeCode).joinToString(" \u00b7 "),
            Icons.Filled.HighQuality,
        )
        showHudTemporarily(1_400)
    }

    LaunchedEffect(showEpisodes, episodesRequestTick) {
        if (!showEpisodes) return@LaunchedEffect
        if (episodes.isNotEmpty() || episodesLoading) return@LaunchedEffect
        episodesLoading = true
        episodesError = null
        try {
            val result = viewModel.loadEpisodes(payload.mediaId, payload.mediaType, payload.providerId)
            result
                .onSuccess { list ->
                    episodes = list
                    episodesError = null
                }
                .onFailure { error ->
                    episodesError = error.message ?: "Failed to load episodes"
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            episodesError = e.message ?: "Failed to load episodes"
        } finally {
            episodesLoading = false
        }
    }

    LaunchedEffect(showEpisodes, qualityTarget, qualityRequestTick) {
        val target = qualityTarget
        if (!showEpisodes || target == null) return@LaunchedEffect
        qualityState = QualityPickerState.Loading
        try {
            val result = viewModel.loadEpisodeQualities(
                episode = target,
                mediaId = payload.mediaId,
                mediaType = payload.mediaType,
                providerId = payload.providerId,
            )
            qualityState = result.fold(
                onSuccess = { QualityPickerState.Ready(it) },
                onFailure = { QualityPickerState.Error(it.message ?: "Couldn't load sources for this episode") },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            qualityState = QualityPickerState.Error(e.message ?: "Couldn't load sources for this episode")
        }
    }

    // ---------------------------------------------------------------------------------------
    // Screen
    // ---------------------------------------------------------------------------------------
    val baseEpisodeLabel = if (payload.season != null && payload.episode != null) {
        "S${payload.season.toString().padStart(2, '0')}" +
            "E${payload.episode.toString().padStart(2, '0')}"
    } else {
        null
    }
    val episodeLabel = listOfNotNull(
        baseEpisodeLabel,
        payload.episodeTitle?.takeIf { it.isNotBlank() },
    ).joinToString(" \u00b7 ").takeIf { it.isNotBlank() }
    val isSeries = payload.mediaId?.isNotBlank() == true &&
        payload.mediaType?.lowercase() in setOf("series", "anime", "tv")
    val subtitlesActive = textTracks.any { it.selected }
    val audioMultiple = audioTracks.size > 1

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // 1) Video surface. FIT by default; ZOOM/FILL on cycle; fixed-ratio letterbox containers
        //    for the 16:9 / 4:3 overrides (pixelWidthHeightRatio is applied inside PlayerView).
        val playerViewModifier = aspectMode.containerRatio()?.let { ratio ->
            Modifier.align(Alignment.Center).aspectRatio(ratio)
        } ?: Modifier.fillMaxSize()
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    keepScreenOn = true
                    setShutterBackgroundColor(AndroidColor.BLACK)
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                }
            },
            update = { view ->
                // Guard assignments: AndroidView.update runs on every recomposition, and
                // reassigning the same player/resize mode forces PlayerView to rebind.
                if (view.player !== exoPlayer) view.player = exoPlayer
                val resizeMode = aspectMode.resizeMode()
                if (view.resizeMode != resizeMode) view.resizeMode = resizeMode
            },
            onRelease = { view ->
                view.player = null
            },
            modifier = playerViewModifier,
        )

        // 2) Gesture layer: taps (toggle deck), double-taps (seek), horizontal scrubs and
        //    left/right vertical drags for brightness / volume.
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(exoPlayer, showEpisodes) {
                    // While the episodes drawer is open it owns all touch input.
                    if (showEpisodes) return@pointerInput
                    val touchSlop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        // A control (button/slider) consumed the down; do not treat as a video tap.
                        if (down.isConsumed) return@awaitEachGesture

                        var mode = DragMode.NONE
                        var baseBrightness = 0f
                        var baseVolumeIndex = 0
                        val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        val minVolume = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC)
                        } else {
                            0
                        }
                        var totalDx = 0f
                        var totalDy = 0f
                        val scrubBaseMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                        var up = false

                        while (!up) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.changedToUpIgnoreConsumed()) {
                                up = true
                                break
                            }
                            // Another component (e.g. the seek bar) took ownership mid-gesture.
                            if (change.isConsumed && mode == DragMode.NONE) break

                            totalDx += change.positionChange().x
                            totalDy += change.positionChange().y

                            when (mode) {
                                DragMode.NONE -> {
                                    if (max(abs(totalDx), abs(totalDy)) > touchSlop) {
                                        mode = if (abs(totalDy) > abs(totalDx)) {
                                            if (down.position.x < size.width / 2f) {
                                                baseBrightness = currentBrightness()
                                                DragMode.BRIGHTNESS
                                            } else {
                                                baseVolumeIndex = currentVolumeIndex()
                                                DragMode.VOLUME
                                            }
                                        } else {
                                            DragMode.SEEK
                                        }
                                    }
                                }

                                DragMode.BRIGHTNESS -> {
                                    val target = (baseBrightness - totalDy / size.height)
                                        .coerceIn(0.05f, 1f)
                                    applyBrightness(target)
                                    hudState.value = PlayerHud.Brightness(target)
                                }

                                DragMode.VOLUME -> {
                                    val span = (maxVolume - minVolume).coerceAtLeast(1)
                                    val target = (baseVolumeIndex - totalDy / size.height * span)
                                        .roundToInt()
                                        .coerceIn(minVolume, maxVolume)
                                    applyVolumeIndex(target)
                                    hudState.value = PlayerHud.Volume(
                                        (target - minVolume).toFloat() / span,
                                    )
                                }

                                DragMode.SEEK -> {
                                    val duration = exoPlayer.duration
                                    if (duration != C.TIME_UNSET && duration > 0L) {
                                        val target = (scrubBaseMs + totalDx / size.width * duration)
                                            .toLong()
                                            .coerceIn(0L, duration)
                                        hudState.value = PlayerHud.Seek(target, duration)
                                        val now = SystemClock.elapsedRealtime()
                                        if (now - gestureTracker.lastSeekApply > 200L) {
                                            gestureTracker.lastSeekApply = now
                                            exoPlayer.seekTo(target)
                                        }
                                        positionState.longValue = target
                                    }
                                }
                            }
                            change.consume()
                        }

                        when {
                            !up -> Unit // Cancelled mid-gesture.
                            mode == DragMode.NONE -> {
                                val now = SystemClock.uptimeMillis()
                                if (now - gestureTracker.lastTapUpTime < 300L) {
                                    // Double tap: cancel the pending toggle and seek ±10s.
                                    gestureTracker.pendingToggle?.cancel()
                                    gestureTracker.lastTapUpTime = 0L
                                    val duration = exoPlayer.duration
                                    val current = exoPlayer.currentPosition.coerceAtLeast(0L)
                                    val isLeft = down.position.x < size.width / 2f
                                    val target = if (isLeft) {
                                        (current - 10_000L).coerceAtLeast(0L)
                                    } else {
                                        if (duration != C.TIME_UNSET && duration > 0L) {
                                            (current + 10_000L).coerceAtMost(duration)
                                        } else {
                                            current + 10_000L
                                        }
                                    }
                                    exoPlayer.seekTo(target)
                                    positionState.longValue = target
                                    hudState.value = PlayerHud.Label(
                                        text = if (isLeft) "−10 s" else "+10 s",
                                        icon = if (isLeft) Icons.Filled.Replay10
                                        else Icons.Filled.Forward10,
                                    )
                                    showHudTemporarily()
                                } else {
                                    // Single tap: toggle the deck after the double-tap window.
                                    gestureTracker.lastTapUpTime = now
                                    gestureTracker.pendingToggle?.cancel()
                                    gestureTracker.pendingToggle = scope.launch {
                                        delay(300L)
                                        showControls = !showControls
                                    }
                                }
                            }

                            mode == DragMode.SEEK -> {
                                showHudTemporarily()
                                saveProgress(exoPlayer.currentPosition)
                            }

                            else -> showHudTemporarily(450L)
                        }
                    }
                }
        )

        // 3) Error state with retry.
        playbackError?.let { message ->
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
            ) {
                Text(message, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                Button(onClick = {
                    playbackError = null
                    exoPlayer.prepare()
                    exoPlayer.playWhenReady = true
                }) { Text("Retry") }
            }
        }

        // 4) Stremio Origin style control deck (auto-hides).
        AnimatedVisibility(
            visible = showControls,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Box(Modifier.fillMaxSize()) {
                PlayerTopBar(
                    title = payload.title,
                    episodeLabel = episodeLabel,
                    onBack = {
                        runCatching { saveProgress() }
                        onBack()
                    },
                    onSubtitles = {
                        bumpInteraction()
                        showSubtitles = true
                    },
                    onAudio = {
                        bumpInteraction()
                        showAudioTracks = true
                    },
                    onAspect = ::cycleAspect,
                    onSpeed = {
                        bumpInteraction()
                        showSpeed = true
                    },
                    onExternalPlayer = ::launchExternalPlayer,
                    onExternalDownload = ::launchExternalDownload,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
                PlayerCenterControls(
                    isPlaying = isPlaying,
                    onReplay = { seekBy(-10_000L) },
                    onForward = { seekBy(10_000L) },
                    onTogglePlay = ::togglePlay,
                    modifier = Modifier.align(Alignment.Center),
                )
                PlayerBottomControls(
                    positionMs = { positionState.longValue },
                    durationMs = durationMs,
                    isPlaying = isPlaying,
                    isSeries = isSeries,
                    aspectMode = aspectMode,
                    playbackSpeed = playbackSpeed,
                    orientationMode = savedOrientation,
                    subtitlesActive = subtitlesActive,
                    onScrub = { target ->
                        exoPlayer.seekTo(target)
                        positionState.longValue = target
                        bumpInteraction()
                    },
                    onTogglePlay = ::togglePlay,
                    onSubtitles = {
                        bumpInteraction()
                        showSubtitles = true
                    },
                    onAudio = {
                        bumpInteraction()
                        showAudioTracks = true
                    },
                    onAspect = ::cycleAspect,
                    onExternalPlayer = ::launchExternalPlayer,
                    onExternalDownload = ::launchExternalDownload,
                    onSpeed = {
                        bumpInteraction()
                        showSpeed = true
                    },
                    onEpisodes = {
                        bumpInteraction()
                        qualityTarget = null
                        qualityState = QualityPickerState.Idle
                        showEpisodes = true
                    },
                    onToggleOrientationLock = ::toggleOrientationLock,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }

        // 5) Gesture feedback HUD.
        PlayerHudOverlay(
            hudState = hudState,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(top = 96.dp),
        )

        // 6) Sheets.
        if (showSubtitles) {
            SubtitlePickerSheet(
                imdbId = payload.imdbId,
                season = payload.season,
                episode = payload.episode,
                viewModel = viewModel,
                textTracks = textTracks,
                delayMs = subtitleDelayMs,
                delayEnabled = activeSubtitleUrl != null,
                onDismiss = { showSubtitles = false },
                onAttach = { subtitleUrl, language, label ->
                    subtitleDelayMs = 0L
                    loadSubtitleIntoPlayer(
                        url = subtitleUrl,
                        language = language,
                        label = label,
                        rememberAsBase = true,
                    )
                    showSubtitles = false
                },
                onSelectTextTrack = ::selectTextTrack,
                onDisableTextTracks = ::disableTextTracks,
                onDelayChange = ::applySubtitleDelay,
            )
        }
        if (showAudioTracks) {
            AudioTracksSheet(
                tracks = audioTracks,
                onSelect = ::selectAudioTrack,
                onDisableAudio = ::disableAudioTrack,
                onDismiss = { showAudioTracks = false },
            )
        }
        if (showSpeed) {
            PlaybackSpeedSheet(
                currentSpeed = playbackSpeed,
                onSelect = ::setSpeed,
                onDismiss = { showSpeed = false },
            )
        }
        // 7) Episodes side drawer + in-player quality picker (keeps the video visible).
        EpisodesDrawer(
            visible = showEpisodes && isSeries,
            season = payload.season,
            currentEpisodeId = payload.episodeId,
            episodes = episodes,
            loading = episodesLoading,
            error = episodesError,
            onRetryEpisodes = {
                bumpInteraction()
                episodesError = null
                episodesRequestTick++
            },
            qualityEpisode = qualityTarget,
            qualityState = qualityState,
            currentUrl = payload.url,
            onEpisodeClick = { episode ->
                bumpInteraction()
                // Show the picker immediately in its loading state so stale options never flash.
                qualityState = QualityPickerState.Loading
                qualityTarget = episode
            },
            onQualitySelect = ::selectQuality,
            onQualityBack = {
                bumpInteraction()
                qualityTarget = null
                qualityState = QualityPickerState.Idle
            },
            onQualityRetry = {
                bumpInteraction()
                qualityState = QualityPickerState.Loading
                qualityRequestTick++
            },
            onDismiss = { closeEpisodesDrawer() },
        )
    }
}

private fun OrientationMode.toActivityOrientation(): Int = when (this) {
    OrientationMode.AUTO -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
    OrientationMode.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    OrientationMode.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
}

private fun readAudioTracks(tracks: Tracks): List<AudioTrackInfo> {
    val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
    return audioGroups.mapIndexed { groupIndex, group ->
        (0 until group.length).map { trackIndex ->
            val format = group.getTrackFormat(trackIndex)
            AudioTrackInfo(
                audioGroupIndex = groupIndex,
                trackIndex = trackIndex,
                label = format.label?.takeIf { it.isNotBlank() }?.toString(),
                language = format.language?.takeIf { it.isNotBlank() },
                channels = format.channelCount,
                selected = group.isTrackSelected(trackIndex),
                supported = group.isTrackSupported(trackIndex),
                selectionFlags = format.selectionFlags,
                roleFlags = format.roleFlags,
            )
        }
    }.flatten()
}

private fun readTextTracks(tracks: Tracks): List<TextTrackInfo> {
    val textGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
    return textGroups.mapIndexed { groupIndex, group ->
        (0 until group.length).map { trackIndex ->
            val format = group.getTrackFormat(trackIndex)
            TextTrackInfo(
                textGroupIndex = groupIndex,
                trackIndex = trackIndex,
                label = format.label?.takeIf { it.isNotBlank() }?.toString(),
                language = format.language?.takeIf { it.isNotBlank() },
                selected = group.isTrackSelected(trackIndex),
                supported = group.isTrackSupported(trackIndex),
                selectionFlags = format.selectionFlags,
                roleFlags = format.roleFlags,
            )
        }
    }.flatten()
}

private fun AudioTrackInfo.toCandidate(): TrackCandidate = TrackCandidate(
    groupIndex = audioGroupIndex,
    trackIndex = trackIndex,
    label = label,
    language = language,
    channels = channels,
    selectionFlags = selectionFlags,
    roleFlags = roleFlags,
    selected = selected,
    supported = supported,
)

private fun TextTrackInfo.toCandidate(): TrackCandidate = TrackCandidate(
    groupIndex = textGroupIndex,
    trackIndex = trackIndex,
    label = label,
    language = language,
    selectionFlags = selectionFlags,
    roleFlags = roleFlags,
    selected = selected,
    supported = supported,
)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun buildMediaItem(
    url: String,
    subtitles: List<ExoMediaItem.SubtitleConfiguration>,
): ExoMediaItem {
    val builder = ExoMediaItem.Builder().setUri(url)
    if (subtitles.isNotEmpty()) builder.setSubtitleConfigurations(subtitles)
    return builder.build()
}

private fun buildSubtitleConfig(
    context: Context,
    url: String,
    language: String?,
    label: String? = null,
    mimeType: String? = null,
    select: Boolean = false,
): ExoMediaItem.SubtitleConfiguration? {
    return try {
        val normalizedLanguage = TrackSelectionDefaults.normalizeLanguage(language)
            ?: TrackSelectionDefaults.languageFromLabel(label)
        val resolvedLabel = label?.takeIf { it.isNotBlank() }
            ?: TrackSelectionDefaults.languageDisplayName(normalizedLanguage ?: language)
        val builder = ExoMediaItem.SubtitleConfiguration.Builder(Uri.parse(url))
            .setId(url)
            .setMimeType(mimeType?.takeIf { it.isNotBlank() } ?: resolveSubtitleMime(context, url))
            .setLanguage(normalizedLanguage ?: language?.takeIf { it.isNotBlank() && !it.equals("und", true) } ?: "und")
        if (resolvedLabel != null) builder.setLabel(resolvedLabel)
        if (select) builder.setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
        builder.build()
    } catch (_: Exception) {
        null
    }
}

/** Caches resolved subtitle MIME types so rebuilds/delay shifts don't re-query ContentResolver. */
private val subtitleMimeCache = java.util.concurrent.ConcurrentHashMap<String, String>()

private fun resolveSubtitleMime(context: Context, url: String): String {
    subtitleMimeCache[url]?.let { return it }
    val uri = Uri.parse(url)
    val displayName = if (uri.scheme == "content") {
        queryDisplayName(context, uri)
    } else {
        url.substringBefore('?').substringBefore('#')
    }
    val extension = displayName?.substringAfterLast('.', "")?.lowercase().orEmpty()
    val byExtension = when (extension) {
        "vtt" -> "text/vtt"
        "srt" -> "application/x-subrip"
        "ass", "ssa" -> "text/x-ssa"
        "ttml", "dfxp", "xml" -> "application/ttml+xml"
        "sub" -> "text/x-microdvd"
        "smi", "sami" -> "text/x-sami"
        else -> null
    }
    if (byExtension != null) {
        subtitleMimeCache[url] = byExtension
        return byExtension
    }
    if (uri.scheme == "content") {
        val declared = try {
            context.contentResolver.getType(uri)
        } catch (_: Exception) {
            null
        }
        if (!declared.isNullOrBlank() &&
            declared != "application/octet-stream" &&
            (declared.startsWith("text/") || declared.contains("subrip") ||
                declared.contains("ssa") || declared.contains("ttml"))
        ) {
            subtitleMimeCache[url] = declared
            return declared
        }
    }
    subtitleMimeCache[url] = "application/x-subrip"
    return "application/x-subrip"
}

private fun queryDisplayName(context: Context, uri: Uri): String? {
    return try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    } catch (_: Exception) {
        null
    }
}

private const val USER_AGENT = "EverythingMedia/1.0 (Android)"
