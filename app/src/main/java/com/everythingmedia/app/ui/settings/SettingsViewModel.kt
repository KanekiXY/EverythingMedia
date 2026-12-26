package com.everythingmedia.app.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.everythingmedia.app.data.local.db.AddonDao
import com.everythingmedia.app.data.local.db.AddonEntity
import com.everythingmedia.app.data.local.db.CatalogCacheDao
import com.everythingmedia.app.data.local.db.DownloadDao
import com.everythingmedia.app.data.local.db.RepoDao
import com.everythingmedia.app.data.local.db.RepoEntity
import com.everythingmedia.app.data.preferences.OrientationMode
import com.everythingmedia.app.data.preferences.SettingsRepository
import com.everythingmedia.app.data.security.SecureTokenStore
import com.everythingmedia.app.domain.model.HomeCatalogPolicy
import com.everythingmedia.app.domain.model.MediaTypeNormalizer
import com.everythingmedia.app.domain.model.SkipIntroConfig
import com.everythingmedia.app.domain.model.StremioManifest
import com.everythingmedia.app.download.DownloadMigrator
import com.everythingmedia.app.source.stremio.StremioCatalogMapper
import com.everythingmedia.app.download.DownloadStorage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import timber.log.Timber
import java.io.IOException
import javax.inject.Inject

@Serializable
data class BackupAddon(
    val id: String = "",
    val name: String = "",
    val manifestUrl: String,
    val baseUrl: String = "",
    val version: String = "",
    val isEnabled: Boolean = true,
    val isAdult: Boolean = false,
    val priority: Int = 0,
    val type: String = "stremio",
    val manifestJson: String = "",
)

@Serializable
data class BackupRepo(
    val id: String = "",
    val name: String = "",
    val repoUrl: String,
    val isEnabled: Boolean = true,
    val priority: Int = 0,
)

@Serializable
data class BackupFile(
    val version: Int = 1,
    val wifiOnlyDownloads: Boolean = false,
    val showAdultContent: Boolean = true,
    val videoOrientation: String = OrientationMode.AUTO.storageValue,
    val skipIntroEnabled: Boolean? = null,
    val skipIntroStartMs: Long? = null,
    val skipIntroEndMs: Long? = null,
    val hiddenHomeCatalogs: List<String> = emptyList(),
    val addons: List<BackupAddon> = emptyList(),
    val repos: List<BackupRepo> = emptyList(),
)

/** UI-facing description of the current downloads location. */
data class DownloadLocationState(
    val isCustom: Boolean = false,
    val folderName: String = "Internal storage",
    val detail: String = "",
    val available: Boolean = true,
)

/** Progress of relocating existing completed downloads. */
data class DownloadMigrationState(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
)

data class HomeCatalogSettingItem(
    val key: String,
    val catalogId: String,
    val name: String,
    val type: String,
    val isAdult: Boolean,
    val visible: Boolean,
)

data class HomeCatalogSettingGroup(
    val addonId: String,
    val addonName: String,
    val addonIsAdult: Boolean,
    val catalogs: List<HomeCatalogSettingItem>,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val settingsRepository: SettingsRepository,
    private val secureTokenStore: SecureTokenStore,
    private val catalogCacheDao: CatalogCacheDao,
    private val addonDao: AddonDao,
    private val repoDao: RepoDao,
    private val downloadDao: DownloadDao,
    private val downloadMigrator: DownloadMigrator,
    private val json: Json,
) : ViewModel() {

    val wifiOnlyDownloads: StateFlow<Boolean> = settingsRepository.wifiOnlyDownloads
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** Canonical NSFW preference; every screen observes this same persistent flow. */
    val adultContentEnabled: StateFlow<Boolean> = settingsRepository.adultContentEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    /** Legacy/UI alias for [adultContentEnabled]. */
    val showAdultContent: StateFlow<Boolean> get() = adultContentEnabled

    val homeCatalogGroups: StateFlow<List<HomeCatalogSettingGroup>> = combine(
        addonDao.getAllAddons(),
        settingsRepository.hiddenHomeCatalogs,
    ) { addons, hidden ->
        buildHomeCatalogGroups(addons, hidden)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val videoOrientation: StateFlow<OrientationMode> = settingsRepository.videoOrientation
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), OrientationMode.AUTO)

    val skipIntroConfig: StateFlow<SkipIntroConfig> = settingsRepository.skipIntroConfig
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SkipIntroConfig())

    private val _openSubtitlesKeyConfigured = MutableStateFlow(false)
    val openSubtitlesKeyConfigured: StateFlow<Boolean> = _openSubtitlesKeyConfigured.asStateFlow()

    private val _debridTokenConfigured = MutableStateFlow(false)
    val debridTokenConfigured: StateFlow<Boolean> = _debridTokenConfigured.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** Current downloads location; resolved off the main thread (SAF queries can do disk I/O). */
    val downloadLocation: StateFlow<DownloadLocationState> = combine(
        settingsRepository.downloadsTreeUri,
        settingsRepository.downloadsTreeName,
    ) { uri, name -> uri to name }
        .mapLatest { (uri, name) ->
            val description = withContext(Dispatchers.IO) {
                DownloadStorage.describeLocation(appContext, uri, name)
            }
            DownloadLocationState(
                isCustom = description.isCustom,
                folderName = description.displayName,
                detail = description.detail,
                available = description.available,
            )
        }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            DownloadLocationState(detail = "App-private storage"),
        )

    val completedDownloadCount: StateFlow<Int> = downloadDao.getCompletedCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    private val _downloadMigration = MutableStateFlow(DownloadMigrationState())
    val downloadMigration: StateFlow<DownloadMigrationState> = _downloadMigration.asStateFlow()

    private fun buildHomeCatalogGroups(
        addons: List<AddonEntity>,
        hidden: Set<String>,
    ): List<HomeCatalogSettingGroup> {
        return addons.mapNotNull { addon ->
            if (addon.manifestJson.isBlank()) return@mapNotNull null
            val manifest = try {
                json.decodeFromString<StremioManifest>(addon.manifestJson)
            } catch (e: Exception) {
                Timber.w(
                    e,
                    "Settings manifest decode failed addon=%s id=%s reason=%s",
                    addon.name, addon.id, e.message,
                )
                return@mapNotNull null
            }
            val addonIsAdult = StremioCatalogMapper.isManifestAdult(manifest, addon.isAdult)
            val catalogs = StremioCatalogMapper.toCatalogs(
                manifest = manifest,
                addonId = addon.id,
                addonIsAdult = addon.isAdult,
            ).map { catalog ->
                val type = catalog.type.ifBlank { "movie" }
                val key = HomeCatalogPolicy.key(addon.id, type, catalog.id)
                HomeCatalogSettingItem(
                    key = key,
                    catalogId = catalog.id,
                    name = catalog.name.takeIf { it.isNotBlank() } ?: catalog.id,
                    type = type,
                    isAdult = catalog.isAdult || addonIsAdult || MediaTypeNormalizer.isAdultType(type),
                    visible = HomeCatalogPolicy.isVisible(key, hidden),
                )
            }
            if (catalogs.isEmpty()) return@mapNotNull null
            HomeCatalogSettingGroup(
                addonId = addon.id,
                addonName = addon.name,
                addonIsAdult = addonIsAdult,
                catalogs = catalogs,
            )
        }
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _openSubtitlesKeyConfigured.value =
                    secureTokenStore.get(SecureTokenStore.OPENSUBTITLES_API_KEY) != null
                _debridTokenConfigured.value =
                    secureTokenStore.get(SecureTokenStore.DEBRID_TOKEN) != null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Secure token status check failed reason=%s", e.message)
            }
        }
    }

    fun setWifiOnlyDownloads(enabled: Boolean) {
        viewModelScope.launch {
            try {
                settingsRepository.setWifiOnlyDownloads(enabled)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _message.value = "Could not save setting"
            }
        }
    }

    fun setAdultContentEnabled(enabled: Boolean) {
        viewModelScope.launch {
            try {
                settingsRepository.setAdultContentEnabled(enabled)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Set adult content preference failed enabled=%s reason=%s", enabled, e.message)
                _message.value = "Could not save setting"
            }
        }
    }

    fun setShowAdultContent(enabled: Boolean) = setAdultContentEnabled(enabled)

    fun setHomeCatalogVisible(key: String, visible: Boolean) {
        viewModelScope.launch {
            try {
                settingsRepository.setHomeCatalogVisible(key, visible)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _message.value = "Could not save catalog visibility"
            }
        }
    }

    fun resetHomeCatalogs() {
        viewModelScope.launch {
            try {
                settingsRepository.resetHomeCatalogVisibility()
                _message.value = "All Home catalogs are visible again"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _message.value = "Could not reset Home catalogs"
            }
        }
    }

    fun setVideoOrientation(mode: OrientationMode) {
        viewModelScope.launch {
            try {
                settingsRepository.setVideoOrientation(mode)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _message.value = "Could not save setting"
            }
        }
    }

    fun setSkipIntroEnabled(enabled: Boolean) {
        viewModelScope.launch {
            try {
                settingsRepository.setSkipIntroEnabled(enabled)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _message.value = "Could not save setting"
            }
        }
    }

    fun setSkipIntroWindow(startMs: Long, endMs: Long) {
        viewModelScope.launch {
            try {
                settingsRepository.setSkipIntroWindow(startMs, endMs)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _message.value = "Could not save setting"
            }
        }
    }

    /**
     * Persists a Storage Access Framework folder picked by the user. Takes a persistable
     * read/write grant, verifies it, then saves the tree URI and display name. Rejects the
     * folder with a clear message when the provider cannot grant persistent write access.
     */
    fun onDownloadFolderSelected(uri: Uri) {
        viewModelScope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    try {
                        appContext.contentResolver.takePersistableUriPermission(uri, flags)
                    } catch (_: SecurityException) {
                        // Fall through: some providers grant access without persistable permission.
                    }
                    if (!DownloadStorage.hasPersistedWritePermission(appContext, uri)) {
                        return@withContext null
                    }
                    val description = DownloadStorage.describeLocation(appContext, uri.toString(), null)
                    if (!description.available) {
                        return@withContext null
                    }
                    settingsRepository.setDownloadsLocation(uri.toString(), description.folderName)
                    description.folderName
                }
                _message.value = if (outcome != null) {
                    "Downloads will be saved to \u201c$outcome\u201d"
                } else {
                    "That folder can't be used: persistent write access was not granted"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _message.value = "Could not save downloads folder"
            }
        }
    }

    fun useInternalDownloadStorage() {
        viewModelScope.launch {
            try {
                settingsRepository.setDownloadsLocation(null, null)
                _message.value = "Downloads will be saved in internal storage"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _message.value = "Could not save downloads folder"
            }
        }
    }

    /** Relocates completed downloads to the current folder, with per-file progress and safety. */
    fun moveCompletedDownloads() {
        if (_downloadMigration.value.running) return
        viewModelScope.launch {
            _downloadMigration.value = DownloadMigrationState(running = true)
            try {
                val location = downloadLocation.value
                if (location.isCustom && !location.available) {
                    _message.value = "Selected folder is unavailable; reconnect it or use internal storage first"
                    return@launch
                }
                val result = downloadMigrator.moveCompletedDownloads { done, total ->
                    _downloadMigration.value = DownloadMigrationState(running = true, done = done, total = total)
                }
                _message.value = when {
                    result.total == 0 -> "No completed downloads to move"
                    result.failed == 0 && result.skipped == 0 -> "Moved ${result.moved} download${plural(result.moved)}"
                    result.failed == 0 -> "Moved ${result.moved}, ${result.skipped} already in place"
                    else -> "Moved ${result.moved}, failed ${result.failed}; originals kept where moving failed"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _message.value = "Could not move downloads"
            } finally {
                _downloadMigration.value = DownloadMigrationState(running = false)
            }
        }
    }

    private fun plural(count: Int): String = if (count == 1) "" else "s"

    fun saveOpenSubtitlesKey(value: String) {
        saveToken(value, SecureTokenStore.OPENSUBTITLES_API_KEY, "OpenSubtitles key") { configured ->
            _openSubtitlesKeyConfigured.value = configured
        }
    }

    fun saveDebridToken(value: String) {
        saveToken(value, SecureTokenStore.DEBRID_TOKEN, "Debrid token") { configured ->
            _debridTokenConfigured.value = configured
        }
    }

    private fun saveToken(
        value: String,
        name: String,
        label: String,
        onConfigured: (Boolean) -> Unit,
    ) {
        viewModelScope.launch {
            try {
                val configured = withContext(Dispatchers.IO) {
                    secureTokenStore.set(name, value)
                    secureTokenStore.get(name) != null
                }
                onConfigured(configured)
                _message.value = when {
                    value.isBlank() -> "$label cleared"
                    configured -> "$label saved securely"
                    else -> "$label could not be stored securely"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _message.value = "$label could not be stored securely"
            }
        }
    }

    fun clearCatalogCache() {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { catalogCacheDao.clear() }
                _message.value = "Catalog cache cleared"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _message.value = "Could not clear cache"
            }
        }
    }

    fun exportBackup(uri: Uri) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val addons = addonDao.getAllAddons().first().map { addon ->
                        BackupAddon(
                            id = addon.id,
                            name = addon.name,
                            manifestUrl = addon.manifestUrl,
                            baseUrl = addon.baseUrl,
                            version = addon.version,
                            isEnabled = addon.isEnabled,
                            isAdult = addon.isAdult,
                            priority = addon.priority,
                            type = addon.type,
                            manifestJson = addon.manifestJson,
                        )
                    }
                    val repos = repoDao.getAll().first().map { repo ->
                        BackupRepo(
                            id = repo.id,
                            name = repo.name,
                            repoUrl = repo.repoUrl,
                            isEnabled = repo.isEnabled,
                            priority = repo.priority,
                        )
                    }
                    val skipIntro = settingsRepository.skipIntroConfig.first()
                    val backup = BackupFile(
                        version = 1,
                        wifiOnlyDownloads = settingsRepository.wifiOnlyDownloads.first(),
                        showAdultContent = settingsRepository.adultContentEnabled.first(),
                        videoOrientation = settingsRepository.videoOrientation.first().storageValue,
                        hiddenHomeCatalogs = settingsRepository.hiddenHomeCatalogs.first().toList(),
                        skipIntroEnabled = skipIntro.enabled,
                        skipIntroStartMs = skipIntro.fallbackStartMs,
                        skipIntroEndMs = skipIntro.fallbackEndMs,
                        addons = addons,
                        repos = repos,
                    )
                    val payload = json.encodeToString(backup)
                    appContext.contentResolver.openOutputStream(uri)?.use { stream ->
                        stream.write(payload.toByteArray(Charsets.UTF_8))
                    } ?: throw IOException("Cannot open backup destination")
                }
                _message.value = "Backup exported (tokens excluded)"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Backup export failed reason=%s", e.message)
                _message.value = "Backup export failed"
            }
        }
    }

    fun importBackup(uri: Uri) {
        viewModelScope.launch {
            try {
                val summary = withContext(Dispatchers.IO) {
                    val text = appContext.contentResolver.openInputStream(uri)
                        ?.bufferedReader(Charsets.UTF_8)
                        ?.use { reader ->
                            val out = StringBuilder()
                            val buffer = CharArray(8_192)
                            while (true) {
                                val read = reader.read(buffer)
                                if (read < 0) break
                                if (out.length + read > MAX_BACKUP_CHARS) {
                                    throw IllegalArgumentException("Backup file is too large")
                                }
                                out.append(buffer, 0, read)
                            }
                            out.toString()
                        }
                        ?: throw IOException("Cannot open backup file")
                    val backup = json.decodeFromString<BackupFile>(text)
                    if (backup.version > 1) {
                        throw IllegalArgumentException("Unsupported backup version")
                    }
                    val validAddons = backup.addons
                        .filter { it.manifestUrl.toHttpUrlOrNull() != null }
                        .take(MAX_IMPORT_ENTRIES)
                    val validRepos = backup.repos
                        .filter { it.repoUrl.toHttpUrlOrNull() != null }
                        .take(MAX_IMPORT_ENTRIES)
                    validAddons.forEach { addon ->
                        val parsed = addon.manifestUrl.toHttpUrlOrNull() ?: return@forEach
                        val base = parsed.toString().removeSuffix("/manifest.json").trimEnd('/')
                        val manifestIsAdult = if (addon.manifestJson.isBlank()) {
                            false
                        } else {
                            try {
                                StremioCatalogMapper.isManifestAdult(
                                    json.decodeFromString<StremioManifest>(addon.manifestJson)
                                )
                            } catch (e: Exception) {
                                Timber.w(
                                    e,
                                    "Import manifest decode failed addon=%s URL=%s reason=%s",
                                    addon.name, addon.manifestUrl, e.message,
                                )
                                false
                            }
                        }
                        addonDao.insert(
                            AddonEntity(
                                id = addon.id.ifBlank { base },
                                name = addon.name.ifBlank { parsed.host },
                                manifestUrl = addon.manifestUrl,
                                baseUrl = addon.baseUrl.ifBlank { base },
                                version = addon.version,
                                isEnabled = addon.isEnabled,
                                isAdult = addon.isAdult || manifestIsAdult,
                                priority = addon.priority,
                                type = addon.type.takeIf { it == "stremio" || it == "cloudstream_repo" } ?: "stremio",
                                manifestJson = addon.manifestJson,
                            )
                        )
                    }
                    validRepos.forEach { repo ->
                        val parsed = repo.repoUrl.toHttpUrlOrNull() ?: return@forEach
                        val canonical = parsed.toString().trimEnd('/')
                        repoDao.insert(
                            RepoEntity(
                                id = repo.id.ifBlank { canonical },
                                name = repo.name.ifBlank { parsed.host },
                                repoUrl = canonical,
                                isEnabled = repo.isEnabled,
                                priority = repo.priority,
                            )
                        )
                    }
                    settingsRepository.setWifiOnlyDownloads(backup.wifiOnlyDownloads)
                    settingsRepository.setAdultContentEnabled(backup.showAdultContent)
                    settingsRepository.setHiddenHomeCatalogs(backup.hiddenHomeCatalogs.toSet())
                    settingsRepository.setVideoOrientation(OrientationMode.fromStorage(backup.videoOrientation))
                    backup.skipIntroEnabled?.let { settingsRepository.setSkipIntroEnabled(it) }
                    val backupStart = backup.skipIntroStartMs
                    val backupEnd = backup.skipIntroEndMs
                    if (backupStart != null && backupEnd != null) {
                        val sanitized = SkipIntroConfig.sanitized(
                            startMs = backupStart,
                            endMs = backupEnd,
                        )
                        settingsRepository.setSkipIntroWindow(
                            sanitized.fallbackStartMs,
                            sanitized.fallbackEndMs,
                        )
                    }
                    "Imported ${validAddons.size} addons, ${validRepos.size} repositories"
                }
                _message.value = summary
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Backup import failed reason=%s", e.message)
                _message.value = "Import failed: invalid backup file"
            }
        }
    }

    fun consumeMessage() {
        _message.value = null
    }

    companion object {
        private const val MAX_IMPORT_ENTRIES = 500
        private const val MAX_BACKUP_CHARS = 2_000_000
    }
}
