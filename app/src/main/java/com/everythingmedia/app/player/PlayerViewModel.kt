package com.everythingmedia.app.player

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.exoplayer.ExoPlayer
import com.everythingmedia.app.data.local.db.WatchProgressDao
import com.everythingmedia.app.data.preferences.OrientationMode
import com.everythingmedia.app.data.preferences.SettingsRepository
import com.everythingmedia.app.domain.model.Episode
import com.everythingmedia.app.domain.model.SkipIntroConfig
import com.everythingmedia.app.domain.model.StreamLink
import com.everythingmedia.app.source.SourceManager
import com.everythingmedia.app.source.StreamResolution
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

/** An ExoPlayer retained on the ViewModel so configuration changes never restart playback. */
data class RetainedPlayer(
    val player: ExoPlayer,
    val reused: Boolean,
)

/**
 * Per-playback-session track override flags. Stored on the ViewModel so activity/configuration
 * changes (which keep the same playback key) never re-apply automatic defaults over a choice the
 * user made manually during playback.
 */
class TrackSelectionSession {
    @Volatile var audioManual: Boolean = false
    @Volatile var textManual: Boolean = false
    @Volatile var audioFallbackApplied: Boolean = false
    @Volatile var textFallbackApplied: Boolean = false
}

@HiltViewModel
class PlayerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: OkHttpClient,
    private val subtitles: OpenSubtitlesClient,
    private val progressWriter: WatchProgressWriter,
    private val watchProgressDao: WatchProgressDao,
    private val settingsRepository: SettingsRepository,
    private val sourceManager: SourceManager,
) : ViewModel() {

    /** Persistent video orientation lock shared by every video and surviving restarts. */
    val videoOrientation: StateFlow<OrientationMode> = settingsRepository.videoOrientation
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OrientationMode.AUTO)

    /** Skip Intro toggle + fallback window, shared by the player and Settings. */
    val skipIntroConfig: StateFlow<SkipIntroConfig> = settingsRepository.skipIntroConfig
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SkipIntroConfig())

    // ---------------------------------------------------------------------------------------
    // Player ownership (survives activity recreation through the retained ViewModel)
    // ---------------------------------------------------------------------------------------
    private var retainedPlayerKey: String? = null
    private var retainedPlayer: ExoPlayer? = null

    /**
     * Returns the existing player when [key] still matches the retained one (e.g. after an
     * activity recreation), otherwise creates a new player via [factory] and releases the
     * previous one. Callers must save any needed progress before switching payloads.
     */
    fun retainOrCreatePlayer(key: String, factory: () -> ExoPlayer): RetainedPlayer {
        val existing = retainedPlayer
        if (existing != null && retainedPlayerKey == key) {
            return RetainedPlayer(existing, reused = true)
        }
        if (existing != null) {
            retainedPlayerKey?.let { trackSessions.remove(it) }
            retainedPlayer = null
            retainedPlayerKey = null
            runCatching { existing.release() }
        }
        val created = factory()
        retainedPlayer = created
        retainedPlayerKey = key
        return RetainedPlayer(created, reused = false)
    }

    /** True while [player] is still the ViewModel-owned player (false once replaced/released). */
    fun isCurrentPlayer(player: ExoPlayer): Boolean = retainedPlayer === player

    private fun releaseRetainedPlayer() {
        val player = retainedPlayer
        retainedPlayer = null
        retainedPlayerKey = null
        trackSessions.clear()
        if (player != null) runCatching { player.release() }
    }

    // ---------------------------------------------------------------------------------------
    // Automatic track defaults / manual override tracking (session-scoped per playback key)
    // ---------------------------------------------------------------------------------------
    private val trackSessions = ConcurrentHashMap<String, TrackSelectionSession>()

    fun trackSession(playbackKey: String): TrackSelectionSession =
        trackSessions.getOrPut(playbackKey) { TrackSelectionSession() }

    /** Marks audio as explicitly chosen by the user so defaults no longer override it. */
    fun markAudioTrackManual(playbackKey: String) {
        trackSession(playbackKey).audioManual = true
    }

    /** Marks subtitles as explicitly chosen/disabled by the user so defaults no longer override them. */
    fun markTextTrackManual(playbackKey: String) {
        trackSession(playbackKey).textManual = true
    }

    override fun onCleared() {
        releaseRetainedPlayer()
        super.onCleared()
    }

    // ---------------------------------------------------------------------------------------
    // Episodes + in-player quality options (cached and de-duplicated)
    // ---------------------------------------------------------------------------------------
    private val episodesCache = ConcurrentHashMap<String, List<Episode>>()
    private val qualityCache = mutableMapOf<String, List<StreamQualityOption>>()
    private val qualityInFlight = mutableMapOf<String, kotlinx.coroutines.Deferred<Result<List<StreamQualityOption>>>>()
    private val qualityMutex = Mutex()

    /**
     * Bumped whenever the installed provider set changes. Episode/quality caches are keyed with
     * this generation so a merged result cached before another addon was installed can never be
     * served afterwards (and one provider's cached entries never stand in for another's).
     */
    @Volatile
    private var providerGeneration = 0

    init {
        viewModelScope.launch {
            var lastSignature: String? = null
            sourceManager.providers.collect { providers ->
                // Length-prefixed signature: no concatenation of ids can collide with a single
                // id containing the delimiter (addon URLs can contain commas in query strings).
                val signature = StreamResolution.setSignature(providers.map { it.id })
                if (lastSignature != null && signature != lastSignature) {
                    providerGeneration++
                    episodesCache.clear()
                    qualityMutex.withLock { qualityCache.clear() }
                    Timber.d(
                        "Player provider set changed generation=%d; invalidated episode/quality caches",
                        providerGeneration,
                    )
                }
                lastSignature = signature
            }
        }
    }

    fun setVideoOrientation(mode: OrientationMode) {
        viewModelScope.launch {
            try {
                settingsRepository.setVideoOrientation(mode)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Set video orientation failed reason=%s", e.message)
            }
        }
    }

    suspend fun searchSubtitles(
        imdbId: String?,
        season: Int?,
        episode: Int?,
        language: String?,
    ): List<SubtitleResult> = subtitles.search(imdbId, season, episode, language)

    suspend fun resolveSubtitle(fileId: String): String? = subtitles.downloadLink(fileId)

    /**
     * Loads the episode list for the current title from the provider that produced the stream
     * (preferred) or any enabled provider exposing episode metadata. Results are cached for
     * the player session; failures are not cached so the drawer can retry.
     */
    suspend fun loadEpisodes(
        mediaId: String?,
        mediaType: String?,
        providerId: String?,
        rawType: String? = null,
    ): Result<List<Episode>> {
        if (mediaId.isNullOrBlank()) return Result.failure(IllegalStateException("Missing media id"))
        val type = rawType?.takeIf { it.isNotBlank() }
            ?: mediaType?.takeIf { it.isNotBlank() }
            ?: "series"
        val cacheKey = "$providerGeneration|$type|$mediaId"
        episodesCache[cacheKey]?.let { return Result.success(it) }
        return try {
            val enabled = sourceManager.getEnabled()
            if (enabled.isEmpty()) {
                return Result.failure(IllegalStateException("No sources are enabled"))
            }
            val ordered = try {
                withTimeoutOrNull(PROVIDER_LOOKUP_TIMEOUT_MS) {
                    sourceManager.getProvidersFor("meta", type, mediaId, providerId.orEmpty())
                } ?: run {
                    Timber.w(
                        "Player meta lookup timeout type=%s mediaId=%s providerId=%s",
                        type, mediaId, providerId,
                    )
                    enabled
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(
                    e,
                    "Player meta lookup failed type=%s mediaId=%s reason=%s",
                    type, mediaId, e.message,
                )
                enabled
            }
            // Query every eligible candidate provider concurrently and return as soon as the
            // first one yields episodes (or all fail), bounded by one shared deadline so a slow
            // addon can never stall the drawer for its full timeout budget. No provider is
            // skipped or capped out.
            val candidates = ordered.ifEmpty { enabled }
            // Query candidate meta providers concurrently and return as soon as the first one
            // yields episodes (or all fail), bounded by one shared deadline so a slow addon can
            // never stall the drawer for its full timeout budget.
            val videos = withTimeoutOrNull(META_TOTAL_TIMEOUT_MS) {
                supervisorScope {
                    val result = CompletableDeferred<List<Episode>>()
                    val lock = Any()
                    var remaining = candidates.size
                    candidates.forEach { provider ->
                        launch(Dispatchers.IO) {
                            val found = try {
                                withTimeoutOrNull(META_TIMEOUT_MS) {
                                    sourceManager.getMeta(provider, type, mediaId)?.videos
                                }.also { timedOut ->
                                    if (timedOut == null) {
                                        Timber.w(
                                            "Player meta timeout addon=%s type=%s mediaId=%s timeoutMs=%d",
                                            provider.name, type, mediaId, META_TIMEOUT_MS,
                                        )
                                    }
                                }?.takeIf { it.isNotEmpty() }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Timber.w(
                                    e,
                                    "Player meta provider failed addon=%s type=%s mediaId=%s reason=%s",
                                    provider.name, type, mediaId, e.message,
                                )
                                null
                            }
                            if (found != null) {
                                result.complete(found)
                            } else {
                                val last = synchronized(lock) {
                                    remaining--
                                    remaining == 0
                                }
                                if (last) result.complete(emptyList())
                            }
                        }
                    }
                    if (candidates.isEmpty()) {
                        emptyList()
                    } else {
                        // Return immediately once any provider yields episodes instead of waiting
                        // for slower/failed providers to hit their timeout.
                        val found = result.await()
                        coroutineContext.cancelChildren()
                        found
                    }
                }
            }.orEmpty()
            if (videos.isEmpty()) {
                Timber.d("Player meta no episodes type=%s mediaId=%s providers=%d", type, mediaId, candidates.size)
                Result.failure(IllegalStateException("No episodes found for this title"))
            } else {
                episodesCache[cacheKey] = videos
                Result.success(videos)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Player episodes load failed type=%s mediaId=%s reason=%s", type, mediaId, e.message)
            Result.failure(e)
        }
    }

    /**
     * Resolves playable quality options for one episode across enabled stream providers.
     * Concurrent requests for the same episode share one in-flight fetch, and successful
     * results are cached for the player session. Never returns cached failures.
     */
    suspend fun loadEpisodeQualities(
        episode: Episode,
        mediaId: String?,
        mediaType: String?,
        providerId: String?,
        rawType: String? = null,
    ): Result<List<StreamQualityOption>> {
        if (mediaId.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Missing media id"))
        }
        val type = rawType?.takeIf { it.isNotBlank() }
            ?: mediaType?.takeIf { it.isNotBlank() }
            ?: "series"
        val cacheKey = "$providerGeneration|${providerId.orEmpty()}|$type|$mediaId|${episode.id}"
        val deferred = qualityMutex.withLock {
            qualityCache[cacheKey]?.let { return Result.success(it) }
            qualityInFlight[cacheKey] ?: viewModelScope.async(Dispatchers.IO) {
                val result = try {
                    fetchEpisodeQualities(type, mediaId, episode.id, providerId)
                } catch (e: CancellationException) {
                    withContext(NonCancellable) {
                        qualityMutex.withLock { qualityInFlight.remove(cacheKey) }
                    }
                    throw e
                } catch (e: Exception) {
                    Result.failure<List<StreamQualityOption>>(e)
                }
                qualityMutex.withLock {
                    if (result.isSuccess) {
                        result.getOrNull()?.takeIf { it.isNotEmpty() }?.let { qualityCache[cacheKey] = it }
                    }
                    qualityInFlight.remove(cacheKey)
                }
                result
            }.also { qualityInFlight[cacheKey] = it }
        }
        return deferred.await()
    }

    private suspend fun fetchEpisodeQualities(
        type: String,
        mediaId: String,
        videoId: String,
        preferredProviderId: String?,
    ): Result<List<StreamQualityOption>> {
        val providers = try {
            withTimeoutOrNull(PROVIDER_LOOKUP_TIMEOUT_MS) {
                sourceManager.getProvidersFor("stream", type, videoId, preferredProviderId.orEmpty())
            } ?: run {
                Timber.w(
                    "Player stream lookup timeout type=%s mediaId=%s videoId=%s providerId=%s",
                    type, mediaId, videoId, preferredProviderId,
                )
                sourceManager.getEnabled()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(
                e,
                "Player stream lookup failed type=%s mediaId=%s videoId=%s reason=%s",
                type, mediaId, videoId, e.message,
            )
            sourceManager.getEnabled()
        }
        if (providers.isEmpty()) {
            return Result.failure(IllegalStateException("No stream sources are enabled"))
        }
        val outcome = StreamResolution.fetchAll(
            providers = providers,
            type = type,
            id = videoId,
            perAddonTimeoutMs = STREAM_TIMEOUT_MS,
            fetch = { provider, t, v -> sourceManager.getStreams(provider, t, v) },
            onAddonResult = { r ->
                Timber.d(
                    "Player stream addon done addon=%s id=%s raw=%d kept=%d timeout=%s error=%s",
                    r.addonName, r.addonId, r.raw, r.kept, r.timedOut, r.error,
                )
            },
        )
        val diagnostics = outcome.diagnostics
        Timber.d(
            "Player streams done type=%s mediaId=%s videoId=%s addons=%d responded=%d empty=%d raw=%d dedup=%d timeouts=%d errors=%d",
            type, mediaId, videoId, diagnostics.providersQueried, diagnostics.responded,
            diagnostics.empty, diagnostics.rawTotal, outcome.streams.size,
            diagnostics.timedOut, diagnostics.failed,
        )
        val options = StreamQualityOptions.build(outcome.streams)
        return if (options.isEmpty()) {
            Result.failure(IllegalStateException("No playable sources found for this episode"))
        } else {
            Result.success(options)
        }
    }

    /**
     * Downloads a sideloaded subtitle and returns a local file URI whose SRT/VTT timestamps are
     * shifted by [delayMs]. Returns null for unsupported formats (ASS/SSA/embedded) or failures.
     */
    suspend fun shiftSubtitleUrl(url: String, delayMs: Long): String? =
        SubtitleDelayShifter.shift(context, client, url, delayMs)

    /** Returns a saved playback position for this title/episode, or 0 when none applies. */
    suspend fun resumePositionMs(mediaId: String?, episodeId: String?): Long {
        if (mediaId.isNullOrBlank()) return 0L
        return try {
            watchProgressDao.get(mediaId, episodeId)?.positionMs?.coerceAtLeast(0L) ?: 0L
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Resume position read failed mediaId=%s reason=%s", mediaId, e.message)
            0L
        }
    }

    fun saveProgress(payload: PlayerPayload, positionMs: Long, durationMs: Long) {
        progressWriter.save(
            mediaId = payload.mediaId,
            episodeId = payload.episodeId,
            positionMs = positionMs,
            durationMs = durationMs,
            name = payload.title,
            poster = payload.poster,
            mediaType = payload.mediaType.orEmpty(),
            providerId = payload.providerId.orEmpty(),
            rawType = payload.rawType.orEmpty(),
            isAdult = payload.isAdult,
        )
    }

    companion object {
        private const val META_TIMEOUT_MS = 8_000L
        private const val META_TOTAL_TIMEOUT_MS = 10_000L
        private const val STREAM_TIMEOUT_MS = 6_000L
        private const val PROVIDER_LOOKUP_TIMEOUT_MS = 4_000L
    }
}
