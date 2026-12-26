package com.everythingmedia.app.data.repository

import com.everythingmedia.app.data.local.db.AddonDao
import com.everythingmedia.app.data.local.db.AddonEntity
import com.everythingmedia.app.data.local.db.CatalogCacheDao
import com.everythingmedia.app.domain.model.AddonPreset
import com.everythingmedia.app.domain.model.AddonStatus
import com.everythingmedia.app.domain.model.StremioManifest
import com.everythingmedia.app.data.preferences.SettingsRepository
import com.everythingmedia.app.di.AddonClient
import com.everythingmedia.app.source.SourceManager
import com.everythingmedia.app.source.stremio.StremioSourceProvider
import com.everythingmedia.app.util.await
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AddonRepository @Inject constructor(
    private val addonDao: AddonDao,
    private val catalogCacheDao: CatalogCacheDao,
    private val sourceManager: SourceManager,
    @Suppress("unused") private val client: HttpClient,
    @AddonClient private val okHttpClient: OkHttpClient,
    private val json: Json,
    private val settingsRepository: SettingsRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val addons: StateFlow<List<AddonEntity>> = addonDao.getAllAddons()
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _statuses = MutableStateFlow<Map<String, AddonStatus>>(emptyMap())
    val statuses: StateFlow<Map<String, AddonStatus>> = _statuses.asStateFlow()

    init {
        scope.launch {
            combine(addonDao.getAllAddons(), settingsRepository.adultContentEnabled) { list, adultEnabled ->
                list to adultEnabled
            }.collectLatest { (list, adultEnabled) ->
                val skippedAdult = list.filter { addon ->
                    addon.isEnabled && !adultEnabled && isEffectiveAdult(addon)
                }
                if (skippedAdult.isNotEmpty()) {
                    Timber.d(
                        "Addon gate skipped adult addons=%s reason=adultContentEnabled=false",
                        skippedAdult.joinToString(",") { "${it.name}(${it.id})" },
                    )
                }
                val active = list.filter { addon ->
                    addon.isEnabled && (adultEnabled || !isEffectiveAdult(addon))
                }
                sourceManager.setProviders(
                    active.map { StremioSourceProvider.fromAddon(it, client, json) }
                )
                Timber.d(
                    "Addon providers rebuilt adultEnabled=%s active=%d skippedAdult=%d",
                    adultEnabled, active.size, skippedAdult.size,
                )
                // Inspect missing/failed addons concurrently so one slow addon cannot block DB updates or others.
                list.forEach { addon ->
                    val known = _statuses.value[addon.id]
                    if (known == null || (addon.isEnabled && known.error != null)) {
                        launch { inspect(addon) }
                    }
                }
            }
        }
    }

    /** Re-evaluate the persisted manifest so stale `isAdult=false` rows are still gated safely. */
    private fun isEffectiveAdult(addon: AddonEntity): Boolean {
        if (addon.isAdult) return true
        if (addon.manifestJson.isBlank()) return false
        return try {
            AddonManifestInfo.isAdult(json.decodeFromString<StremioManifest>(addon.manifestJson))
        } catch (e: Exception) {
            Timber.w(
                e,
                "Addon manifest cache parse failed addon=%s id=%s url=%s reason=%s",
                addon.name, addon.id, addon.manifestUrl, e.message,
            )
            false
        }
    }

    private val installer: AddonInstaller by lazy {
        AddonInstaller(addonDao, json) { manifestUrl -> fetchManifest(manifestUrl) }
    }

    suspend fun addAddon(rawUrl: String): AddonEntity? = addAddonDetailed(rawUrl).addon

    /** Same validation/error path as custom URLs; presets may force the adult flag on. */
    suspend fun installPreset(preset: AddonPreset): AddonInstallResult =
        addAddonInternal(preset.transportUrl, adultOverride = preset.isAdult)

    suspend fun addAddonDetailed(rawUrl: String): AddonInstallResult =
        addAddonInternal(rawUrl, adultOverride = false)

    private suspend fun addAddonInternal(rawUrl: String, adultOverride: Boolean): AddonInstallResult {
        val result = withContext(Dispatchers.IO) {
            installer.install(rawUrl, adultOverride)
        }
        val addon = result.addon
        if (result.manifest != null && result.errorMessage == null && addon != null) {
            Timber.d(
                "addAddon success addon=%s id=%s URL=%s types=%s adult=%s",
                addon.name, addon.id, addon.manifestUrl, result.manifest.types, addon.isAdult,
            )
            _statuses.update { it + (addon.id to AddonManifestInfo.statusFor(result.manifest)) }
        } else if (addon != null) {
            val message = result.errorMessage ?: "Could not load addon manifest"
            Timber.w(
                "addAddon failed addon=%s URL=%s error=%s",
                addon.name, addon.manifestUrl, message,
            )
            _statuses.update {
                it + (addon.id to AddonStatus(label = message, error = message))
            }
        }
        return result
    }

    fun removeAddon(id: String) = scope.launch {
        addonDao.deleteById(id)
        catalogCacheDao.deleteByAddon(id)
        _statuses.update { it - id }
    }

    fun toggleAddon(addon: AddonEntity) = scope.launch {
        val updated = addon.copy(isEnabled = !addon.isEnabled)
        addonDao.update(updated)
        if (updated.isEnabled && _statuses.value[addon.id]?.error != null) {
            launch { inspect(updated) }
        }
    }

    suspend fun inspect(addon: AddonEntity) {
        withContext(Dispatchers.IO) {
            val fetched = fetchManifest(addon.manifestUrl)
            val manifest = fetched.manifest
            if (manifest != null) {
                val updated = addon.copy(
                    name = manifest.name.ifBlank { addon.name },
                    version = manifest.version,
                    // Preserve an explicit preset/custom adult classification when the
                    // manifest itself omits behaviorHints.adult (e.g. OnlyPorn).
                    isAdult = addon.isAdult || AddonManifestInfo.isAdult(manifest),
                    manifestJson = json.encodeToString(manifest),
                )
                _statuses.update { it + (addon.id to AddonManifestInfo.statusFor(manifest)) }
                if (updated != addon) {
                    addonDao.update(updated)
                }
                Timber.d(
                    "inspect success addon=%s id=%s URL=%s HTTP=%d adult=%s types=%s idPrefixes=%s",
                    updated.name, updated.id, updated.manifestUrl, fetched.httpStatus,
                    updated.isAdult, manifest.types, manifest.idPrefixes,
                )
            } else {
                val message = fetched.errorMessage ?: "Could not load addon manifest"
                Timber.w(
                    "inspect failed addon=%s URL=%s HTTP=%d error=%s",
                    addon.name, addon.manifestUrl, fetched.httpStatus, message,
                )
                _statuses.update {
                    it + (addon.id to AddonStatus(
                        label = message,
                        error = message,
                    ))
                }
            }
        }
    }

    private suspend fun fetchManifest(manifestUrl: String): ManifestFetchResult {
        return try {
            val request = Request.Builder()
                .url(manifestUrl)
                .header("Accept", "application/json")
                .build()
            okHttpClient.newCall(request).await().use { response ->
                val status = response.code
                val encoding = response.header("Content-Encoding")
                if (!response.isSuccessful) {
                    Timber.w(
                        "Manifest fetch failed URL=%s HTTP=%d contentEncoding=%s",
                        manifestUrl, status, encoding,
                    )
                    return ManifestFetchResult(
                        manifest = null,
                        httpStatus = status,
                        contentEncoding = encoding,
                        errorMessage = "Could not load addon (HTTP $status)",
                    )
                }
                val raw = response.body?.charStream()?.use { it.readText() } ?: ""
                val body = stripBom(raw)
                try {
                    val manifest = json.decodeFromString<StremioManifest>(body)
                    ManifestFetchResult(manifest, status, encoding, null)
                } catch (e: Exception) {
                    Timber.w(
                        e,
                        "Manifest JSON parse failed URL=%s HTTP=%d contentEncoding=%s reason=%s",
                        manifestUrl, status, encoding, e.message,
                    )
                    ManifestFetchResult(
                        manifest = null,
                        httpStatus = status,
                        contentEncoding = encoding,
                        errorMessage = "Invalid addon manifest",
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(
                e,
                "Manifest network failed URL=%s HTTP=0 reason=%s",
                manifestUrl, e.message,
            )
            ManifestFetchResult(
                manifest = null,
                httpStatus = 0,
                contentEncoding = null,
                errorMessage = "Could not reach addon server",
            )
        }
    }

    fun normalizeUrl(rawUrl: String): Pair<String, String> = AddonUrls.normalize(rawUrl)

    private fun stripBom(text: String): String {
        return if (text.startsWith("\uFEFF")) text.substring(1) else text
    }

}
