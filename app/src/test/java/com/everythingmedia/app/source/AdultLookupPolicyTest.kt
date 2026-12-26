package com.everythingmedia.app.source

import com.everythingmedia.app.domain.model.Catalog
import com.everythingmedia.app.domain.model.Episode
import com.everythingmedia.app.domain.model.MediaItem
import com.everythingmedia.app.domain.model.MediaMeta
import com.everythingmedia.app.domain.model.MediaType
import com.everythingmedia.app.domain.model.MediaTypeNormalizer
import com.everythingmedia.app.domain.model.StreamLink
import com.everythingmedia.app.domain.model.Subtitle
import com.everythingmedia.app.player.PlayerPayload
import com.everythingmedia.app.player.forEpisode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdultLookupPolicyTest {

    private class FakeProvider(
        override val id: String,
        override val name: String = id,
        override val priority: Int = 0,
        override val isEnabled: Boolean = true,
        override val isAdult: Boolean = false,
        private val resources: Map<String, List<String>> = mapOf(
            "meta" to listOf("movie", "series"),
            "stream" to listOf("movie", "series"),
        ),
        private val prefixes: List<String> = emptyList(),
    ) : SourceProvider {
        val idChecks = mutableListOf<Triple<String, String, String?>>()
        val metaRequests = mutableListOf<Pair<String, String>>()
        val streamRequests = mutableListOf<Pair<String, String>>()

        override suspend fun getCatalogs(): List<Catalog> = emptyList()

        override suspend fun getCatalogItems(catalog: Catalog, extras: Map<String, String>): List<MediaItem> =
            emptyList()

        override suspend fun getMeta(type: String, id: String): MediaMeta? {
            metaRequests += type to id
            return MediaMeta(
                id = id,
                type = MediaTypeNormalizer.primaryType(type),
                name = "Meta $id",
                rawType = type,
                isAdult = MediaTypeNormalizer.isAdultType(type),
            )
        }

        override suspend fun getStreams(type: String, id: String): List<StreamLink> {
            streamRequests += type to id
            return listOf(
                StreamLink(
                    id = "$id:stream",
                    name = "Stream",
                    url = "https://cdn.example/video.mp4",
                    providerId = this.id,
                    providerName = name,
                )
            )
        }

        override suspend fun getSubtitles(type: String, id: String, videoId: String?): List<Subtitle> =
            emptyList()

        override suspend fun search(query: String, type: String?): List<MediaItem> = emptyList()

        override suspend fun healthCheck(): Boolean = true

        override suspend fun supportsResource(name: String, type: String?): Boolean {
            val declared = resources[name] ?: return false
            return MediaTypeNormalizer.resourceTypesMatch(declared, type)
        }

        override suspend fun supportsId(type: String, id: String, resource: String?): Boolean {
            idChecks += Triple(type, id, resource)
            if (prefixes.isEmpty()) return true
            return prefixes.any { prefix -> id.startsWith(prefix, ignoreCase = true) }
        }
    }

    @Test
    fun source_manager_routes_custom_adult_type_and_id_to_matching_addon_first() = runBlocking {
        val otherAdult = FakeProvider(
            id = "other-adult",
            name = "Other Adult",
            priority = 0,
            isAdult = true,
            resources = mapOf(
                "meta" to listOf("Porn"),
                "stream" to listOf("Porn"),
            ),
            prefixes = listOf("other:"),
        )
        val matching = FakeProvider(
            id = "tpb",
            name = "TPB 4K Porn",
            priority = 5,
            isAdult = true,
            resources = mapOf(
                "meta" to listOf("Porn"),
                "stream" to listOf("Porn"),
            ),
            prefixes = listOf("jstrm:", "porndb:"),
        )
        val sfw = FakeProvider(
            id = "cinemeta",
            name = "Cinemeta",
            priority = 1,
            isAdult = false,
            resources = mapOf(
                "meta" to listOf("movie", "series"),
                "stream" to listOf("movie", "series"),
            ),
            prefixes = listOf("tt"),
        )
        val manager = SourceManager().apply {
            setProviders(listOf(otherAdult, matching, sfw))
        }

        val ordered = manager.getProvidersFor(
            resource = "stream",
            type = "Porn",
            id = "jstrm:scene:1",
            preferredProviderId = "",
        )

        // Strict id-prefix matching: only the addon whose declared prefixes accept the custom
        // id is queried; otherAdult declares `other:` and is excluded from the stream pool.
        assertEquals(listOf("tpb"), ordered.map { it.id })
        assertTrue(
            matching.idChecks.any { it == Triple("Porn", "jstrm:scene:1", "stream") },
        )
        assertTrue(
            otherAdult.idChecks.any { it == Triple("Porn", "jstrm:scene:1", "stream") },
        )
        assertFalse(sfw.idChecks.isNotEmpty())

        val streams = manager.getStreams(ordered.first(), "Porn", "jstrm:scene:1")
        assertEquals(1, streams.size)
        assertEquals(listOf("Porn" to "jstrm:scene:1"), matching.streamRequests)

        val meta = manager.getMeta(ordered.first(), "Porn", "jstrm:scene:1")
        assertEquals("Porn", meta?.rawType)
        assertTrue(meta?.isAdult == true)
        assertEquals(listOf("Porn" to "jstrm:scene:1"), matching.metaRequests)
    }

    @Test
    fun preferred_catalog_provider_wins_lookup_order() = runBlocking {
        val catalogProvider = FakeProvider(
            id = "catalog-provider",
            priority = 9,
            isAdult = true,
            resources = mapOf(
                "meta" to listOf("Porn", "movie"),
                "stream" to listOf("Porn", "movie"),
            ),
            prefixes = listOf("jstrm:"),
        )
        val prefixMatcher = FakeProvider(
            id = "prefix-provider",
            priority = 0,
            isAdult = true,
            resources = mapOf(
                "meta" to listOf("Porn", "movie"),
                "stream" to listOf("Porn", "movie"),
            ),
            prefixes = listOf("jstrm:"),
        )
        val manager = SourceManager().apply {
            setProviders(listOf(prefixMatcher, catalogProvider))
        }

        val ordered = manager.getProvidersFor(
            resource = "meta",
            type = "Porn",
            id = "jstrm:scene:1",
            preferredProviderId = "catalog-provider",
        )

        assertEquals(listOf("catalog-provider", "prefix-provider"), ordered.map { it.id })
        assertEquals(
            listOf(catalogProvider, prefixMatcher),
            SourceLookupPolicy.rankProviders(
                providers = listOf(prefixMatcher, catalogProvider),
                preferredProviderId = "",
                idMatchedProviderIds = setOf("catalog-provider"),
            ),
        )
    }

    @Test
    fun provider_access_policy_gates_only_adult_providers() {
        val adult = FakeProvider(id = "adult", isAdult = true)
        val sfw = FakeProvider(id = "sfw", isAdult = false)
        val all = listOf(adult, sfw)

        assertEquals(listOf("adult", "sfw"), ProviderAccessPolicy.filterProviders(all, true).map { it.id })
        assertEquals(listOf("sfw"), ProviderAccessPolicy.filterProviders(all, false).map { it.id })
        assertTrue(ProviderAccessPolicy.skippedAdultProviders(all, true).isEmpty())
        assertEquals(listOf("adult"), ProviderAccessPolicy.skippedAdultProviders(all, false).map { it.id })
    }

    @Test
    fun player_payload_preserves_adult_flag_and_raw_type_for_episode_handoff() {
        val payload = PlayerPayload(
            url = "https://cdn.example/episode-1.mp4",
            title = "Scene",
            mediaId = "jstrm:scene:1",
            episodeId = "jstrm:scene:1:1:1",
            mediaType = "adult",
            rawType = "Porn",
            isAdult = true,
            providerId = "tpb",
        )

        val next = payload.forEpisode(
            episode = Episode(id = "jstrm:scene:1:1:2", title = "Next", season = 1, episode = 2),
            stream = StreamLink(
                url = "https://cdn.example/episode-2.mp4",
                providerId = "tpb",
                providerName = "TPB 4K Porn",
            ),
        )

        assertEquals("adult", next.mediaType)
        assertEquals("Porn", next.rawType)
        assertTrue(next.isAdult)
        assertEquals("jstrm:scene:1:1:2", next.episodeId)

        val json = Json { encodeDefaults = true }
        val decoded = json.decodeFromString<PlayerPayload>(json.encodeToString(payload))
        assertEquals("Porn", decoded.rawType)
        assertTrue(decoded.isAdult)
        assertEquals("adult", decoded.mediaType)
    }
}
