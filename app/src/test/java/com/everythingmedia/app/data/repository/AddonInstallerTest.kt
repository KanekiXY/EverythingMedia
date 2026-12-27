package com.everythingmedia.app.data.repository

import com.everythingmedia.app.data.local.db.AddonDao
import com.everythingmedia.app.data.local.db.AddonEntity
import com.everythingmedia.app.domain.model.AddonPresets
import com.everythingmedia.app.domain.model.StremioManifest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonInstallerTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        encodeDefaults = true
    }

    private class FakeAddonDao : AddonDao {
        val entities = LinkedHashMap<String, AddonEntity>()
        private val state = MutableStateFlow<List<AddonEntity>>(emptyList())

        private fun publish() {
            state.value = entities.values.sortedBy { it.priority }
        }

        override fun getAll(): Flow<List<AddonEntity>> = state
        override fun getAllAddons(): Flow<List<AddonEntity>> = state
        override fun getEnabled(): Flow<List<AddonEntity>> =
            state.map { list -> list.filter { it.isEnabled } }

        override suspend fun insert(addon: AddonEntity) {
            entities[addon.id] = addon
            publish()
        }

        override suspend fun update(addon: AddonEntity) {
            entities[addon.id] = addon
            publish()
        }

        override suspend fun delete(addon: AddonEntity) {
            entities.remove(addon.id)
            publish()
        }

        override suspend fun deleteById(id: String) {
            entities.remove(id)
            publish()
        }

        override suspend fun getById(id: String): AddonEntity? = entities[id]
    }

    private val manifestJson = """
        {
          "id": "org.example.anime",
          "version": "1.2.3",
          "name": "Anime Addon",
          "description": "Test manifest",
          "resources": ["catalog", "meta", "stream"],
          "types": ["series", "anime", "Porn"],
          "idPrefixes": ["tt", "kitsu", "xxx"],
          "behaviorHints": { "adult": true },
          "catalogs": [
            {
              "type": "series",
              "id": "black-clover",
              "name": "Black Clover",
              "genres": ["Anime", "Action"],
              "extra": [{ "name": "search", "isRequired": false }]
            },
            {
              "type": "Porn",
              "id": "xxx_recent",
              "name": "XXX Recent"
            }
          ]
        }
    """.trimIndent()

    private fun manifest(): StremioManifest = json.decodeFromString(manifestJson)

    @Test
    fun successful_install_normalizes_url_and_persists_full_manifest_metadata() = runBlocking {
        val dao = FakeAddonDao()
        var fetchedUrl: String? = null
        val installer = AddonInstaller(
            addonDao = dao,
            json = json,
            fetcher = ManifestFetcher { url ->
                fetchedUrl = url
                ManifestFetchResult(manifest = manifest(), httpStatus = 200)
            },
        )

        val result = installer.install("https://Example.COM/addon/")

        assertTrue(result.isSuccess)
        assertFalse(result.alreadyInstalled)
        assertNull(result.errorMessage)
        assertEquals("https://example.com/addon/manifest.json", fetchedUrl)

        val addon = result.addon!!
        assertEquals("https://example.com/addon", addon.id)
        assertEquals("https://example.com/addon/manifest.json", addon.manifestUrl)
        assertEquals("https://example.com/addon", addon.baseUrl)
        assertEquals("Anime Addon", addon.name)
        assertEquals("1.2.3", addon.version)
        assertTrue(addon.isEnabled)
        assertTrue(addon.isAdult)
        assertTrue(dao.entities.containsKey(addon.id))

        val persistedManifest = json.decodeFromString<StremioManifest>(addon.manifestJson)
        assertEquals(manifest(), persistedManifest)
        assertEquals(listOf("series", "anime", "Porn"), persistedManifest.types)
        assertEquals(listOf("tt", "kitsu", "xxx"), persistedManifest.idPrefixes)
        assertEquals(listOf("black-clover", "xxx_recent"), persistedManifest.catalogs.map { it.id })
        assertEquals(listOf("Anime", "Action"), persistedManifest.catalogs.first().genres)
        assertTrue(persistedManifest.behaviorHints?.adult == true)
    }

    @Test
    fun failed_install_reports_clear_error_and_retry_enables_same_addon() = runBlocking {
        val dao = FakeAddonDao()
        var attempts = 0
        val installer = AddonInstaller(
            addonDao = dao,
            json = json,
            fetcher = ManifestFetcher {
                attempts++
                if (attempts == 1) {
                    ManifestFetchResult(
                        manifest = null,
                        httpStatus = 503,
                        errorMessage = "Could not load addon (HTTP 503)",
                    )
                } else {
                    ManifestFetchResult(manifest = manifest(), httpStatus = 200)
                }
            },
        )
        val preset = AddonPresets.adult.first()

        val failed = installer.install(preset.transportUrl, adultOverride = preset.isAdult)
        assertFalse(failed.isSuccess)
        assertEquals("Could not load addon (HTTP 503)", failed.errorMessage)
        val failedAddon = failed.addon!!
        assertFalse(failedAddon.isEnabled)
        assertTrue(failedAddon.isAdult)
        assertEquals("", failedAddon.manifestJson)
        assertEquals(1, dao.entities.size)

        val retried = installer.install(preset.transportUrl, adultOverride = preset.isAdult)
        assertTrue(retried.isSuccess)
        assertTrue(retried.alreadyInstalled)
        assertNull(retried.errorMessage)
        val enabled = retried.addon!!
        assertEquals(failedAddon.id, enabled.id)
        assertEquals(failedAddon.installedAt, enabled.installedAt)
        assertTrue(enabled.isEnabled)
        assertTrue(enabled.isAdult)
        assertTrue(enabled.manifestJson.isNotBlank())
        assertEquals(1, dao.entities.size)
        assertEquals(2, attempts)
    }

    @Test
    fun deduplicated_install_preserves_priority_and_installed_at_and_keeps_adult_override() = runBlocking {
        val dao = FakeAddonDao()
        val preset = AddonPresets.adult.first { it.name == "OnlyPorn" }
        val baseUrl = AddonUrls.normalize(preset.transportUrl).second
        val existing = AddonEntity(
            id = baseUrl,
            name = "Old Name",
            manifestUrl = baseUrl + "/manifest.json",
            baseUrl = baseUrl,
            version = "0.1",
            isEnabled = false,
            isAdult = true,
            priority = 7,
            type = "stremio",
            installedAt = 1_234_567L,
            manifestJson = "",
        )
        dao.insert(existing)

        // OnlyPorn's manifest has movie catalogs and no behaviorHints.adult; the preset's
        // explicit adult classification must survive installation.
        val manifest = StremioManifest(
            id = "org.masterchief.onlyporn",
            version = "0.4.11",
            name = "OnlyPorn",
            types = listOf("movie"),
            catalogs = listOf(
                com.everythingmedia.app.domain.model.StremioCatalog(
                    type = "movie",
                    id = "eporner",
                    name = "OnlyPorn: Eporner",
                )
            ),
        )
        val installer = AddonInstaller(
            addonDao = dao,
            json = json,
            fetcher = ManifestFetcher { ManifestFetchResult(manifest = manifest, httpStatus = 200) },
        )

        val result = installer.install(preset.transportUrl, adultOverride = preset.isAdult)

        assertTrue(result.isSuccess)
        assertTrue(result.alreadyInstalled)
        val updated = dao.entities.getValue(baseUrl)
        assertEquals(1, dao.entities.size)
        assertEquals(7, updated.priority)
        assertEquals(1_234_567L, updated.installedAt)
        assertEquals("stremio", updated.type)
        assertTrue(updated.isEnabled)
        assertTrue(updated.isAdult)
        assertEquals("OnlyPorn", updated.name)
        assertEquals("0.4.11", updated.version)
        val stored = json.decodeFromString<StremioManifest>(updated.manifestJson)
        assertEquals(manifest, stored)
    }

    @Test
    fun invalid_url_fails_before_any_fetch_and_keeps_existing_rows() = runBlocking {
        val dao = FakeAddonDao()
        var called = false
        val installer = AddonInstaller(
            addonDao = dao,
            json = json,
            fetcher = ManifestFetcher {
                called = true
                ManifestFetchResult(manifest = manifest(), httpStatus = 200)
            },
        )

        val empty = installer.install("  ")
        assertFalse(empty.isSuccess)
        assertTrue(empty.errorMessage!!.contains("empty", ignoreCase = true))
        assertFalse(called)

        val notHttp = installer.install("ftp://example.com/addon")
        assertFalse(notHttp.isSuccess)
        assertTrue(notHttp.errorMessage!!.contains("http", ignoreCase = true))
        assertFalse(called)
        assertTrue(dao.entities.isEmpty())
    }

    @Test
    fun query_config_manifest_urls_normalize_to_distinct_wellformed_bases() {
        // Two Torrentio-style configs differing only in their query string must normalize to
        // distinct addon ids (never merge into one row) with well-formed manifest/base URLs.
        val configA = AddonUrls.normalize("https://torrentio.strem.fun/a1b2c3/manifest.json?debridoptions=none")
        val configB = AddonUrls.normalize("https://torrentio.strem.fun/a1b2c3/manifest.json?debridoptions=rd")

        assertEquals("https://torrentio.strem.fun/a1b2c3/manifest.json?debridoptions=none", configA.first)
        assertEquals("https://torrentio.strem.fun/a1b2c3?debridoptions=none", configA.second)
        assertEquals("https://torrentio.strem.fun/a1b2c3/manifest.json?debridoptions=rd", configB.first)
        assertEquals("https://torrentio.strem.fun/a1b2c3?debridoptions=rd", configB.second)
        assertTrue(configA.second != configB.second)
        // No query ever lands mid-path or after a second "/manifest.json".
        assertTrue(!configA.first.contains("?debridoptions=none/manifest.json"))
        assertTrue(configA.first.lastIndexOf("/manifest.json") < configA.first.indexOf("?"))
    }

    @Test
    fun query_config_installs_are_kept_as_distinct_addons_not_merged() = runBlocking {
        val dao = FakeAddonDao()
        val installer = AddonInstaller(
            addonDao = dao,
            json = json,
            fetcher = ManifestFetcher { url -> ManifestFetchResult(manifest = manifest(), httpStatus = 200) },
        )

        val a = installer.install("https://torrentio.strem.fun/x/manifest.json?debridoptions=none")
        val b = installer.install("https://torrentio.strem.fun/x/manifest.json?debridoptions=rd")

        assertTrue(a.isSuccess)
        assertTrue(b.isSuccess)
        assertFalse(a.alreadyInstalled)
        assertFalse(b.alreadyInstalled)
        // Both configs survive as independent rows; neither install eats the other.
        assertEquals(2, dao.entities.size)
        assertTrue(a.addon!!.id != b.addon!!.id)
    }

    @Test
    fun plain_and_path_config_urls_still_normalize_identically_to_before() {
        assertEquals(
            "https://example.com/addon/manifest.json" to "https://example.com/addon",
            AddonUrls.normalize("https://Example.COM/addon/"),
        )
        assertEquals(
            "https://example.com/manifest.json" to "https://example.com",
            AddonUrls.normalize("https://example.com/manifest.json"),
        )
        assertEquals(
            "https://example.com/addon/manifest.json" to "https://example.com/addon",
            AddonUrls.normalize("https://example.com/addon/manifest.json"),
        )
        assertEquals(
            "https://example.com/manifest.json" to "https://example.com",
            AddonUrls.normalize("https://example.com"),
        )
    }

    @Test
    fun trailing_slash_manifest_and_query_config_urls_normalize_to_working_endpoints() {
        // Regression: v1.1.8 turned `/manifest.json/` into `/manifest.json/manifest.json`.
        assertEquals(
            "https://example.com/manifest.json" to "https://example.com",
            AddonUrls.normalize("https://example.com/manifest.json/"),
        )
        assertEquals(
            "https://example.com/addon/manifest.json" to "https://example.com/addon",
            AddonUrls.normalize("https://example.com/addon/manifest.json/"),
        )
        // Query configs keep the query after `/manifest.json` and on the distinct addon id,
        // including when the manifest URL also has a trailing slash.
        assertEquals(
            "https://example.com/addon/manifest.json?debridoptions=rd" to
                "https://example.com/addon?debridoptions=rd",
            AddonUrls.normalize("https://example.com/addon/manifest.json/?debridoptions=rd"),
        )
        assertEquals(
            "https://example.com/manifest.json?token=abc" to "https://example.com?token=abc",
            AddonUrls.normalize("https://example.com/manifest.json?token=abc"),
        )
        // Adult path-base64 configs containing `+`, `/` and `=` stay byte-for-byte intact.
        val adult = "https://ptube.ers.pw/abc+def/ghi==/manifest.json"
        val normalized = AddonUrls.normalize(adult)
        assertEquals(adult, normalized.first)
        assertEquals("https://ptube.ers.pw/abc+def/ghi==", normalized.second)
    }

    @Test
    fun curated_adult_presets_have_complete_metadata_and_valid_urls() {
        assertTrue(AddonPresets.adult.isNotEmpty())
        AddonPresets.adult.forEach { preset ->
            assertTrue(preset.id.isNotBlank())
            assertTrue(preset.name.isNotBlank())
            assertTrue(preset.description.isNotBlank())
            assertTrue(preset.transportUrl.isNotBlank())
            assertNotNull(preset.transportUrl.toHttpUrlOrNull())
            assertTrue("${preset.name} must be labelled adult", preset.isAdult)
            assertTrue("${preset.name} needs supported types", preset.supportedTypes.isNotEmpty())
            assertTrue("${preset.name} needs catalog metadata", preset.catalogs.isNotEmpty())
            preset.catalogs.forEach { catalog ->
                assertTrue(catalog.id.isNotBlank())
                assertTrue(catalog.name.isNotBlank())
                assertTrue(catalog.type.isNotBlank())
                assertTrue(catalog.isAdult)
            }
            // Preset normalizes through the exact same URL validator as custom addons.
            val (manifestUrl, baseUrl) = AddonUrls.normalize(preset.transportUrl)
            assertEquals("$baseUrl/manifest.json", manifestUrl)
        }
    }

    @Test
    fun manifest_adult_detection_checks_behavior_hints_and_adult_catalog_types() {
        val adultHint = manifest()
        assertTrue(AddonManifestInfo.isAdult(adultHint))
        assertFalse(AddonManifestInfo.isAdult(manifest().copy(behaviorHints = null, types = listOf("series"), catalogs = listOf(com.everythingmedia.app.domain.model.StremioCatalog(type = "series", id = "popular")))))
        assertTrue(
            AddonManifestInfo.isAdult(
                manifest().copy(
                    behaviorHints = null,
                    types = listOf("movie"),
                    catalogs = listOf(com.everythingmedia.app.domain.model.StremioCatalog(type = "Porn", id = "xxx")),
                )
            )
        )
    }
}
