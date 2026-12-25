package com.everythingmedia.app.data.repository

import com.everythingmedia.app.BuildConfig
import com.everythingmedia.app.data.local.db.AddonDao
import com.everythingmedia.app.data.local.db.AddonEntity
import com.everythingmedia.app.data.local.db.CatalogCacheDao
import com.everythingmedia.app.domain.model.AddonStatus
import com.everythingmedia.app.data.preferences.SettingsRepository
import com.everythingmedia.app.domain.model.StremioManifest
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
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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
    private val okHttpClient: OkHttpClient,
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
            combine(addonDao.getAllAddons(), settingsRepository.showAdultContent) { list, showAdult ->
                list to showAdult
            }.collectLatest { (list, showAdult) ->
                sourceManager.setProviders(
                    list.filter { it.isEnabled && (showAdult || !it.isAdult) }
                        .map { StremioSourceProvider.fromAddon(it, client, json) }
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

    suspend fun addAddon(rawUrl: String): AddonEntity? {
        val normalized = try {
            normalizeUrl(rawUrl)
        } catch (_: Exception) {
            return null
        }
        val (manifestUrl, baseUrl) = normalized
        return withContext(Dispatchers.IO) {
            val fetched = fetchManifest(manifestUrl)
            val manifest = fetched.manifest
            if (manifest != null) {
                val entity = AddonEntity(
                    id = baseUrl,
                    name = manifest.name.ifBlank { "Addon" },
                    manifestUrl = manifestUrl,
                    baseUrl = baseUrl,
                    version = manifest.version,
                    isEnabled = true,
                    isAdult = manifestIsAdult(manifest),
                    priority = 0,
                )
                addonDao.insert(entity)
                _statuses.update { it + (entity.id to statusFor(manifest)) }
                entity
            } else {
                val message = fetched.errorMessage ?: "Could not load addon manifest"
                if (BuildConfig.DEBUG) {
                    Timber.w(
                        "addAddon failed HTTP=%d encoding=%s url=%s",
                        fetched.httpStatus, fetched.contentEncoding, manifestUrl,
                    )
                }
                val entity = AddonEntity(
                    id = baseUrl,
                    name = baseUrl.toHttpUrlOrNull()?.host ?: "Addon",
                    manifestUrl = manifestUrl,
                    baseUrl = baseUrl,
                    isEnabled = false,
                    priority = 0,
                )
                addonDao.insert(entity)
                _statuses.update {
                    it + (entity.id to AddonStatus(
                        label = message,
                        error = message,
                    ))
                }
                entity
            }
        }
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
                _statuses.update { it + (addon.id to statusFor(manifest)) }
            } else {
                val message = fetched.errorMessage ?: "Could not load addon manifest"
                if (BuildConfig.DEBUG) {
                    Timber.w(
                        "inspect failed HTTP=%d encoding=%s url=%s",
                        fetched.httpStatus, fetched.contentEncoding, addon.manifestUrl,
                    )
                }
                _statuses.update {
                    it + (addon.id to AddonStatus(
                        label = message,
                        error = message,
                    ))
                }
            }
        }
    }

    private fun manifestIsAdult(manifest: StremioManifest): Boolean =
        manifest.behaviorHints?.adult == true ||
            manifest.catalogs.any { it.type.trim().lowercase() in ADULT_CATALOG_TYPES }

    private fun statusFor(manifest: StremioManifest): AddonStatus {
        val resources = manifest.resources.map { it.name }.distinct()
        val count = manifest.catalogs.size
        val label = when {
            count > 0 -> "Connected \u00b7 $count catalogs"
            resources.contains("stream") -> "Stream provider only"
            else -> "Connected"
        }
        return AddonStatus(
            label = label,
            catalogCount = count,
            hasStreams = resources.contains("stream"),
            hasMeta = resources.contains("meta"),
        )
    }

    private suspend fun fetchManifest(manifestUrl: String): ManifestFetch {
        return try {
            val request = Request.Builder()
                .url(manifestUrl)
                .header("Accept", "application/json")
                .build()
            okHttpClient.newCall(request).await().use { response ->
                val status = response.code
                val encoding = response.header("Content-Encoding")
                if (!response.isSuccessful) {
                    return ManifestFetch(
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
                    ManifestFetch(manifest, status, encoding, null)
                } catch (_: Exception) {
                    ManifestFetch(
                        manifest = null,
                        httpStatus = status,
                        contentEncoding = encoding,
                        errorMessage = "Invalid addon manifest",
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ManifestFetch(
                manifest = null,
                httpStatus = 0,
                contentEncoding = null,
                errorMessage = "Could not reach addon server",
            )
        }
    }

    fun normalizeUrl(rawUrl: String): Pair<String, String> {
        var clean = rawUrl.trim()
        if (clean.isEmpty()) throw IllegalArgumentException("Addon URL is empty")
        clean = clean.trimEnd('/')
        val lower = clean.lowercase()
        val manifestSuffix = "/manifest.json"
        val base = when {
            lower.endsWith(manifestSuffix) -> clean.substring(0, clean.length - manifestSuffix.length).trimEnd('/')
            lower.endsWith("manifest.json") -> clean.substring(0, clean.length - "manifest.json".length).trimEnd('/')
            else -> clean
        }
        if (base.isBlank()) throw IllegalArgumentException("Invalid addon URL")
        val parsedBase = base.toHttpUrlOrNull() ?: throw IllegalArgumentException("Addon URL must be http(s)")
        if (parsedBase.host.isBlank()) throw IllegalArgumentException("Invalid addon URL")
        val canonicalBase = parsedBase.toString().trimEnd('/')
        val canonicalManifest = "$canonicalBase/manifest.json"
        return canonicalManifest to canonicalBase
    }

    private fun stripBom(text: String): String {
        return if (text.startsWith("\uFEFF")) text.substring(1) else text
    }

    private data class ManifestFetch(
        val manifest: StremioManifest?,
        val httpStatus: Int,
        val contentEncoding: String?,
        val errorMessage: String?,
    )

    companion object {
        private val ADULT_CATALOG_TYPES = setOf("adult", "xxx", "nsfw", "porn")
    }
}
