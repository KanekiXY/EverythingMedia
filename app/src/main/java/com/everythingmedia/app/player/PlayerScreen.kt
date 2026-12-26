package com.everythingmedia.app.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.ScreenLockLandscape
import androidx.compose.material.icons.filled.ScreenLockPortrait
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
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
import com.everythingmedia.app.domain.model.EpisodeOrdering
import com.everythingmedia.app.domain.model.SkipIntroPolicy
import com.everythingmedia.app.domain.model.SkipIntroWindow
import com.everythingmedia.app.ui.theme.AccentVioletLight
import com.everythingmedia.app.util.FormatUtils
import timber.log.Timber
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private const val AUTO_HIDE_DELAY_MS = 4_000L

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
    val skipIntroConfig by viewModel.skipIntroConfig.collectAsStateWithLifecycle()

    // When a handoff preserving position is requested (same episode, new quality) this is the
    // exact position to start from; otherwise stored resume progress is used for the episode.
    val explicitStart = initialPositionMs != null
    var lastPosition by rememberSaveable(payload.url) {
        mutableLongStateOf(initialPositionMs?.coerceAtLeast(0L) ?: 0L)
    }
    var isPlaying by remember(payload.url) { mutableStateOf(false) }
    var playbackError by remember(payload.url) { mutableStateOf<String?>(null) }
    // Position and HUD are read only inside dedicated child composables (seek bar section,
    // HUD overlay, Skip Intro pill) / derived state so 4 Hz ticker updates never recompose the
    // whole player.
    val positionState = remember(payload.url) { mutableLongStateOf(0L) }
    var durationMs by remember(payload.url) { mutableLongStateOf(C.TIME_UNSET) }
    var playerState by remember(payload.url) { mutableIntStateOf(Player.STATE_IDLE) }
    var audioTracks by remember(payload.url) { mutableStateOf<List<AudioTrackInfo>>(emptyList()) }
    var textTracks by remember(payload.url) { mutableStateOf<List<TextTrackInfo>>(emptyList()) }

    // Presentation preferences survive in-player episode/quality handoffs.
    var playbackSpeed by remember { mutableStateOf(1f) }
    var subtitleDelayMs by remember(payload.url) { mutableLongStateOf(0L) }
    var activeSubtitleUrl by remember(payload.url) { mutableStateOf<String?>(null) }
    var baseSubtitleUrl by remember(payload.url) { mutableStateOf<String?>(null) }
    var activeSubtitleLanguage by remember(payload.url) { mutableStateOf<String?>(null) }
    var activeSubtitleLabel by remember(payload.url) { mutableStateOf<String?>(null) }

    var controlsState by remember { mutableStateOf(PlayerControlsState()) }
    val showControls = controlsState.showControls
    var showSubtitles by remember { mutableStateOf(false) }
    var showAudioTracks by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }
    var showEpisodes by remember { mutableStateOf(false) }
    var episodesFocusUpNext by remember { mutableStateOf(false) }
    val hudState: MutableState<PlayerHud?> = remember { mutableStateOf(null) }
    // Passed as a State object into ControlsAutoHideEffect so bumps restart the auto-hide timer
    // without recomposing PlayerScreen.
    val interactionTick = remember { mutableLongStateOf(0L) }
    var introSkipped by remember(
        payload.mediaId,
        payload.episodeId,
        payload.season,
        payload.episode,
    ) { mutableStateOf(false) }

    // Episodes drawer + in-player quality picker state.
    var episodes by remember(payload.mediaId, payload.mediaType) { mutableStateOf<List<Episode>>(emptyList()) }
    var episodesLoading by remember(payload.mediaId, payload.mediaType) { mutableStateOf(false) }
    var episodesError by remember(payload.mediaId, payload.mediaType) { mutableStateOf<String?>(null) }
    var episodesRequestTick by remember(payload.mediaId, payload.mediaType) { mutableIntStateOf(0) }
    var qualityTarget by remember { mutableStateOf<Episode?>(null) }
    var qualityState by remember { mutableStateOf<QualityPickerState>(QualityPickerState.Idle) }
    var qualityRequestTick by remember { mutableIntStateOf(0) }
    var upNextStartingId by remember(payload.url) { mutableStateOf<String?>(null) }
    var upNextError by remember(payload.url) { mutableStateOf<String?>(null) }
    var upNextDismissed by remember(
        payload.mediaId,
        payload.episodeId,
        payload.season,
        payload.episode,
    ) { mutableStateOf(false) }

    val isSeries = payload.mediaId?.isNotBlank() == true &&
        SkipIntroPolicy.isSeriesType(payload.mediaType)
    val nextEpisode = remember(episodes, payload.episodeId, payload.season, payload.episode) {
        EpisodeOrdering.nextEpisode(
            videos = episodes,
            currentEpisodeId = payload.episodeId,
            currentSeason = payload.season,
            currentEpisode = payload.episode,
        )
    }
    val introWindow = remember(
        payload.url,
        payload.mediaType,
        payload.introStartMs,
        payload.introEndMs,
        durationMs,
        skipIntroConfig,
    ) {
        SkipIntroPolicy.resolveWindow(
            mediaType = payload.mediaType,
            durationMs = durationMs,
            introStartMs = payload.introStartMs,
            introEndMs = payload.introEndMs,
            config = skipIntroConfig,
        )
    }
    // Derived state flips only when crossing into the credits window (or playback ends), so the
    // 250 ms position ticker never recomposes the screen or prompt.
    val isNearEnd by remember(payload.url, durationMs, isSeries, payload.outroStartMs) {
        derivedStateOf {
            isSeries && UpNextPolicy.isNearEnd(
                positionMs = positionState.longValue,
                durationMs = durationMs,
                playbackEnded = playerState == Player.STATE_ENDED,
                outroStartMs = payload.outroStartMs,
            )
        }
    }

    // Building the playback key walks headers/subtitles, so keep it stable across recompositions.
    val playerKey = remember(payload) { payload.playbackKey() }
    val retainedPlayer = remember(playerKey) {
        viewModel.retainOrCreatePlayer(playerKey) {
            Timber.d(
                "Player media source url=%s addon=%s transportUrl=%s headers=%d subtitles=%d",
                payload.url, payload.addonName, payload.transportUrl,
                payload.headers.size, payload.subtitles.size,
            )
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
    // Player listener: state, duration, tracks, errors
    // ---------------------------------------------------------------------------------------
    DisposableEffect(exoPlayer, payload.url) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                if (!playing) saveProgress()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                playerState = playbackState
                when (playbackState) {
                    Player.STATE_READY -> {
                        val duration = exoPlayer.duration
                        if (duration != C.TIME_UNSET && duration > 0L) durationMs = duration
                    }
                    Player.STATE_ENDED -> {
                        controlsState = PlayerOverlayPolicy.onPlaybackEnded(controlsState)
                        val duration = exoPlayer.duration
                        if (duration != C.TIME_UNSET && duration > 0L) {
                            viewModel.saveProgress(payload, duration, duration)
                        }
                    }
                    Player.STATE_IDLE, Player.STATE_BUFFERING -> Unit
                }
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
        playerState = exoPlayer.playbackState
        playbackError = exoPlayer.playerError?.localizedMessage
        positionState.longValue = exoPlayer.currentPosition.coerceAtLeast(0L)
        val currentDuration = exoPlayer.duration
        if (currentDuration != C.TIME_UNSET && currentDuration > 0L) durationMs = currentDuration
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
    // Edge-to-edge immersive fullscreen, applied on entry and re-applied on resume/focus.
    // Everything (bars, cutout mode, brightness, orientation) is restored on exit.
    // ---------------------------------------------------------------------------------------
    PlayerFullscreenEffect(activity)

    // ---------------------------------------------------------------------------------------
    // Persistent orientation lock, applied on entry, on every change and from the deck toggle
    // ---------------------------------------------------------------------------------------
    LaunchedEffect(savedOrientation) {
        activity?.requestedOrientation = savedOrientation.toActivityOrientation()
    }

    // ---------------------------------------------------------------------------------------
    // Controls auto-hide after 4s of inactivity while playing (paused while overlays are open).
    // The interaction counter is read via snapshotFlow inside the effect, so activity bumps do
    // not recompose PlayerScreen.
    // ---------------------------------------------------------------------------------------
    val overlayOpen = showSubtitles || showAudioTracks || showSpeed || showEpisodes
    ControlsAutoHideEffect(
        showControls = showControls,
        isPlaying = isPlaying,
        overlayOpen = overlayOpen,
        interactionTick = interactionTick,
        onAutoHide = { controlsState = PlayerOverlayPolicy.onAutoHide(controlsState) },
    )

    // Hide the player deck and every secondary popup for an uninterrupted fullscreen view.
    BackHandler(enabled = controlsState.cleanFullscreen) {
        controlsState = PlayerOverlayPolicy.onBack(controlsState) ?: controlsState
        interactionTick.longValue++
    }

    // ---------------------------------------------------------------------------------------
    // Actions wired to the deck
    // ---------------------------------------------------------------------------------------
    fun bumpInteraction() {
        interactionTick.longValue++
    }

    fun togglePlay() {
        bumpInteraction()
        if (exoPlayer.isPlaying) {
            exoPlayer.pause()
        } else {
            if (exoPlayer.playbackState == Player.STATE_ENDED) {
                exoPlayer.seekTo(0L)
                positionState.longValue = 0L
                introSkipped = false
                upNextDismissed = false
                upNextError = null
            }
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

    fun openEpisodesDrawer(focusUpNext: Boolean) {
        bumpInteraction()
        qualityTarget = null
        qualityState = QualityPickerState.Idle
        episodesFocusUpNext = focusUpNext
        showEpisodes = true
    }

    fun retryEpisodes() {
        bumpInteraction()
        episodesError = null
        episodesRequestTick++
    }

    /** Deck Hide Controls: immediately closes every overlay and enters clean fullscreen. */
    fun hideControlsForFullscreen() {
        gestureTracker.pendingToggle?.cancel()
        gestureTracker.hudHideJob?.cancel()
        hudState.value = null
        showSubtitles = false
        showAudioTracks = false
        showSpeed = false
        showEpisodes = false
        qualityTarget = null
        qualityState = QualityPickerState.Idle
        episodesFocusUpNext = false
        controlsState = PlayerOverlayPolicy.onHideControls()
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
        upNextError = null
        episodesFocusUpNext = false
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

    /**
     * Instant Up Next handoff: resolves (or reuses the near-end prefetched) quality options and
     * starts the recommended source without an intermediate picker. The target episode is always
     * started from the beginning (no position carry-over).
     */
    fun playEpisodeInstantly(episode: Episode) {
        if (upNextStartingId != null) return
        bumpInteraction()
        upNextError = null
        upNextStartingId = episode.id
        scope.launch {
            try {
                val result = viewModel.loadEpisodeQualities(
                    episode = episode,
                    mediaId = payload.mediaId,
                    mediaType = payload.mediaType,
                    providerId = payload.providerId,
                    rawType = payload.rawType,
                )
                if (!viewModel.isCurrentPlayer(exoPlayer)) return@launch
                val option = result.getOrNull()?.firstOrNull()
                when {
                    result.isFailure -> {
                        upNextStartingId = null
                        upNextError = result.exceptionOrNull()?.message ?: "Couldn't find a source"
                    }
                    option == null -> {
                        upNextStartingId = null
                        upNextError = "No playable source found"
                    }
                    else -> {
                        upNextStartingId = null
                        selectQuality(episode, option)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                upNextStartingId = null
                upNextError = e.message ?: "Couldn't find a source"
            }
        }
    }

    /** Skips to the resolved intro end, hides the pill and restarts the controls auto-hide timer. */
    fun skipIntro() {
        val window = introWindow ?: return
        gestureTracker.pendingToggle?.cancel()
        introSkipped = true
        val playerDuration = exoPlayer.duration
            .takeIf { it != C.TIME_UNSET && it > 0L }
            ?: durationMs.takeIf { it > 0L }
        val target = SkipIntroPolicy.skipTarget(window).let { end ->
            if (playerDuration != null) end.coerceAtMost(playerDuration) else end
        }
        exoPlayer.seekTo(target)
        positionState.longValue = target
        bumpInteraction()
        saveProgress(target)
        hudState.value = PlayerHud.Label("Intro skipped", Icons.Filled.SkipNext)
        showHudTemporarily(1_200)
    }

    val episodesNeeded = showEpisodes || isNearEnd
    LaunchedEffect(episodesNeeded, episodesRequestTick) {
        if (!episodesNeeded) return@LaunchedEffect
        if (episodes.isNotEmpty() || episodesLoading) return@LaunchedEffect
        episodesLoading = true
        episodesError = null
        try {
            val result = viewModel.loadEpisodes(
                payload.mediaId,
                payload.mediaType,
                payload.providerId,
                payload.rawType,
            )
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

    // Warm the next episode's source list as credits approach (or when the Up Next drawer opens)
    // so tapping Play Next hands off immediately. Coalesced/cached by PlayerViewModel.
    LaunchedEffect(isNearEnd, showEpisodes, episodesFocusUpNext, nextEpisode?.id, payload.url) {
        if (!isSeries) return@LaunchedEffect
        val next = nextEpisode ?: return@LaunchedEffect
        if (!isNearEnd && !(showEpisodes && episodesFocusUpNext)) return@LaunchedEffect
        viewModel.loadEpisodeQualities(
            episode = next,
            mediaId = payload.mediaId,
            mediaType = payload.mediaType,
            providerId = payload.providerId,
            rawType = payload.rawType,
        )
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
                rawType = payload.rawType,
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
    val subtitlesActive = textTracks.any { it.selected }
    val skipIntroSuppressed = controlsState.cleanFullscreen || overlayOpen
    val upNextListError = if (episodes.isEmpty()) episodesError else null
    val upNextPromptLoading = episodesLoading && episodes.isEmpty()
    val upNextPromptVisible = UpNextPolicy.shouldShowPrompt(
        nearEnd = isNearEnd,
        isSeries = isSeries,
        suppressed = controlsState.cleanFullscreen || overlayOpen || upNextDismissed,
        hasNextEpisode = nextEpisode != null,
        loading = upNextPromptLoading,
        errorMessage = upNextListError,
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // 1) Video surface: always fills the fullscreen window edge-to-edge. RESIZE_MODE_FIT
        //    preserves each video's natural aspect ratio (including pixelWidthHeightRatio) and
        //    letterboxes instead of ever cropping or stretching, on every screen size/orientation.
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
                if (view.resizeMode != AspectRatioFrameLayout.RESIZE_MODE_FIT) {
                    view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
            },
            onRelease = { view ->
                view.player = null
            },
            modifier = Modifier.fillMaxSize(),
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
                                    // Single tap: toggle/restore the deck after the double-tap window.
                                    gestureTracker.lastTapUpTime = now
                                    gestureTracker.pendingToggle?.cancel()
                                    gestureTracker.pendingToggle = scope.launch {
                                        delay(300L)
                                        controlsState = PlayerOverlayPolicy.onSingleTap(controlsState)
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
                    onExternalPlayer = ::launchExternalPlayer,
                    onExternalDownload = ::launchExternalDownload,
                    onSpeed = {
                        bumpInteraction()
                        showSpeed = true
                    },
                    onEpisodes = { openEpisodesDrawer(focusUpNext = false) },
                    onUpNext = { openEpisodesDrawer(focusUpNext = true) },
                    onHideControls = ::hideControlsForFullscreen,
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

        // 5b) Skip Intro pill: positioned top-end so it never collides with the deck or
        //     Up Next prompt; hidden in clean fullscreen and while an overlay owns focus.
        SkipIntroOverlay(
            positionMs = positionState,
            window = introWindow,
            skipped = introSkipped,
            suppressed = skipIntroSuppressed,
            onSkip = ::skipIntro,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .windowInsetsPadding(
                    playerSafeAreaInsets().only(WindowInsetsSides.Top + WindowInsetsSides.End),
                )
                .padding(top = 64.dp, end = 16.dp),
        )

        // 5c) Near-end Up Next prompt with instant handoff and loading/error states.
        UpNextPrompt(
            visible = upNextPromptVisible,
            loading = upNextPromptLoading,
            listError = upNextListError,
            nextEpisode = nextEpisode,
            starting = nextEpisode != null && upNextStartingId == nextEpisode.id,
            playError = if (nextEpisode != null && upNextStartingId == null) upNextError else null,
            onPlayNext = { nextEpisode?.let(::playEpisodeInstantly) },
            onEpisodes = { openEpisodesDrawer(focusUpNext = true) },
            onRetryLoad = ::retryEpisodes,
            onDismiss = { upNextDismissed = true },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .windowInsetsPadding(
                    playerSafeAreaInsets().only(WindowInsetsSides.End + WindowInsetsSides.Bottom),
                )
                .padding(horizontal = 16.dp)
                .padding(bottom = 112.dp),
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
            onRetryEpisodes = ::retryEpisodes,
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
            title = if (episodesFocusUpNext) "Up Next" else "Episodes",
            subtitle = if (episodesFocusUpNext) {
                "Next episode and episodes in this season"
            } else {
                "Pick an episode to switch source or quality"
            },
            nextEpisode = nextEpisode,
            startingEpisodeId = upNextStartingId,
            nextError = upNextError,
            onPlayNext = { episode -> playEpisodeInstantly(episode) },
        )
    }
}

/**
 * Isolated auto-hide timer. [interactionTick] is a State object read only through snapshotFlow,
 * so deck touches/taps restart the timer without recomposing PlayerScreen.
 */
@Composable
private fun ControlsAutoHideEffect(
    showControls: Boolean,
    isPlaying: Boolean,
    overlayOpen: Boolean,
    interactionTick: State<Long>,
    onAutoHide: () -> Unit,
) {
    val currentOnAutoHide by rememberUpdatedState(onAutoHide)
    LaunchedEffect(showControls, isPlaying, overlayOpen) {
        if (!showControls || !isPlaying || overlayOpen) return@LaunchedEffect
        snapshotFlow { interactionTick.value }.collectLatest {
            delay(AUTO_HIDE_DELAY_MS)
            currentOnAutoHide()
        }
    }
}

/**
 * Skip Intro pill. Position is read through derivedStateOf scoped to this composable, so the
 * 4 Hz position ticker only invalidates the tiny visibility boolean and never recomposes the
 * player screen. TalkBack gets an explicit label and target time.
 */
@Composable
private fun SkipIntroOverlay(
    positionMs: State<Long>,
    window: SkipIntroWindow?,
    skipped: Boolean,
    suppressed: Boolean,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visible by remember(positionMs, window, skipped, suppressed) {
        derivedStateOf {
            SkipIntroPolicy.shouldShow(
                positionMs = positionMs.value,
                window = window,
                skipped = skipped,
                suppressed = suppressed,
            )
        }
    }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        val safeWindow = window ?: return@AnimatedVisibility
        val endLabel = remember(safeWindow.endMs) { FormatUtils.formatMillis(safeWindow.endMs) }
        Surface(
            onClick = onSkip,
            shape = RoundedCornerShape(50),
            color = Color(0xE6121120),
            contentColor = Color.White,
            shadowElevation = 8.dp,
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .semantics {
                    contentDescription = "Skip intro"
                    stateDescription = "Jumps to $endLabel"
                    role = Role.Button
                },
        ) {
            Row(
                Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Filled.SkipNext,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    "Skip Intro",
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/**
 * Near-end Up Next prompt: announces itself politely to accessibility services and handles
 * loading, empty (hidden), error/retry and in-flight handoff states without recomposing on
 * position ticks.
 */
@Composable
private fun UpNextPrompt(
    visible: Boolean,
    loading: Boolean,
    listError: String?,
    nextEpisode: Episode?,
    starting: Boolean,
    playError: String?,
    onPlayNext: () -> Unit,
    onEpisodes: () -> Unit,
    onRetryLoad: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier,
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xF0121120),
            contentColor = Color.White,
            shadowElevation = 10.dp,
            modifier = Modifier
                .widthIn(max = 340.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Column(
                Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.Filled.SkipNext,
                        contentDescription = null,
                        tint = AccentVioletLight,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        "Up Next",
                        style = MaterialTheme.typography.labelLarge,
                        color = AccentVioletLight,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "Dismiss up next",
                            tint = Color.White.copy(alpha = 0.7f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                when {
                    loading -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = AccentVioletLight,
                        )
                        Text(
                            "Finding next episode\u2026",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.85f),
                        )
                    }

                    listError != null && nextEpisode == null -> {
                        Text(
                            "Couldn't load the next episode.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFFF8A80),
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = onRetryLoad,
                                modifier = Modifier.defaultMinSize(minHeight = 40.dp),
                            ) { Text("Retry") }
                            TextButton(
                                onClick = onDismiss,
                                modifier = Modifier.defaultMinSize(minHeight = 40.dp),
                            ) { Text("Not now", color = Color.White.copy(alpha = 0.75f)) }
                        }
                    }

                    nextEpisode != null -> {
                        val code = nextEpisode.episode?.let { "E${it.toString().padStart(2, '0')}" }
                        val label = listOfNotNull(
                            code,
                            nextEpisode.title.takeIf { it.isNotBlank() },
                        ).joinToString(" \u00b7 ").ifBlank { "Next episode" }
                        Text(
                            label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        playError?.let { message ->
                            Text(
                                message,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFFF8A80),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = onPlayNext,
                                enabled = !starting,
                                modifier = Modifier.defaultMinSize(minHeight = 40.dp),
                            ) {
                                if (starting) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("Starting\u2026")
                                } else {
                                    Text(if (playError != null) "Retry" else "Play Next")
                                }
                            }
                            TextButton(
                                onClick = onEpisodes,
                                modifier = Modifier.defaultMinSize(minHeight = 40.dp),
                            ) { Text("Episodes", color = Color.White.copy(alpha = 0.85f)) }
                        }
                    }
                }
            }
        }
    }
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
