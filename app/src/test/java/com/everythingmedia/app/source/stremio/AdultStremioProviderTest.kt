package com.everythingmedia.app.source.stremio

import com.everythingmedia.app.domain.model.Catalog
import com.everythingmedia.app.domain.model.CatalogExtra
import com.everythingmedia.app.domain.model.MediaType
import com.everythingmedia.app.domain.model.StremioManifest
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdultStremioProviderTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        encodeDefaults = true
    }

    private val manifestJson = """
        {
          "id": "org.example.tpb",
          "version": "1.0.0",
          "name": "TPB 4K Porn",
          "resources": [
            "catalog",
            { "name": "meta", "types": ["Porn"], "idPrefixes": ["jstrm:"] },
            { "name": "stream", "types": ["Porn"], "idPrefixes": ["jstrm:"] },
            "subtitles"
          ],
          "types": ["Porn", "xxx"],
          "idPrefixes": ["jstrm:", "porndb:", "https://"],
          "behaviorHints": { "adult": true },
          "catalogs": [
            {
              "type": "Porn",
              "id": "xxx_tag",
              "name": "XXX Tag",
              "extra": [
                { "name": "search", "isRequired": true },
                { "name": "skip", "isRequired": false }
              ]
            }
          ]
        }
    """.trimIndent()

    private fun manifest(): StremioManifest = json.decodeFromString(manifestJson)

    @Test
    fun manifest_parsing_preserves_custom_types_id_prefixes_adult_hint_and_search_extra() {
        val manifest = manifest()

        assertEquals(listOf("Porn", "xxx"), manifest.types)
        assertEquals(listOf("jstrm:", "porndb:", "https://"), manifest.idPrefixes)
        assertTrue(manifest.behaviorHints?.adult == true)
        assertEquals(listOf("catalog", "meta", "stream", "subtitles"), manifest.resources.map { it.name })
        assertEquals(listOf("jstrm:"), manifest.resources.first { it.name == "meta" }.idPrefixes)
        assertTrue(StremioCatalogMapper.isManifestAdult(manifest))

        val catalogs = StremioCatalogMapper.toCatalogs(
            manifest = manifest,
            addonId = "org.example.tpb",
        )
        assertEquals(1, catalogs.size)
        val catalog = catalogs.single()
        assertEquals("Porn", catalog.type)
        assertEquals("xxx_tag", catalog.id)
        assertTrue(catalog.isAdult)
        assertEquals(listOf("search", "skip"), catalog.extra.map { it.name })
        val search = catalog.extra.first { it.name == "search" }
        assertTrue(search.isRequired)
        assertFalse(catalog.extra.first { it.name == "skip" }.isRequired)
    }

    @Test
    fun legacy_extra_supported_and_required_are_mapped_into_catalog_extras() {
        val manifest = StremioManifest(
            id = "org.example.legacy",
            name = "Adult Legacy",
            types = listOf("Porn"),
            catalogs = listOf(
                com.everythingmedia.app.domain.model.StremioCatalog(
                    type = "Porn",
                    id = "legacy",
                    name = "Legacy",
                    extraSupported = listOf("search", "genre", "skip"),
                    extraRequired = listOf("search", "genre"),
                )
            ),
        )

        val catalog = StremioCatalogMapper.toCatalogs(manifest, addonId = "legacy").single()
        val extras = catalog.extra.associateBy { it.name }
        assertEquals(setOf("search", "genre", "skip"), extras.keys)
        assertTrue(extras.getValue("search").isRequired)
        assertTrue(extras.getValue("genre").isRequired)
        assertFalse(extras.getValue("skip").isRequired)
    }

    @Test
    fun exact_stremio_urls_match_encoding_and_path_extra_shape() {
        assertEquals(
            "https://addon.example/catalog/Porn/xxx_tag/search=test.json",
            StremioUrlBuilder.catalogUrl(
                baseUrl = "https://addon.example/",
                type = "Porn",
                catalogId = "xxx_tag",
                extras = mapOf("search" to "test"),
            ),
        )
        assertEquals(
            "https://addon.example/catalog/movie/eporner/search=test.json",
            StremioUrlBuilder.catalogUrl("https://addon.example", "movie", "eporner", mapOf("search" to "test")),
        )
        assertEquals(
            "https://addon.example/catalog/movie/tpdb_catalog/search=two%20words%20%26%20more.json",
            StremioUrlBuilder.catalogUrl(
                "https://addon.example",
                "movie",
                "tpdb_catalog",
                mapOf("search" to "two words & more"),
            ),
        )
        assertEquals(
            "https://addon.example/meta/Porn/jstrm:scene:1.json",
            StremioUrlBuilder.metaUrl("https://addon.example/", "Porn", "jstrm:scene:1"),
        )
        // OnlyPorn-style ids are full URLs; slashes must be percent-encoded in path segments.
        assertEquals(
            "https://addon.example/meta/movie/https:%2F%2Fwww.eporner.com%2Fvideo-abc%2F.json",
            StremioUrlBuilder.metaUrl(
                "https://addon.example",
                "movie",
                "https://www.eporner.com/video-abc/",
            ),
        )
        assertEquals(
            "https://addon.example/stream/Porn/jstrm:scene:1.json",
            StremioUrlBuilder.streamUrl("https://addon.example", "Porn", "jstrm:scene:1"),
        )

        val provider = provider(baseUrl = "https://addon.example/", cachedManifestJson = manifestJson)
        assertEquals(
            "https://addon.example/catalog/Porn/xxx_tag/search=test.json",
            provider.buildCatalogUrl(
                Catalog(
                    id = "xxx_tag",
                    name = "XXX Tag",
                    type = "Porn",
                    extra = listOf(CatalogExtra("search", isRequired = true)),
                    addonId = "org.example.tpb",
                ),
                mapOf("search" to "test"),
            ),
        )
    }

    @Test
    fun search_extras_fill_required_values_and_skip_unsatisfiable_catalogs() {
        val provider = provider(baseUrl = "https://addon.example", cachedManifestJson = manifestJson)

        val filled = provider.buildSearchExtras(
            Catalog(
                id = "xxx_tag",
                name = "XXX Tag",
                type = "Porn",
                extra = listOf(
                    CatalogExtra("search", isRequired = true),
                    CatalogExtra("genre", isRequired = true, options = listOf("All", "MILF")),
                    CatalogExtra("skip", isRequired = true),
                    CatalogExtra("year", isRequired = false, options = listOf("2024")),
                ),
            ),
            query = "test",
        )
        assertEquals(mapOf("search" to "test", "genre" to "All", "skip" to "0"), filled)

        val unsatisfiable = provider.buildSearchExtras(
            Catalog(
                id = "needs_genre",
                name = "Needs Genre",
                type = "Porn",
                extra = listOf(
                    CatalogExtra("search", isRequired = true),
                    CatalogExtra("genre", isRequired = true, options = emptyList()),
                ),
            ),
            query = "test",
        )
        assertNull(unsatisfiable)
    }

    @Test
    fun search_requests_exact_url_and_keeps_adult_items_without_imdb_ids() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "metas": [
                        {
                          "id": "jstrm:scene:1",
                          "type": "Porn",
                          "genres": ["MILF"],
                          "behaviorHints": { "adult": true }
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        server.start()
        val client = HttpClient(OkHttp)
        try {
            val manifestUrl = server.url("/manifest.json").toString()
            val provider = StremioSourceProvider(
                id = "org.example.tpb",
                name = "TPB 4K Porn",
                manifestUrl = manifestUrl,
                priority = 0,
                isEnabled = true,
                isAdult = true,
                client = client,
                json = json,
                cachedManifestJson = manifestJson,
            )

            val results = provider.search("test", "adult")

            val request = server.takeRequest()
            assertEquals("/catalog/Porn/xxx_tag/search=test.json", request.path)
            assertEquals("GET", request.method)

            assertEquals(1, results.size)
            val item = results.single()
            assertEquals("jstrm:scene:1", item.id)
            assertEquals("Porn", item.rawType)
            assertEquals("Porn", item.requestType)
            assertEquals(MediaType.ADULT, item.type)
            assertTrue(MediaType.ADULT in item.allTypes)
            assertTrue(item.isAdult)
            assertTrue(item.isAdultContent)
            assertNull(item.imdbId)
            // Missing display name must fall back to the custom id instead of dropping the item.
            assertEquals("jstrm:scene:1", item.name)
            assertEquals(listOf("MILF"), item.genres)
        } finally {
            client.close()
            server.shutdown()
        }
    }

    @Test
    fun meta_and_stream_requests_preserve_exact_custom_type_and_id() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "meta": {
                        "id": "jstrm:scene:1",
                        "type": "Porn",
                        "name": "Scene",
                        "genres": ["MILF"],
                        "videos": []
                      }
                    }
                    """.trimIndent(),
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "streams": [
                        {
                          "name": "1080p",
                          "title": "Full stream",
                          "url": "https://cdn.example/video.mp4"
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )
        server.start()
        val client = HttpClient(OkHttp)
        try {
            val provider = StremioSourceProvider(
                id = "org.example.tpb",
                name = "TPB 4K Porn",
                manifestUrl = server.url("/manifest.json").toString(),
                priority = 0,
                isEnabled = true,
                isAdult = true,
                client = client,
                json = json,
                cachedManifestJson = manifestJson,
            )

            val meta = provider.getMeta("Porn", "jstrm:scene:1")
            assertNotNull(meta)
            meta!!
            assertEquals("jstrm:scene:1", meta.id)
            assertEquals("Porn", meta.rawType)
            assertEquals("Porn", meta.requestType)
            assertTrue(meta.isAdult)
            assertTrue(meta.isAdultContent)
            assertNull(meta.poster)
            assertNull(meta.description)

            val streams = provider.getStreams("Porn", "jstrm:scene:1")
            assertEquals(1, streams.size)
            assertEquals("https://cdn.example/video.mp4", streams.single().url)
            assertEquals("org.example.tpb", streams.single().providerId)

            assertEquals("/meta/Porn/jstrm:scene:1.json", server.takeRequest().path)
            assertEquals("/stream/Porn/jstrm:scene:1.json", server.takeRequest().path)
        } finally {
            client.close()
            server.shutdown()
        }
    }

    @Test
    fun resource_and_id_prefix_checks_use_declared_custom_types() = runBlocking {
        val provider = provider(baseUrl = "https://addon.example", cachedManifestJson = manifestJson)

        assertTrue(provider.supportsResource("meta", "Porn"))
        assertTrue(provider.supportsResource("stream", "Porn"))
        assertFalse(provider.supportsResource("meta", "movie"))
        assertTrue(provider.supportsId("Porn", "jstrm:scene:1", "meta"))
        assertFalse(provider.supportsId("Porn", "tt12345", "meta"))
    }

    private fun provider(baseUrl: String, cachedManifestJson: String): StremioSourceProvider {
        val manifestUrl = if (baseUrl.endsWith("/manifest.json")) baseUrl else "$baseUrl/manifest.json"
        return StremioSourceProvider(
            id = "org.example.tpb",
            name = "TPB 4K Porn",
            manifestUrl = manifestUrl,
            priority = 0,
            isEnabled = true,
            isAdult = true,
            client = HttpClient(OkHttp),
            json = json,
            cachedManifestJson = cachedManifestJson,
        )
    }
}
