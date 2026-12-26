package com.everythingmedia.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.everythingmedia.app.data.connectivity.NetworkMonitor
import com.everythingmedia.app.data.local.db.AddonDao
import com.everythingmedia.app.data.local.db.AddonEntity
import com.everythingmedia.app.data.local.db.CatalogCacheDao
import com.everythingmedia.app.data.local.db.CatalogCacheEntity
import com.everythingmedia.app.data.local.db.LibraryDao
import com.everythingmedia.app.data.local.db.LibraryEntity
import com.everythingmedia.app.data.local.db.WatchProgressDao
import com.everythingmedia.app.data.local.db.WatchProgressEntity
import com.everythingmedia.app.data.preferences.SettingsRepository
import com.everythingmedia.app.domain.model.CachedCatalogRow
import com.everythingmedia.app.domain.model.Catalog
import com.everythingmedia.app.domain.model.CatalogRow
import com.everythingmedia.app.domain.model.MediaItem
import com.everythingmedia.app.domain.model.MediaType
import com.everythingmedia.app.source.SourceManager
import com.everythingmedia.app.source.SourceProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val sourceManager: SourceManager,
    private val addonDao: AddonDao,
    private val watchProgressDao: WatchProgressDao,
    private val libraryDao: LibraryDao,
    private val catalogCacheDao: CatalogCacheDao,
    private val json: Json,
    private val settingsRepository: SettingsRepository,
    val networkMonitor: NetworkMonitor,
) : ViewModel() {

    val continueWatching: Flow<List<WatchProgressEntity>> = combine(
        watchProgressDao.getRecent(),
        settingsRepository.showAdultContent,
    ) { recent, showAdult ->
        recent.filter { item ->
            item.mediaType.isNotBlank() &&
                (showAdult || !item.mediaType.equals("adult", ignoreCase = true))
        }
    }

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _isInitialized = MutableStateFlow(false)
    val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    private val _catalogRows = MutableStateFlow<List<CatalogRow>>(emptyList())
    val catalogRows: StateFlow<List<CatalogRow>> = _catalogRows.asStateFlow()

    private val _installedAddons = MutableStateFlow<List<AddonEntity>>(emptyList())
    val installedAddons: StateFlow<List<AddonEntity>> = _installedAddons.asStateFlow()

    val showWelcome: StateFlow<Boolean> = combine(_isInitialized, _installedAddons) { init, addons ->
        init && addons.isEmpty()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val isOnline: StateFlow<Boolean> = networkMonitor.isOnline

    private var refreshJob: Job? = null
    @Volatile
    private var addonsLoaded = false
    @Volatile
    private var adultContentEnabled = false

    init {
        viewModelScope.launch {
            combine(addonDao.getAllAddons(), settingsRepository.showAdultContent) { list, showAdult ->
                list to showAdult
            }.collect { (list, showAdult) ->
                adultContentEnabled = showAdult
                _installedAddons.value = list.filter { showAdult || !it.isAdult }
                addonsLoaded = true
                pruneForAddons(list, showAdult)
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            // Stale-while-revalidate: render cached rows immediately, before any network call.
            // Check the adult-content setting and current addon list first so hidden/removed
            // addons never flash cached rows on cold start.
            var cachedShowAdult = adultContentEnabled
            val cached = try {
                val showAdult = settingsRepository.showAdultContent.first()
                cachedShowAdult = showAdult
                val addons = addonDao.getAllAddons().first()
                val visibleIds = addons
                    .filter { it.isEnabled && (showAdult || !it.isAdult) }
                    .map { it.id }
                    .toSet()
                catalogCacheDao.getAllOnce()
                    .mapNotNull { entity -> decodeCachedRow(entity, showAdult) }
                    .filter { row -> row.catalog?.addonId in visibleIds }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            if (cached.isNotEmpty()) {
                mergeRows(cached, cachedShowAdult)
            }
            _isLoading.value = false
            _isInitialized.value = true

            // Network refreshes happen in the background and merge rows as they arrive.
            sourceManager.providers.collect { providers ->
                refresh(providers)
            }
        }
    }

    private fun decodeCachedRow(entity: CatalogCacheEntity, showAdult: Boolean): CatalogRow? {
        return try {
            val cached = json.decodeFromString<CachedCatalogRow>(entity.payload)
            val catalogType = cached.type.ifBlank { entity.type }
            if (!showAdult && isAdultCatalogType(catalogType)) return null
            val items = if (showAdult) {
                cached.items
            } else {
                cached.items.filter { it.type != MediaType.ADULT }
            }
            if (items.isEmpty()) return null
            val catalog = Catalog(
                id = cached.catalogId.ifBlank { entity.catalogId },
                name = cached.catalogName.ifBlank { cached.title.substringAfter(" \u00b7 ", cached.title) },
                type = catalogType,
                addonId = cached.addonId.ifBlank { entity.addonId },
            )
            CatalogRow(
                title = cached.title.ifBlank { entity.title },
                items = items,
                providerName = cached.providerName.ifBlank { entity.providerName },
                catalog = catalog,
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun refresh(providers: List<SourceProvider>) {
        refreshJob?.cancel()
        val enabled = providers.filter { it.isEnabled }
        if (addonsLoaded && enabled.isNotEmpty()) {
            // Drop rows for addons that were removed/disabled so stale cache never lingers on Home.
            val enabledIds = enabled.map { it.id }.toSet()
            _catalogRows.update { rows ->
                rows.mapNotNull { row ->
                    val addonId = row.catalog?.addonId
                    if (addonId != null && addonId !in enabledIds) return@mapNotNull null
                    filterRowForAdult(row, adultContentEnabled)
                }
            }
        }
        refreshJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                coroutineScope {
                    enabled.forEach { provider ->
                        launch {
                            val catalogs = withCatalogTimeout(emptyList()) {
                                provider.getCatalogs()
                            }
                            catalogs.forEach { catalog ->
                                if (isSearchOnlyCatalog(catalog)) return@forEach
                                launch {
                                    refreshCatalog(provider, catalog)
                                }
                            }
                        }
                    }
                }
            } finally {
                _isLoading.value = false
                _isInitialized.value = true
            }
        }
    }

    /** Re-runs catalog refresh for the current enabled providers (Retry / OfflineBanner). */
    fun refresh() {
        val providers = sourceManager.getEnabled()
        if (providers.isEmpty()) {
            _isLoading.value = false
            _isInitialized.value = true
            return
        }
        if (_catalogRows.value.isEmpty()) {
            _isLoading.value = true
        }
        refresh(providers)
    }

    private fun pruneForAddons(addons: List<AddonEntity>, showAdult: Boolean) {
        val visibleIds = addons
            .filter { it.isEnabled && (showAdult || !it.isAdult) }
            .map { it.id }
            .toSet()
        _catalogRows.update { rows ->
            rows.mapNotNull { row ->
                val addonId = row.catalog?.addonId
                if (addonId != null && addonId !in visibleIds) return@mapNotNull null
                filterRowForAdult(row, showAdult)
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                catalogCacheDao.getAllOnce().forEach { entity ->
                    val hiddenAddon = entity.addonId !in visibleIds
                    val hiddenAdultCatalog = !showAdult && isAdultCatalogType(entity.type)
                    if (hiddenAddon || hiddenAdultCatalog) {
                        catalogCacheDao.delete(entity.addonId, entity.catalogId, entity.type)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    private fun isSearchOnlyCatalog(catalog: Catalog): Boolean =
        catalog.extra.any { it.name.equals("search", ignoreCase = true) && it.isRequired }

    private suspend fun refreshCatalog(provider: SourceProvider, catalog: Catalog) {
        if (!adultContentEnabled && isAdultCatalogType(catalog.type)) return
        val items = withCatalogTimeout(emptyList()) {
            sourceManager.getCatalogItems(provider, catalog)
        }
        val visibleItems = if (adultContentEnabled) {
            items
        } else {
            items.filter { it.type != MediaType.ADULT }
        }
        if (visibleItems.isEmpty()) return

        val normalizedCatalog = catalog.copy(addonId = provider.id)
        val row = CatalogRow(
            title = "${provider.name} \u00b7 ${catalog.name}",
            items = visibleItems,
            providerName = provider.name,
            catalog = normalizedCatalog,
        )
        // Merge immediately so rows stream into Home as each catalog finishes.
        mergeRow(row)
        if (adultContentEnabled || !isAdultCatalogType(catalog.type)) {
            persistCatalogRow(provider, normalizedCatalog, row)
        }
    }

    private suspend fun persistCatalogRow(provider: SourceProvider, catalog: Catalog, row: CatalogRow) {
        try {
            val now = System.currentTimeMillis()
            val cached = CachedCatalogRow(
                addonId = provider.id,
                catalogId = catalog.id,
                type = catalog.type,
                title = row.title,
                providerName = row.providerName,
                catalogName = catalog.name,
                items = row.items,
                updatedAt = now,
            )
            catalogCacheDao.upsert(
                CatalogCacheEntity(
                    addonId = provider.id,
                    catalogId = catalog.id,
                    type = catalog.type,
                    title = row.title,
                    providerName = row.providerName,
                    payload = json.encodeToString(cached),
                    updatedAt = now,
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private fun mergeRow(row: CatalogRow) = mergeRows(listOf(row))

    private fun mergeRows(rows: List<CatalogRow>, showAdult: Boolean = adultContentEnabled) {
        if (rows.isEmpty()) return
        val filtered = rows.mapNotNull { row -> filterRowForAdult(row, showAdult) }
        if (filtered.isEmpty()) return
        _catalogRows.update { current ->
            val merged = current.toMutableList()
            // Single index pass: previously every incoming row linearly scanned the existing
            // list while rebuilding each row key for every comparison (O(n*m) string work).
            val indexByKey = HashMap<String, Int>(current.size * 2)
            current.forEachIndexed { index, row -> indexByKey[rowKey(row)] = index }
            filtered.forEach { row ->
                val key = rowKey(row)
                val existingIndex = indexByKey[key]
                if (existingIndex != null) {
                    merged[existingIndex] = row
                } else {
                    indexByKey[key] = merged.size
                    merged.add(row)
                }
            }
            merged.toList()
        }
    }

    private fun filterRowForAdult(row: CatalogRow, showAdult: Boolean): CatalogRow? {
        if (!showAdult && row.catalog?.type?.let { isAdultCatalogType(it) } == true) return null
        if (showAdult) return row
        val filteredItems = row.items.filter { it.type != MediaType.ADULT }
        if (filteredItems.isEmpty()) return null
        return if (filteredItems.size == row.items.size) row else row.copy(items = filteredItems)
    }

    private fun rowKey(row: CatalogRow): String {
        val catalog = row.catalog
        return if (catalog != null) {
            "catalog:${catalog.addonId}:${catalog.type}:${catalog.id}"
        } else {
            "title:${row.title}"
        }
    }

    private suspend fun <T> withCatalogTimeout(defaultValue: T, block: suspend () -> T): T {
        return withTimeoutOrNull(CATALOG_TIMEOUT_MS) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                defaultValue
            }
        } ?: defaultValue
    }

    fun addToLibrary(item: MediaItem) {
        viewModelScope.launch {
            libraryDao.insert(
                LibraryEntity(
                    id = item.id,
                    mediaId = item.id,
                    type = item.type.name,
                    name = item.name,
                    poster = item.poster,
                    providerId = item.providerId,
                )
            )
        }
    }

    private fun isAdultCatalogType(type: String): Boolean =
        type.trim().lowercase() in ADULT_CATALOG_TYPES

    companion object {
        private const val CATALOG_TIMEOUT_MS = 5_000L
        private val ADULT_CATALOG_TYPES = setOf("adult", "xxx", "nsfw", "porn")
    }
}
