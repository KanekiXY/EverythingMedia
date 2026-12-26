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
import com.everythingmedia.app.domain.model.HomeCatalogPolicy
import com.everythingmedia.app.domain.model.MediaItem
import com.everythingmedia.app.domain.model.MediaTypeNormalizer
import com.everythingmedia.app.domain.model.StremioManifest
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

    private val _allCatalogRows = MutableStateFlow<List<CatalogRow>>(emptyList())
    private val _catalogRows = MutableStateFlow<List<CatalogRow>>(emptyList())
    val catalogRows: StateFlow<List<CatalogRow>> = _catalogRows.asStateFlow()

    private val _installedAddons = MutableStateFlow<List<AddonEntity>>(emptyList())
    val installedAddons: StateFlow<List<AddonEntity>> = _installedAddons.asStateFlow()

    val showWelcome: StateFlow<Boolean> = combine(_isInitialized, _installedAddons) { init, addons ->
        init && addons.isEmpty()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val isOnline: StateFlow<Boolean> = networkMonitor.isOnline

    private var refreshJob: Job? = null
    private val orderLock = Any()
    private val addonOrder = HashMap<String, Int>()
    private val catalogOrder = HashMap<String, Int>()

    @Volatile
    private var adultContentEnabled = true
    @Volatile
    private var hiddenCatalogKeys: Set<String> = emptySet()
    @Volatile
    private var visibleAddonIds: Set<String> = emptySet()
    private var lastHiddenKeys: Set<String>? = null
    private var lastAddonIds: Set<String>? = null

    init {
        viewModelScope.launch {
            combine(
                addonDao.getAllAddons(),
                settingsRepository.showAdultContent,
                settingsRepository.hiddenHomeCatalogs,
            ) { addons, showAdult, hidden -> Triple(addons, showAdult, hidden) }
                .collect { (addons, showAdult, hidden) ->
                    val previousHidden = lastHiddenKeys
                    val newlyVisible = previousHidden?.let { it - hidden } ?: emptySet()
                    lastHiddenKeys = hidden
                    adultContentEnabled = showAdult
                    hiddenCatalogKeys = hidden
                    updateOrder(addons)
                    _installedAddons.value = addons.filter { showAdult || !it.isAdult }
                    visibleAddonIds = addons
                        .filter { it.isEnabled && (showAdult || !it.isAdult) }
                        .map { it.id }
                        .toSet()
                    pruneForAddons(addons)
                    publishVisibleRows()
                    if (newlyVisible.isNotEmpty()) {
                        val providers = sourceManager.getEnabled()
                        if (providers.isNotEmpty()) refresh(providers)
                    }
                }
        }
        viewModelScope.launch(Dispatchers.IO) {
            // Stale-while-revalidate: render cached rows immediately, before any network call.
            // Cache stores the full addon result; adult/catalog visibility is presentation-only.
            val cached = try {
                val showAdult = settingsRepository.showAdultContent.first()
                val hidden = settingsRepository.hiddenHomeCatalogs.first()
                val addons = addonDao.getAllAddons().first()
                adultContentEnabled = showAdult
                hiddenCatalogKeys = hidden
                visibleAddonIds = addons
                    .filter { it.isEnabled && (showAdult || !it.isAdult) }
                    .map { it.id }
                    .toSet()
                updateOrder(addons)
                val enabledIds = addons.filter { it.isEnabled }.map { it.id }.toSet()
                catalogCacheDao.getAllOnce()
                    .filter { it.addonId in enabledIds }
                    .mapNotNull { entity -> decodeCachedRow(entity) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            if (cached.isNotEmpty()) {
                mergeRows(cached)
            }
            _isLoading.value = false
            _isInitialized.value = true

            // Network refreshes happen in the background and merge rows as they arrive.
            sourceManager.providers.collect { providers ->
                refresh(providers)
            }
        }
    }

    private fun decodeCachedRow(entity: CatalogCacheEntity): CatalogRow? {
        return try {
            val cached = json.decodeFromString<CachedCatalogRow>(entity.payload)
            val catalogType = cached.type.ifBlank { entity.type }
            if (cached.items.isEmpty()) return null
            val catalog = Catalog(
                id = cached.catalogId.ifBlank { entity.catalogId },
                name = cached.catalogName.ifBlank { cached.title.substringAfter(" \u00b7 ", cached.title) },
                type = catalogType,
                addonId = cached.addonId.ifBlank { entity.addonId },
                genres = cached.catalogGenres,
                isAdult = cached.catalogIsAdult || MediaTypeNormalizer.isAdultType(catalogType),
            )
            CatalogRow(
                title = cached.title.ifBlank { entity.title },
                items = cached.items,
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
        refreshJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                coroutineScope {
                    enabled.forEach { provider ->
                        launch {
                            val catalogs = withCatalogTimeout(emptyList()) {
                                provider.getCatalogs()
                            }
                            updateCatalogOrder(provider.id, catalogs)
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

    private fun updateOrder(addons: List<AddonEntity>) {
        synchronized(orderLock) {
            addonOrder.clear()
            catalogOrder.clear()
            addons.forEachIndexed { index, addon ->
                addonOrder[addon.id] = index
                if (addon.manifestJson.isNotBlank()) {
                    val manifest = try {
                        json.decodeFromString<StremioManifest>(addon.manifestJson)
                    } catch (_: Exception) {
                        null
                    }
                    manifest?.catalogs?.forEachIndexed { catalogIndex, catalog ->
                        catalogOrder[HomeCatalogPolicy.key(addon.id, catalog.type, catalog.id)] = catalogIndex
                    }
                }
            }
        }
    }

    private fun updateCatalogOrder(addonId: String, catalogs: List<Catalog>) {
        synchronized(orderLock) {
            catalogs.forEachIndexed { index, catalog ->
                val key = HomeCatalogPolicy.key(addonId, catalog.type, catalog.id)
                if (key !in catalogOrder) catalogOrder[key] = index
            }
        }
    }

    private fun pruneForAddons(addons: List<AddonEntity>) {
        val allIds = addons.map { it.id }.toSet()
        val enabledIds = addons.filter { it.isEnabled }.map { it.id }.toSet()
        _allCatalogRows.update { rows ->
            rows.filter { row ->
                val addonId = row.catalog?.addonId
                addonId == null || addonId in enabledIds
            }
        }
        if (lastAddonIds == allIds) return
        lastAddonIds = allIds
        viewModelScope.launch(Dispatchers.IO) {
            try {
                catalogCacheDao.getAllOnce().forEach { entity ->
                    if (entity.addonId !in allIds) {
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
        // Fetch every catalog regardless of the current presentation toggles so toggling a
        // catalog/adult preference updates Home immediately from cached data.
        val items = withCatalogTimeout(emptyList()) {
            sourceManager.getCatalogItems(provider, catalog)
        }
        if (items.isEmpty()) return

        val normalizedCatalog = catalog.copy(
            addonId = provider.id,
            isAdult = catalog.isAdult || provider.isAdult,
        )
        val row = CatalogRow(
            title = "${provider.name} \u00b7 ${catalog.name}",
            items = items,
            providerName = provider.name,
            catalog = normalizedCatalog,
        )
        // Merge immediately so rows stream into Home as each catalog finishes.
        mergeRow(row)
        persistCatalogRow(provider, normalizedCatalog, row)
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
                catalogGenres = catalog.genres,
                catalogIsAdult = catalog.isAdult,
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

    private fun mergeRows(rows: List<CatalogRow>) {
        if (rows.isEmpty()) return
        _allCatalogRows.update { current ->
            val merged = current.toMutableList()
            val indexByKey = HashMap<String, Int>(current.size * 2)
            current.forEachIndexed { index, row -> indexByKey[rowKey(row)] = index }
            rows.forEach { row ->
                val key = rowKey(row)
                val existingIndex = indexByKey[key]
                if (existingIndex != null) {
                    merged[existingIndex] = row
                } else {
                    indexByKey[key] = merged.size
                    merged.add(row)
                }
            }
            merged.sortedWith(rowComparator)
        }
        publishVisibleRows()
    }

    private val rowComparator = Comparator<CatalogRow> { a, b ->
        val aCatalog = a.catalog
        val bCatalog = b.catalog
        val (aAddonOrder, bAddonOrder) = synchronized(orderLock) {
            val aAddon = aCatalog?.let { addonOrder[it.addonId] } ?: Int.MAX_VALUE
            val bAddon = bCatalog?.let { addonOrder[it.addonId] } ?: Int.MAX_VALUE
            aAddon to bAddon
        }
        if (aAddonOrder != bAddonOrder) return@Comparator aAddonOrder.compareTo(bAddonOrder)
        val (aCatalogOrder, bCatalogOrder) = synchronized(orderLock) {
            val aCat = aCatalog?.let { catalogOrder[HomeCatalogPolicy.key(it)] } ?: Int.MAX_VALUE
            val bCat = bCatalog?.let { catalogOrder[HomeCatalogPolicy.key(it)] } ?: Int.MAX_VALUE
            aCat to bCat
        }
        if (aCatalogOrder != bCatalogOrder) return@Comparator aCatalogOrder.compareTo(bCatalogOrder)
        rowKey(a).compareTo(rowKey(b))
    }

    private fun publishVisibleRows() {
        _catalogRows.value = HomeCatalogPolicy.filterRows(
            rows = _allCatalogRows.value,
            hiddenKeys = hiddenCatalogKeys,
            showAdult = adultContentEnabled,
            visibleAddonIds = visibleAddonIds,
        )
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

    companion object {
        private const val CATALOG_TIMEOUT_MS = 5_000L
    }
}
