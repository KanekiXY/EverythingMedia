package com.everythingmedia.app.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.everythingmedia.app.data.connectivity.NetworkMonitor
import com.everythingmedia.app.data.local.db.DownloadEntity
import com.everythingmedia.app.data.local.db.LibraryDao
import com.everythingmedia.app.data.local.db.LibraryEntity
import com.everythingmedia.app.data.local.db.WatchlistDao
import com.everythingmedia.app.data.local.db.WatchlistEntity
import com.everythingmedia.app.data.repository.DownloadRepository
import com.everythingmedia.app.domain.model.Episode
import com.everythingmedia.app.domain.model.EpisodeOrdering
import com.everythingmedia.app.domain.model.MediaMeta
import com.everythingmedia.app.domain.model.MediaTypeNormalizer
import com.everythingmedia.app.domain.model.SourceType
import com.everythingmedia.app.domain.model.StreamLink
import com.everythingmedia.app.download.DownloadStorage
import com.everythingmedia.app.source.SourceManager
import com.everythingmedia.app.source.SourceProvider
import com.everythingmedia.app.source.StreamResolution
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import timber.log.Timber
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

@HiltViewModel
class DetailViewModel @Inject constructor(
    private val sourceManager: SourceManager,
    private val libraryDao: LibraryDao,
    private val watchlistDao: WatchlistDao,
    private val downloadRepository: DownloadRepository,
    val networkMonitor: NetworkMonitor,
) : ViewModel() {

    val isOnline = networkMonitor.isOnline

    private val _meta = MutableStateFlow<MediaMeta?>(null)
    val meta: StateFlow<MediaMeta?> = _meta.asStateFlow()

    private val _streams = MutableStateFlow<List<StreamLink>>(emptyList())
    val streams: StateFlow<List<StreamLink>> = _streams.asStateFlow()

    /** Per-request stream fetch diagnostics for the picker footer (debug visibility). */
    private val _streamDiagnostics = MutableStateFlow<StreamResolution.FetchDiagnostics?>(null)
    val streamDiagnostics: StateFlow<StreamResolution.FetchDiagnostics?> = _streamDiagnostics.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _isStreamsLoading = MutableStateFlow(false)
    val isStreamsLoading: StateFlow<Boolean> = _isStreamsLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _selectedEpisode = MutableStateFlow<Episode?>(null)
    val selectedEpisode: StateFlow<Episode?> = _selectedEpisode.asStateFlow()

    private var type: String = ""
    private var id: String = ""
    private var providerId: String = ""
    private var loadJob: Job? = null
    private var streamsJob: Job? = null
    private var loadRequestId = 0L
    private var streamsRequestId = 0L
    /** Session cache of successfully loaded streams keyed by title/episode/provider. */
    private val streamCache = ConcurrentHashMap<String, List<StreamLink>>()

    fun load(type: String, id: String, providerId: String = "", episodeId: String = "") {
        this.type = type.trim()
        this.id = id.trim()
        this.providerId = providerId.trim()
        val requestId = ++loadRequestId
        loadJob?.cancel()
        streamsJob?.cancel()
        streamsRequestId++
        _isStreamsLoading.value = false
        loadJob = viewModelScope.launch {
            if (requestId != loadRequestId) return@launch
            _isLoading.value = true
            _error.value = null
            _streams.value = emptyList()
            _streamDiagnostics.value = null
            _meta.value = null
            _selectedEpisode.value = null
            try {
                val lookupType = this@DetailViewModel.type
                val lookupId = this@DetailViewModel.id
                val providers = try {
                    withTimeoutOrNull(PROVIDER_LOOKUP_TIMEOUT_MS) {
                        sourceManager.getProvidersFor("meta", lookupType, lookupId, providerId)
                    } ?: run {
                        Timber.w(
                            "Detail meta provider lookup timeout type=%s id=%s providerId=%s",
                            lookupType, lookupId, providerId,
                        )
                        sourceManager.getEnabled()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(
                        e,
                        "Detail meta provider lookup failed type=%s id=%s reason=%s",
                        lookupType, lookupId, e.message,
                    )
                    sourceManager.getEnabled()
                }
                // Query candidate meta providers concurrently and return as soon as the first
                // one yields metadata, bounded by one shared deadline. This removes the old
                // sequential waterfall where a slow/failing addon delayed every later provider.
                val fetched = fetchMetaConcurrently(providers, lookupType, lookupId)
                if (requestId != loadRequestId) return@launch
                val found = fetched?.first?.let { meta ->
                    meta.copy(
                        isAdult = meta.isAdult || MediaTypeNormalizer.isAdultType(lookupType),
                    )
                }
                val foundProvider = fetched?.second?.id ?: providerId
                this@DetailViewModel.providerId = foundProvider
                _meta.value = found
                if (found == null) {
                    Timber.d(
                        "Detail meta not found type=%s id=%s providerId=%s providers=%s",
                        lookupType, lookupId, foundProvider,
                        providers.joinToString(",") { it.name },
                    )
                    _selectedEpisode.value = null
                } else {
                    _selectedEpisode.value = found.videos.firstOrNull {
                        episodeId.isNotBlank() && it.id == episodeId
                    } ?: EpisodeOrdering.firstEpisode(found.videos)
                }
                // Some custom-id adult addons only implement /stream for an id even when /meta
                // is missing; always try streams so the detail screen can degrade gracefully.
                loadStreams()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Detail load failed type=%s id=%s reason=%s", type, id, e.message)
                if (requestId == loadRequestId) {
                    _error.value = e.message ?: "Failed to load details"
                    _isStreamsLoading.value = false
                }
            } finally {
                if (requestId == loadRequestId) {
                    _isLoading.value = false
                }
            }
        }
    }

    private suspend fun fetchMetaConcurrently(
        providers: List<SourceProvider>,
        type: String,
        id: String,
    ): Pair<MediaMeta, SourceProvider>? {
        if (providers.isEmpty()) return null
        return try {
            withTimeoutOrNull(META_TOTAL_TIMEOUT_MS) {
                supervisorScope {
                    val result = CompletableDeferred<Pair<MediaMeta, SourceProvider>?>()
                    val lock = Any()
                    var remaining = providers.size
                    providers.forEach { provider ->
                        launch(Dispatchers.IO) {
                            val meta = try {
                                withTimeoutOrNull(META_TIMEOUT_MS) {
                                    sourceManager.getMeta(provider, type, id)
                                }.also { timedOut ->
                                    if (timedOut == null) {
                                        Timber.w(
                                            "Detail meta timeout addon=%s id=%s type=%s mediaId=%s timeoutMs=%d",
                                            provider.name, provider.id, type, id, META_TIMEOUT_MS,
                                        )
                                    }
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Timber.w(
                                    e,
                                    "Detail meta provider failed addon=%s type=%s mediaId=%s reason=%s",
                                    provider.name, type, id, e.message,
                                )
                                null
                            }
                            if (meta != null) {
                                result.complete(meta to provider)
                            } else {
                                val last = synchronized(lock) {
                                    remaining--
                                    remaining == 0
                                }
                                if (last) result.complete(null)
                            }
                        }
                    }
                    val winner = result.await()
                    coroutineContext.cancelChildren()
                    winner
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Detail meta aggregation failed type=%s mediaId=%s reason=%s", type, id, e.message)
            null
        }
    }

    fun selectEpisode(episode: Episode) {
        _selectedEpisode.value = episode
        loadStreams()
    }

    private fun loadStreams() {
        streamsJob?.cancel()
        val requestId = ++streamsRequestId
        val currentType = type
        val currentId = id
        val currentProviderId = providerId
        val episode = _selectedEpisode.value
        // Anime/TV can expose episode metadata too, so always prefer the selected video id.
        val streamId = episode?.id?.takeIf { it.isNotBlank() } ?: currentId
        _streams.value = emptyList()
        _streamDiagnostics.value = null
        _isStreamsLoading.value = true
        streamsJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val providers = try {
                    withTimeoutOrNull(PROVIDER_LOOKUP_TIMEOUT_MS) {
                        sourceManager.getProvidersFor("stream", currentType, streamId, currentProviderId)
                    } ?: run {
                        Timber.w(
                            "Detail stream provider lookup timeout type=%s id=%s providerId=%s",
                            currentType, streamId, currentProviderId,
                        )
                        sourceManager.getEnabled()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(
                        e,
                        "Detail stream provider lookup failed type=%s id=%s reason=%s",
                        currentType, streamId, e.message,
                    )
                    sourceManager.getEnabled()
                }
                if (requestId != streamsRequestId) return@launch
                // Cache key includes the full addon set so installing/removing an addon never
                // serves a stale single-addon stream list.
                val cacheKey = "$currentType|$currentId|$streamId|" +
                    providers.map { it.id }.sorted().joinToString(",")
                streamCache[cacheKey]?.let { cached ->
                    if (requestId == streamsRequestId) {
                        _streams.value = cached
                        _isStreamsLoading.value = false
                    }
                    return@launch
                }
                val rawTotal = java.util.concurrent.atomic.AtomicInteger()
                val timeoutTotal = java.util.concurrent.atomic.AtomicInteger()
                val errorTotal = java.util.concurrent.atomic.AtomicInteger()
                val outcome = StreamResolution.fetchAll(
                    providers = providers,
                    type = currentType,
                    id = streamId,
                    perAddonTimeoutMs = STREAM_TIMEOUT_MS,
                    fetch = { provider, t, s -> sourceManager.getStreams(provider, t, s) },
                    isCurrentRequest = { requestId == streamsRequestId },
                    onAddonResult = { r ->
                        rawTotal.addAndGet(r.raw)
                        if (r.timedOut) timeoutTotal.incrementAndGet()
                        if (r.error != null) errorTotal.incrementAndGet()
                        Timber.d(
                            "Detail stream addon done addon=%s id=%s raw=%d kept=%d timeout=%s error=%s",
                            r.addonName, r.addonId, r.raw, r.kept, r.timedOut, r.error,
                        )
                    },
                    onPublish = { snapshot ->
                        if (requestId == streamsRequestId) {
                            _streams.value = snapshot
                        }
                    },
                )
                if (requestId != streamsRequestId) return@launch
                val result = outcome.streams
                val diagnostics = outcome.diagnostics
                _streamDiagnostics.value = diagnostics
                if (result.isNotEmpty()) {
                    streamCache[cacheKey] = result
                }
                _streams.value = result
                _isStreamsLoading.value = false
                Timber.d(
                    "Detail streams done type=%s mediaId=%s addons=%d responded=%d empty=%d raw=%d dedup=%d timeouts=%d errors=%d",
                    currentType, streamId, diagnostics.providersQueried, diagnostics.responded,
                    diagnostics.empty, rawTotal.get(), result.size, timeoutTotal.get(), errorTotal.get(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(
                    e,
                    "Detail streams failed type=%s mediaId=%s reason=%s",
                    currentType, streamId, e.message,
                )
                if (requestId == streamsRequestId) {
                    _isStreamsLoading.value = false
                    if (_error.value == null) {
                        _error.value = e.message ?: "Failed to load streams"
                    }
                }
            }
        }
    }

    fun addToLibrary() {
        viewModelScope.launch {
            val m = _meta.value ?: return@launch
            try {
                libraryDao.insert(
                    LibraryEntity(
                        id = "${m.type.name}:${m.id}",
                        mediaId = m.id,
                        type = m.type.name,
                        name = m.name,
                        poster = m.poster,
                        providerId = providerId,
                        rawType = m.requestType,
                        isAdult = m.isAdultContent,
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Library insert failed mediaId=%s reason=%s", m.id, e.message)
            }
        }
    }

    fun addToWatchlist() {
        viewModelScope.launch {
            val m = _meta.value ?: return@launch
            try {
                watchlistDao.insert(
                    WatchlistEntity(
                        id = "${m.type.name}:${m.id}",
                        mediaId = m.id,
                        name = m.name,
                        poster = m.poster,
                        type = m.type.name,
                        rawType = m.requestType,
                        isAdult = m.isAdultContent,
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Watchlist insert failed mediaId=%s reason=%s", m.id, e.message)
            }
        }
    }

    fun downloadStream(stream: StreamLink) {
        viewModelScope.launch {
            val url = stream.url ?: return@launch
            if (stream.sourceType == SourceType.TORRENT) return@launch
            if (url.toHttpUrlOrNull() == null) {
                Timber.w("Download skipped invalid URL mediaId=%s", _meta.value?.id ?: id)
                return@launch
            }
            if (DownloadStorage.isAdaptiveStream(url)) return@launch
            try {
                val meta = _meta.value
                val headerBlock = stream.headers.entries.joinToString("\n") { (key, rawValue) ->
                    val k = key.replace("\r", "").replace("\n", "").trim()
                    val v = rawValue.replace("\r", "").replace("\n", "").trim()
                    "$k:$v"
                }
                val downloadId = UUID.randomUUID().toString()
                val fallbackRawType = MediaTypeNormalizer.routeType(type)
                val fallbackCanonicalType = MediaTypeNormalizer.parseFilterType(fallbackRawType)
                    ?.name?.lowercase() ?: fallbackRawType.lowercase()
                val entity = DownloadEntity(
                    id = downloadId,
                    url = url,
                    fileName = DownloadStorage.fileNameFor(
                        rawName = stream.name.ifBlank { meta?.name },
                        url = url,
                        fallback = meta?.name ?: "media",
                        disambiguator = downloadId.take(8),
                    ),
                    mediaId = meta?.id ?: id,
                    episodeId = _selectedEpisode.value?.id,
                    headers = headerBlock,
                    totalBytes = stream.sizeBytes ?: 0L,
                    mediaType = meta?.type?.name?.lowercase() ?: fallbackCanonicalType,
                    genres = meta?.genres?.joinToString("|").orEmpty(),
                    rawType = meta?.requestType ?: fallbackRawType,
                    isAdult = meta?.isAdultContent ?: MediaTypeNormalizer.isAdultType(fallbackRawType),
                )
                downloadRepository.enqueue(entity)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Download enqueue failed mediaId=%s reason=%s", _meta.value?.id ?: id, e.message)
            }
        }
    }

    companion object {
        private const val META_TIMEOUT_MS = 8_000L
        private const val META_TOTAL_TIMEOUT_MS = 10_000L
        private const val STREAM_TIMEOUT_MS = 6_000L
        private const val PROVIDER_LOOKUP_TIMEOUT_MS = 4_000L
    }
}
