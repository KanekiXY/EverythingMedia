package com.everythingmedia.app.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.everythingmedia.app.data.connectivity.NetworkMonitor
import com.everythingmedia.app.data.preferences.SettingsRepository
import com.everythingmedia.app.domain.model.MediaItem
import com.everythingmedia.app.domain.model.MediaType
import com.everythingmedia.app.domain.model.SearchResultPolicy
import com.everythingmedia.app.source.ProviderAccessPolicy
import com.everythingmedia.app.source.SourceManager
import com.everythingmedia.app.source.StreamResolution
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val sourceManager: SourceManager,
    private val settingsRepository: SettingsRepository,
    val networkMonitor: NetworkMonitor,
) : ViewModel() {

    val isOnline = networkMonitor.isOnline

    /** Canonical NSFW preference; toggling it re-runs search and refreshes results immediately. */
    val adultContentEnabled: StateFlow<Boolean> = settingsRepository.adultContentEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    /** Legacy/UI alias for [adultContentEnabled]. */
    val showAdultContent: StateFlow<Boolean> get() = adultContentEnabled

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _typeFilter = MutableStateFlow<MediaType?>(null)
    val typeFilter: StateFlow<MediaType?> = _typeFilter.asStateFlow()

    private val _results = MutableStateFlow<List<MediaItem>>(emptyList())
    val results: StateFlow<List<MediaItem>> = _results.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private val _completedSources = MutableStateFlow(0)
    val completedSources: StateFlow<Int> = _completedSources.asStateFlow()

    private val _totalSources = MutableStateFlow(0)
    val totalSources: StateFlow<Int> = _totalSources.asStateFlow()

    private val cacheLock = Any()
    private val cache = LinkedHashMap<String, Pair<Long, List<MediaItem>>>()
    private var searchJob: Job? = null
    private var searchGeneration = 0L

    init {
        // React to the NSFW preference changing while a search screen is alive.
        viewModelScope.launch {
            settingsRepository.adultContentEnabled
                .drop(1)
                .collect { enabled ->
                    if (!enabled && _typeFilter.value == MediaType.ADULT) {
                        _typeFilter.value = null
                    }
                    if (!enabled) {
                        _results.update { items -> items.filterNot { it.isAdultContent } }
                    }
                    if (_query.value.trim().length >= 2) {
                        scheduleSearch(debounceMs = 0L, force = true)
                    }
                }
        }
    }

    /** Toggles the canonical NSFW preference from the Search screen without restarting. */
    fun setAdultContentEnabled(enabled: Boolean) {
        if (adultContentEnabled.value == enabled) return
        viewModelScope.launch {
            try {
                settingsRepository.setAdultContentEnabled(enabled)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Search adult preference update failed enabled=%s", enabled)
            }
        }
    }

    fun setQuery(q: String) {
        if (_query.value == q) return
        _query.value = q
        scheduleSearch()
    }

    fun setTypeFilter(t: MediaType?) {
        if (_typeFilter.value == t) return
        _typeFilter.value = t
        scheduleSearch()
    }

    /** Bypasses the in-memory cache and re-runs the search immediately. */
    fun retry() {
        synchronized(cacheLock) { cache.clear() }
        scheduleSearch(debounceMs = 0L, force = true)
    }

    private fun scheduleSearch(debounceMs: Long = 350L, force: Boolean = false) {
        searchJob?.cancel()
        val generation = ++searchGeneration
        val querySnapshot = _query.value
        val typeSnapshot = _typeFilter.value
        searchJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            runSearch(querySnapshot, typeSnapshot, generation, force)
        }
    }

    private suspend fun runSearch(
        query: String,
        type: MediaType?,
        generation: Long,
        force: Boolean,
    ) {
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            if (generation == searchGeneration) {
                _results.value = emptyList()
                _isSearching.value = false
                _completedSources.value = 0
                _totalSources.value = 0
            }
            return
        }

        val showAdult = try {
            settingsRepository.adultContentEnabled.first()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Search adult preference read failed; defaulting to enabled")
            true
        }
        val allEnabled = sourceManager.getEnabled()
        val providers = ProviderAccessPolicy.filterProviders(allEnabled, showAdult)
        val skippedAdult = ProviderAccessPolicy.skippedAdultProviders(allEnabled, showAdult)
        if (skippedAdult.isNotEmpty()) {
            Timber.d(
                "Search provider gate skipped adult addons=%s query=\"%s\" type=%s reason=adultContentEnabled=false",
                skippedAdult.joinToString(",") { "${it.name}(${it.id})" }, trimmed, type,
            )
        }
        val providerKey = StreamResolution.setSignature(providers.map { it.id })
        val typeRequest = type?.name?.lowercase(Locale.ROOT)
        val cacheKey = "$providerKey|$trimmed|${type?.name.orEmpty()}|$showAdult"
        if (!force) {
            val cached = synchronized(cacheLock) {
                cache[cacheKey]?.takeIf { System.currentTimeMillis() - it.first < CACHE_TTL_MS }
            }
            if (cached != null) {
                if (generation == searchGeneration) {
                    _results.value = cached.second
                    _totalSources.value = providers.size
                    _completedSources.value = providers.size
                    _isSearching.value = false
                    Timber.d(
                        "Search cache hit query=\"%s\" type=%s showAdult=%s providers=%d results=%d",
                        trimmed, type, showAdult, providers.size, cached.second.size,
                    )
                }
                return
            }
        }

        if (generation != searchGeneration) return
        Timber.d(
            "Search start query=\"%s\" type=%s showAdult=%s providers=%s",
            trimmed, type, showAdult,
            providers.joinToString(",") { "${it.name}(${it.id})" },
        )
        _totalSources.value = providers.size
        _completedSources.value = 0
        _isSearching.value = true
        _results.value = emptyList()
        if (providers.isEmpty() || (type == MediaType.ADULT && !showAdult)) {
            _isSearching.value = false
            return
        }

        val dedup = LinkedHashMap<String, MediaItem>()
        val mutex = Mutex()
        var rawTotal = 0
        var adultTotal = 0
        try {
            supervisorScope {
                providers.forEach { provider ->
                    launch(Dispatchers.IO) {
                        val items = try {
                            val result = withTimeoutOrNull(PROVIDER_TIMEOUT_MS) {
                                provider.search(trimmed, typeRequest)
                            }
                            if (result == null) {
                                Timber.w(
                                    "Search provider timeout addon=%s id=%s query=\"%s\" type=%s timeoutMs=%d",
                                    provider.name, provider.id, trimmed, typeRequest, PROVIDER_TIMEOUT_MS,
                                )
                                emptyList()
                            } else {
                                result
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Timber.w(
                                e,
                                "Search provider failed addon=%s id=%s query=\"%s\" type=%s reason=%s",
                                provider.name, provider.id, trimmed, typeRequest, e.message,
                            )
                            emptyList()
                        }
                        if (generation != searchGeneration) return@launch
                        val providerAdult = items.count { it.isAdultContent }
                        val (snapshot, postFilterCount) = mutex.withLock {
                            rawTotal += items.size
                            adultTotal += providerAdult
                            val accepted = items.count { SearchResultPolicy.matchesAdult(it, showAdult) }
                            items.forEach { item ->
                                if (SearchResultPolicy.matchesAdult(item, showAdult)) {
                                    SearchResultPolicy.add(dedup, item)
                                }
                            }
                            val filtered = SearchResultPolicy.filter(dedup.values, type, showAdult = showAdult)
                            filtered to accepted
                        }
                        Timber.d(
                            "Search provider done addon=%s id=%s query=\"%s\" type=%s raw=%d adult=%d accepted=%d merged=%d postFilter=%d",
                            provider.name, provider.id, trimmed, typeRequest, items.size, providerAdult,
                            postFilterCount, dedup.size, snapshot.size,
                        )
                        if (generation == searchGeneration) {
                            _results.value = snapshot
                            _completedSources.update { it + 1 }
                        }
                    }
                }
            }
            if (generation == searchGeneration) {
                val finalSnapshot = _results.value
                Timber.d(
                    "Search finished query=\"%s\" type=%s showAdult=%s providers=%d raw=%d adult=%d postFilter=%d",
                    trimmed, type, showAdult, providers.size, rawTotal, adultTotal, finalSnapshot.size,
                )
                synchronized(cacheLock) {
                    cache[cacheKey] = System.currentTimeMillis() to finalSnapshot
                    trimCacheLocked()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Provider failures are already isolated per provider; keep last partial results.
            Timber.w(
                e,
                "Search aggregation failed query=\"%s\" type=%s completed=%d/%d reason=%s",
                trimmed, type, _completedSources.value, providers.size, e.message,
            )
        } finally {
            if (generation == searchGeneration) {
                _isSearching.value = false
            }
        }
    }

    private fun trimCacheLocked() {
        while (cache.size > MAX_CACHE_ENTRIES) {
            val oldestKey = cache.minByOrNull { it.value.first }?.key ?: break
            cache.remove(oldestKey)
        }
        val now = System.currentTimeMillis()
        val expired = cache.filterValues { now - it.first >= CACHE_TTL_MS }.keys.toList()
        expired.forEach { cache.remove(it) }
    }

    companion object {
        private const val CACHE_TTL_MS = 5 * 60 * 1000L
        private const val MAX_CACHE_ENTRIES = 20
        private const val PROVIDER_TIMEOUT_MS = 6_000L
    }
}
