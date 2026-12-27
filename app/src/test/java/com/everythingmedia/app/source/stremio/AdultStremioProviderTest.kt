package com.everythingmedia.app.source.stremio

import com.everythingmedia.app.domain.model.Catalog
import com.everythingmedia.app.domain.model.CatalogExtra
import com.everythingmedia.app.domain.model.MediaType
import com.everythingmedia.app.domain.model.StremioManifest
import com.everythingmedia.app.domain.model.StremioMeta
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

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

        // Adult path-base64 configure URLs preserve `+`, `/` and `=` in every endpoint path.
        val configured = provider(
            baseUrl = "https://ptube.ers.pw/abc+def/ghi==",
            cachedManifestJson = manifestJson,
        )
        assertEquals(
            "https://ptube.ers.pw/abc+def/ghi==/catalog/Porn/xxx_tag/search=test.json",
            configured.buildCatalogUrl(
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
        assertEquals(
            "https://ptube.ers.pw/abc+def/ghi==/meta/Porn/jstrm:scene:1.json",
            StremioUrlBuilder.metaUrl(
                "https://ptube.ers.pw/abc+def/ghi==",
                "Porn",
                "jstrm:scene:1",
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

    @Test
    fun query_config_manifest_url_keeps_query_after_json_on_every_endpoint() = runBlocking {
        // Stremio protocol: a query string on the manifest link stays after `.json` on every
        // resource request. v1.1.8 stripped it from provider endpoints, breaking query-config
        // adult addons (e.g. AIOStreams `manifest.json?v=phone` style installs).
        assertEquals(
            "https://addon.example/cfg/catalog/movie/top.json?token=abc",
            StremioUrlBuilder.catalogUrl(
                baseUrl = "https://addon.example/cfg?token=abc",
                type = "movie",
                catalogId = "top",
            ),
        )
        assertEquals(
            "https://addon.example/cfg/meta/Porn/jstrm:scene:1.json?token=abc",
            StremioUrlBuilder.metaUrl(
                "https://addon.example/cfg?token=abc",
                "Porn",
                "jstrm:scene:1",
            ),
        )
        assertEquals(
            "https://addon.example/cfg/stream/movie/porndb:1.json?token=abc",
            StremioUrlBuilder.streamUrl("https://addon.example/cfg?token=abc", "movie", "porndb:1"),
        )
        assertEquals(
            "https://addon.example/cfg/subtitles/Porn/jstrm:scene:1.json?token=abc",
            StremioUrlBuilder.subtitlesUrl(
                "https://addon.example/cfg?token=abc",
                "Porn",
                "jstrm:scene:1",
            ),
        )

        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"meta":{"id":"porndb:1","type":"movie","name":"Scene"}}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"streams":[{"url":"https://cdn.example/v.mp4"}]}"""))
        server.start()
        val client = HttpClient(OkHttp)
        try {
            val provider = StremioSourceProvider(
                id = "https://addon.example/cfg?token=abc",
                name = "Query Config Adult",
                manifestUrl = server.url("/cfg/manifest.json?token=abc").toString(),
                baseUrlStored = server.url("/cfg?token=abc").toString(),
                isAdult = true,
                client = client,
                json = json,
                cachedManifestJson = manifestJson,
            )

            assertNotNull(provider.getMeta("movie", "porndb:1"))
            assertEquals(1, provider.getStreams("movie", "porndb:1").size)
            val metaRequest = server.takeRequest()
            assertEquals("/cfg/meta/movie/porndb:1.json?token=abc", metaRequest.path)
            val streamRequest = server.takeRequest()
            assertEquals("/cfg/stream/movie/porndb:1.json?token=abc", streamRequest.path)
        } finally {
            client.close()
            server.shutdown()
        }
    }

    @Test
    fun empty_meta_stub_from_unrelated_adult_addon_is_not_a_valid_meta() {
        // OnlyPorn answers `{"meta":{}}` for PornTube's `porndb:` ids. That stub must not be
        // accepted as metadata, otherwise it races ahead of the real catalog provider and the
        // detail screen shows the raw id with no title/poster/description.
        assertNull(
            StremioMediaMapper.toMediaMeta(
                meta = StremioMeta(),
                requestedType = "movie",
                requestedId = "porndb:11969701",
            ),
        )
        assertNull(
            StremioMediaMapper.toMediaMeta(
                meta = StremioMeta(behaviorHints = com.everythingmedia.app.domain.model.StremioBehaviorHints()),
                requestedType = "movie",
                requestedId = "porndb:11969701",
            ),
        )
        val real = StremioMediaMapper.toMediaMeta(
            meta = StremioMeta(id = "porndb:11969701", type = "movie", name = "Real Title"),
            requestedType = "movie",
            requestedId = "porndb:11969701",
        )
        assertNotNull(real)
        assertEquals("Real Title", real?.name)
    }

    @Test
    fun provider_returns_null_for_empty_meta_stub_http_200() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"meta":{}}"""))
        server.start()
        val client = HttpClient(OkHttp)
        try {
            val provider = StremioSourceProvider(
                id = "onlyporn",
                name = "OnlyPorn",
                manifestUrl = server.url("/manifest.json").toString(),
                baseUrlStored = server.url("/").toString().trimEnd('/'),
                isAdult = true,
                client = client,
                json = json,
                cachedManifestJson = manifestJson,
            )
            assertNull(provider.getMeta("movie", "porndb:11969701"))
            assertEquals("/meta/movie/porndb:11969701.json", server.takeRequest().path)
        } finally {
            client.close()
            server.shutdown()
        }
    }

    @Test
    fun one_hung_adult_catalog_does_not_discard_fast_catalog_results() = runBlocking {
        val multiCatalogManifest = """
            {
              "id": "org.example.multicat",
              "version": "1.0.0",
              "name": "Adult Multi Catalog",
              "resources": ["catalog", "meta", "stream"],
              "types": ["Porn"],
              "behaviorHints": { "adult": true },
              "catalogs": [
                {
                  "type": "Porn",
                  "id": "fast",
                  "name": "Fast",
                  "extra": [{ "name": "search", "isRequired": true }]
                },
                {
                  "type": "Porn",
                  "id": "slow",
                  "name": "Slow",
                  "extra": [{ "name": "search", "isRequired": true }]
                }
              ]
            }
        """.trimIndent()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return if (path.contains("/slow/")) {
                    MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"metas":[{"id":"slow:1","type":"Porn","name":"Slow"}]}""")
                        .setBodyDelay(2, TimeUnit.SECONDS)
                } else {
                    MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"metas":[{"id":"fast:1","type":"Porn","name":"Fast"}]}""")
                }
            }
        }
        server.start()
        val client = HttpClient(OkHttp)
        try {
            val provider = StremioSourceProvider(
                id = "adult-multi",
                name = "Adult Multi Catalog",
                manifestUrl = server.url("/addon/manifest.json").toString(),
                baseUrlStored = server.url("/addon").toString(),
                isAdult = true,
                client = client,
                json = json,
                cachedManifestJson = multiCatalogManifest,
                searchCatalogTimeoutMs = 150L,
            )
            val started = System.nanoTime()
            val results = provider.search("test", null)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L

            assertEquals(listOf("fast:1"), results.map { it.id })
            assertTrue("search took ${elapsedMs}ms", elapsedMs < 1_500L)
        } finally {
            client.close()
            server.shutdown()
        }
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
