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
import com.everythingmedia.app.domain.model.SourceType
import com.everythingmedia.app.domain.model.StreamLink
import com.everythingmedia.app.download.DownloadStorage
import com.everythingmedia.app.source.SourceManager
import com.everythingmedia.app.source.SourceProvider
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

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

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
        this.type = type
        this.id = id
        this.providerId = providerId
        val requestId = ++loadRequestId
        loadJob?.cancel()
        streamsJob?.cancel()
        streamsRequestId++
        loadJob = viewModelScope.launch {
            if (requestId != loadRequestId) return@launch
            _isLoading.value = true
            _error.value = null
            _streams.value = emptyList()
            _meta.value = null
            _selectedEpisode.value = null
            try {
                val providers = try {
                    val withMeta = withTimeoutOrNull(PROVIDER_LOOKUP_TIMEOUT_MS) {
                        sourceManager.getProvidersWithResource("meta", type)
                    } ?: emptyList()
                    val candidates = withMeta.ifEmpty { sourceManager.getEnabled() }
                    if (providerId.isNotBlank()) {
                        candidates.sortedBy { if (it.id == providerId) 0 else 1 }
                    } else {
                        candidates
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    sourceManager.getEnabled()
                }
                // Query candidate meta providers concurrently and return as soon as the first
                // one yields metadata, bounded by one shared deadline. This removes the old
                // sequential waterfall where a slow/failing addon delayed every later provider.
                val fetched = fetchMetaConcurrently(providers, type, id)
                if (requestId != loadRequestId) return@launch
                val found = fetched?.first
                val foundProvider = fetched?.second?.id ?: providerId
                this@DetailViewModel.providerId = foundProvider
                _meta.value = found
                if (found == null) {
                    _error.value = "Metadata not found"
                    _selectedEpisode.value = null
                } else {
                    _selectedEpisode.value = found.videos.firstOrNull {
                        episodeId.isNotBlank() && it.id == episodeId
                    } ?: EpisodeOrdering.firstEpisode(found.videos)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (requestId == loadRequestId) {
                    _error.value = e.message ?: "Failed to load details"
                }
            } finally {
                if (requestId == loadRequestId) {
                    _isLoading.value = false
                }
            }
            if (requestId == loadRequestId && _meta.value != null) {
                loadStreams()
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
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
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
        } catch (_: Exception) {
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
        val cacheKey = "$currentType|$currentId|$currentProviderId|$streamId"
        streamCache[cacheKey]?.let { cached ->
            _streams.value = cached
            return
        }
        _streams.value = emptyList()
        streamsJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val providers = try {
                    val withStreams = withTimeoutOrNull(PROVIDER_LOOKUP_TIMEOUT_MS) {
                        sourceManager.getProvidersWithResource("stream", currentType)
                    } ?: emptyList()
                    val candidates = withStreams.ifEmpty { sourceManager.getEnabled() }
                    if (currentProviderId.isNotBlank()) {
                        candidates.sortedBy { if (it.id == currentProviderId) 0 else 1 }
                    } else {
                        candidates
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    sourceManager.getEnabled()
                }
                val collected = LinkedHashMap<String, StreamLink>()
                val lock = Any()
                supervisorScope {
                    providers.forEach { provider ->
                        launch {
                            val result = try {
                                withTimeoutOrNull(STREAM_TIMEOUT_MS) {
                                    sourceManager.getStreams(provider, currentType, streamId)
                                } ?: emptyList()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                emptyList()
                            }
                            if (result.isNotEmpty() && requestId == streamsRequestId) {
                                val snapshot = synchronized(lock) {
                                    result.forEach { link ->
                                        collected.putIfAbsent(link.url ?: link.id, link)
                                    }
                                    collected.values.toList()
                                }
                                _streams.value = snapshot
                            }
                        }
                    }
                }
                if (requestId == streamsRequestId) {
                    val finalSnapshot = synchronized(lock) { collected.values.toList() }
                    if (finalSnapshot.isNotEmpty()) {
                        streamCache[cacheKey] = finalSnapshot
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (requestId == streamsRequestId && _error.value == null) {
                    _error.value = e.message ?: "Failed to load streams"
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
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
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
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    fun downloadStream(stream: StreamLink) {
        viewModelScope.launch {
            val url = stream.url ?: return@launch
            if (stream.sourceType == SourceType.TORRENT) return@launch
            if (url.toHttpUrlOrNull() == null) return@launch
            if (DownloadStorage.isAdaptiveStream(url)) return@launch
            try {
                val meta = _meta.value
                val headerBlock = stream.headers.entries.joinToString("\n") { (key, rawValue) ->
                    val k = key.replace("\r", "").replace("\n", "").trim()
                    val v = rawValue.replace("\r", "").replace("\n", "").trim()
                    "$k:$v"
                }
                val downloadId = UUID.randomUUID().toString()
                val entity = DownloadEntity(
                    id = downloadId,
                    url = url,
                    fileName = DownloadStorage.fileNameFor(
                        rawName = stream.name.ifBlank { meta?.name },
                        url = url,
                        fallback = meta?.name ?: "media",
                        disambiguator = downloadId.take(8),
                    ),
                    mediaId = meta?.id,
                    episodeId = _selectedEpisode.value?.id,
                    headers = headerBlock,
                    totalBytes = stream.sizeBytes ?: 0L,
                    mediaType = meta?.type?.name?.lowercase(),
                    genres = meta?.genres?.joinToString("|").orEmpty(),
                )
                downloadRepository.enqueue(entity)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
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
