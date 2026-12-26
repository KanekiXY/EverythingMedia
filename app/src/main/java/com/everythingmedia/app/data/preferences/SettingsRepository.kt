package com.everythingmedia.app.data.preferences

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.everythingmedia.app.domain.model.SkipIntroConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import timber.log.Timber
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private val Context.settingsDataStore by preferencesDataStore(name = "app_settings")

@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val wifiOnlyKey = booleanPreferencesKey("wifi_only_downloads")
    private val showAdultKey = booleanPreferencesKey("show_adult_content")
    private val hiddenHomeCatalogsKey = stringSetPreferencesKey("hidden_home_catalogs")
    private val videoOrientationKey = stringPreferencesKey("default_video_orientation")
    private val downloadsTreeUriKey = stringPreferencesKey("downloads_tree_uri")
    private val downloadsTreeNameKey = stringPreferencesKey("downloads_tree_name")
    private val skipIntroEnabledKey = booleanPreferencesKey("skip_intro_enabled")
    private val skipIntroStartMsKey = longPreferencesKey("skip_intro_start_ms")
    private val skipIntroEndMsKey = longPreferencesKey("skip_intro_end_ms")

    private val prefs = context.settingsDataStore.data
        .catch { error ->
            if (error is IOException) {
                Timber.w(error, "Settings DataStore read failed; using defaults")
                emit(emptyPreferences())
            } else {
                throw error
            }
        }

    val wifiOnlyDownloads: Flow<Boolean> = prefs.map { it[wifiOnlyKey] ?: false }
        .distinctUntilChanged()

    /**
     * Canonical adult/NSFW gate. Defaults to true so installed adult/XXX addons and catalogs are
     * never silently dropped until the user turns them off. Every search/Home/Library/Continue
     * Watching screen observes this single persistent preference for immediate updates.
     */
    val adultContentEnabled: Flow<Boolean> = prefs.map { it[showAdultKey] ?: true }
        .distinctUntilChanged()

    /** Legacy/UI alias for [adultContentEnabled]. */
    val showAdultContent: Flow<Boolean> get() = adultContentEnabled

    /** Alias kept for callers that prefer the explicit allowAdultContent name. */
    val allowAdultContent: Flow<Boolean> get() = adultContentEnabled

    /**
     * Persistent per-catalog hidden keys in `${addonId}:${type}:${catalogId}` form. Catalogs
     * absent from this set are visible by default, including newly installed catalogs.
     */
    val hiddenHomeCatalogs: Flow<Set<String>> = prefs.map { values ->
        values[hiddenHomeCatalogsKey] ?: emptySet()
    }.distinctUntilChanged()

    /** Persistent video orientation lock (unlocked sensor / landscape / portrait), shared by every video. */
    val videoOrientation: Flow<OrientationMode> = prefs.map {
        OrientationMode.fromStorage(it[videoOrientationKey])
    }.distinctUntilChanged()

    /** SAF tree URI for the downloads folder, or null when using internal app storage. */
    val downloadsTreeUri: Flow<String?> = prefs.map {
        it[downloadsTreeUriKey]?.takeIf { value -> value.isNotBlank() }
    }.distinctUntilChanged()

    /** Last known display name of the selected SAF folder so Settings can still show it when offline. */
    val downloadsTreeName: Flow<String?> = prefs.map {
        it[downloadsTreeNameKey]?.takeIf { value -> value.isNotBlank() }
    }.distinctUntilChanged()

    /** Skip Intro toggle + fallback window used for series without intro timestamp metadata. */
    val skipIntroConfig: Flow<SkipIntroConfig> = prefs.map { values ->
        SkipIntroConfig.sanitized(
            enabled = values[skipIntroEnabledKey] ?: true,
            startMs = values[skipIntroStartMsKey] ?: SkipIntroConfig.DEFAULT_FALLBACK_START_MS,
            endMs = values[skipIntroEndMsKey] ?: SkipIntroConfig.DEFAULT_FALLBACK_END_MS,
        )
    }.distinctUntilChanged()

    suspend fun setWifiOnlyDownloads(enabled: Boolean) {
        context.settingsDataStore.edit { it[wifiOnlyKey] = enabled }
    }

    suspend fun setSkipIntroEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[skipIntroEnabledKey] = enabled }
    }

    suspend fun setSkipIntroWindow(startMs: Long, endMs: Long) {
        val sanitized = SkipIntroConfig.sanitized(enabled = true, startMs = startMs, endMs = endMs)
        context.settingsDataStore.edit { values ->
            values[skipIntroStartMsKey] = sanitized.fallbackStartMs
            values[skipIntroEndMsKey] = sanitized.fallbackEndMs
        }
    }

    suspend fun setAdultContentEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[showAdultKey] = enabled }
    }

    /** Legacy alias for [setAdultContentEnabled]. */
    suspend fun setShowAdultContent(enabled: Boolean) = setAdultContentEnabled(enabled)

    /** Alias matching the explicit preference name used by Settings/backup callers. */
    suspend fun setAllowAdultContent(enabled: Boolean) = setAdultContentEnabled(enabled)

    suspend fun setHomeCatalogVisible(key: String, visible: Boolean) {
        context.settingsDataStore.edit { values ->
            val current = values[hiddenHomeCatalogsKey]?.toMutableSet() ?: mutableSetOf()
            if (visible) current.remove(key) else current.add(key)
            values[hiddenHomeCatalogsKey] = current
        }
    }

    suspend fun setHiddenHomeCatalogs(keys: Set<String>) {
        context.settingsDataStore.edit { values ->
            if (keys.isEmpty()) values.remove(hiddenHomeCatalogsKey)
            else values[hiddenHomeCatalogsKey] = keys
        }
    }

    suspend fun resetHomeCatalogVisibility() {
        context.settingsDataStore.edit { values ->
            values.remove(hiddenHomeCatalogsKey)
        }
    }

    suspend fun setVideoOrientation(mode: OrientationMode) {
        context.settingsDataStore.edit { it[videoOrientationKey] = mode.storageValue }
    }

    suspend fun setDownloadsLocation(treeUri: String?, displayName: String?) {
        context.settingsDataStore.edit { prefs ->
            if (treeUri.isNullOrBlank()) {
                prefs.remove(downloadsTreeUriKey)
                prefs.remove(downloadsTreeNameKey)
            } else {
                prefs[downloadsTreeUriKey] = treeUri
                if (displayName.isNullOrBlank()) prefs.remove(downloadsTreeNameKey)
                else prefs[downloadsTreeNameKey] = displayName
            }
        }
    }
}
