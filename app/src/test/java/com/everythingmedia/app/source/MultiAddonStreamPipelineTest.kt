package com.everythingmedia.app.source

import com.everythingmedia.app.domain.model.Catalog
import com.everythingmedia.app.domain.model.MediaItem
import com.everythingmedia.app.domain.model.MediaMeta
import com.everythingmedia.app.domain.model.StremioIdPrefixMatcher
import com.everythingmedia.app.domain.model.StreamLink
import com.everythingmedia.app.domain.model.StreamQualityParser
import com.everythingmedia.app.domain.model.StreamSort
import com.everythingmedia.app.domain.model.Subtitle
import com.everythingmedia.app.player.StreamQualityOptions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections

/**
 * Multi-addon stream resolution: isolated per-addon fetching, composite-identity dedup that
 * never collapses cross-addon variants, deterministic ordering, strict id-prefix resource
 * matching, provenance attachment, and stale-request guarding.
 */
class MultiAddonStreamPipelineTest {

    private class FakeProvider(
        override val id: String,
        override val name: String = id,
        override val priority: Int = 0,
        override val isAdult: Boolean = false,
        override val transportUrl: String = "https://$id.example/manifest.json",
        private val resources: Set<String> = emptySet(),
        private val prefixes: List<String>? = null,
        private val fetch: suspend () -> List<StreamLink> = { emptyList() },
    ) : SourceProvider {
        override val isEnabled: Boolean = true

        override suspend fun getCatalogs(): List<Catalog> = emptyList()
        override suspend fun getCatalogItems(catalog: Catalog, extras: Map<String, String>): List<MediaItem> =
            emptyList()
        override suspend fun getMeta(type: String, id: String): MediaMeta? = null
        override suspend fun getStreams(type: String, id: String): List<StreamLink> = fetch()
        override suspend fun getSubtitles(type: String, id: String, videoId: String?): List<Subtitle> =
            emptyList()
        override suspend fun search(query: String, type: String?): List<MediaItem> = emptyList()
        override suspend fun healthCheck(): Boolean = true

        override suspend fun supportsResource(name: String, type: String?): Boolean =
            resources.isEmpty() || name in resources

        override suspend fun supportsId(type: String, id: String, resource: String?): Boolean =
            prefixes == null || prefixes.isEmpty() ||
                prefixes.any { prefix -> id.startsWith(prefix, ignoreCase = true) }
    }

    private fun link(
        url: String? = null,
        infoHash: String? = null,
        id: String = "",
        name: String = "Stream",
        providerId: String = "",
        providerName: String = "",
        headers: Map<String, String> = emptyMap(),
        quality: String? = null,
        seeders: Int? = null,
        sizeBytes: Long? = null,
    ) = StreamLink(
        id = id,
        name = name,
        url = url,
        infoHash = infoHash,
        providerId = providerId,
        providerName = providerName,
        headers = headers,
        quality = quality,
        seeders = seeders,
        sizeBytes = sizeBytes,
    )

    @Test
    fun two_addons_with_overlapping_and_distinct_streams_keep_both_variants() = runBlocking {
        val addonA = FakeProvider(id = "addon-a", name = "Addon A") {
            listOf(
                link(
                    url = "https://cdn.example/movie.mp4",
                    name = "1080p",
                    providerId = "addon-a",
                    headers = mapOf("Referer" to "a.example"),
                ),
                // Same-addon duplicate of the same URL; must collapse keeping the richer one.
                link(
                    url = "https://cdn.example/movie.mp4",
                    name = "1080p (seeded)",
                    providerId = "addon-a",
                    headers = mapOf("Referer" to "a.example"),
                    seeders = 5,
                ),
                link(url = "https://cdn.example/a-only.mp4", name = "720p", providerId = "addon-a"),
            )
        }
        val addonB = FakeProvider(id = "addon-b", name = "Addon B") {
            listOf(
                link(
                    url = "https://cdn.example/movie.mp4",
                    name = "1080p (proxy)",
                    providerId = "addon-b",
                    headers = mapOf("Referer" to "b.example"),
                ),
                link(url = "https://cdn.example/b-only.mp4", name = "4K", providerId = "addon-b"),
            )
        }

        val result = StreamResolution.fetchAll(
            providers = listOf(addonA, addonB),
            type = "movie",
            id = "tt1",
            perAddonTimeoutMs = 2_000L,
            fetch = { provider, type, id -> provider.getStreams(type, id) },
        )

        // 4 unique sources: A(1080p deduped to one, 720p) + B(1080p proxy, 4K).
        assertEquals(4, result.size)
        val byAddon = result.groupBy { it.providerId }
        assertEquals(2, byAddon["addon-a"]?.size)
        assertEquals(2, byAddon["addon-b"]?.size)

        // The shared URL exists as two selectable variants, each keeping its own headers.
        val shared = result.filter { it.url == "https://cdn.example/movie.mp4" }
        assertEquals(2, shared.size)
        assertEquals(
            mapOf("Referer" to "a.example"),
            shared.first { it.providerId == "addon-a" }.headers,
        )
        assertEquals(
            mapOf("Referer" to "b.example"),
            shared.first { it.providerId == "addon-b" }.headers,
        )
        // Same-addon duplicate collapsed to the richer stream.
        assertEquals(5, shared.first { it.providerId == "addon-a" }.seeders)
    }

    @Test
    fun one_addon_timing_out_never_cancels_or_clears_another_addon() = runBlocking {
        val slow = FakeProvider(id = "slow", name = "Slow Addon") {
            delay(300)
            listOf(link(url = "https://slow.example/v.mp4", providerId = "slow"))
        }
        val fast = FakeProvider(id = "fast", name = "Fast Addon") {
            listOf(link(url = "https://fast.example/v.mp4", providerId = "fast"))
        }
        val addonResults = Collections.synchronizedList(mutableListOf<StreamResolution.AddonFetchResult>())

        val result = StreamResolution.fetchAll(
            providers = listOf(slow, fast),
            type = "movie",
            id = "tt1",
            perAddonTimeoutMs = 50L,
            fetch = { provider, type, id -> provider.getStreams(type, id) },
            onAddonResult = { addonResults.add(it) },
        )

        assertEquals(1, result.size)
        assertEquals("https://fast.example/v.mp4", result.single().url)
        assertTrue(addonResults.first { it.addonId == "slow" }.timedOut)
        val fastResult = addonResults.first { it.addonId == "fast" }
        assertFalse(fastResult.timedOut)
        assertNull(fastResult.error)
    }

    @Test
    fun failing_addon_does_not_clear_other_addon_streams() = runBlocking {
        val broken = FakeProvider(id = "broken", name = "Broken Addon") {
            throw IOException("boom")
        }
        val ok = FakeProvider(id = "ok", name = "Working Addon") {
            listOf(link(url = "https://ok.example/v.mp4", providerId = "ok"))
        }
        val addonResults = Collections.synchronizedList(mutableListOf<StreamResolution.AddonFetchResult>())

        val result = StreamResolution.fetchAll(
            providers = listOf(broken, ok),
            type = "movie",
            id = "tt1",
            perAddonTimeoutMs = 2_000L,
            fetch = { provider, type, id -> provider.getStreams(type, id) },
            onAddonResult = { addonResults.add(it) },
        )

        assertEquals(1, result.size)
        assertEquals("https://ok.example/v.mp4", result.single().url)
        assertEquals("boom", addonResults.first { it.addonId == "broken" }.error)
    }

    @Test
    fun stale_request_token_suppresses_publish_after_newer_request_takes_over() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var publishes = 0
        var token = true

        val stale = async {
            StreamResolution.fetchAll(
                providers = listOf(
                    FakeProvider(id = "stale-addon") {
                        started.complete(Unit)
                        release.await()
                        listOf(link(url = "https://stale.example/v.mp4"))
                    }
                ),
                type = "movie",
                id = "tt1",
                perAddonTimeoutMs = 5_000L,
                fetch = { provider, type, id -> provider.getStreams(type, id) },
                isCurrentRequest = { token },
                onPublish = { publishes++ },
            )
        }

        started.await()
        // A newer request (episode selection / re-load) took over the picker.
        token = false
        release.complete(Unit)
        stale.await()
        assertEquals(0, publishes)

        val active = StreamResolution.fetchAll(
            providers = listOf(
                FakeProvider(id = "fresh-addon") {
                    listOf(link(url = "https://fresh.example/v.mp4"))
                }
            ),
            type = "movie",
            id = "tt1",
            perAddonTimeoutMs = 5_000L,
            fetch = { provider, type, id -> provider.getStreams(type, id) },
            isCurrentRequest = { true },
            onPublish = { publishes++ },
        )
        assertEquals(1, publishes)
        assertEquals("https://fresh.example/v.mp4", active.single().url)
    }

    @Test
    fun source_manager_attaches_immutable_provenance_to_returned_streams() = runBlocking {
        val provider = FakeProvider(
            id = "addon-x",
            name = "Addon X",
            priority = 7,
            transportUrl = "https://x.example/manifest.json",
        ) {
            // Bare stream without any provenance; SourceManager must stamp it.
            listOf(link(url = "https://cdn.example/v.mp4"))
        }
        val manager = SourceManager().apply { setProviders(listOf(provider)) }

        val streams = manager.getStreams(provider, "movie", "tt1")

        assertEquals(1, streams.size)
        assertEquals("addon-x", streams.single().providerId)
        assertEquals("Addon X", streams.single().providerName)
        assertEquals(7, streams.single().providerPriority)
        assertEquals("https://x.example/manifest.json", streams.single().transportUrl)
    }

    @Test
    fun strict_id_prefix_filter_excludes_non_matching_addons_but_keeps_preferred() = runBlocking {
        val jstrmAddon = FakeProvider(
            id = "jstrm-addon",
            name = "JSTRM Addon",
            priority = 0,
            resources = setOf("stream"),
            prefixes = listOf("jstrm:"),
        )
        val ttAddon = FakeProvider(
            id = "tt-addon",
            name = "TT Addon",
            priority = 1,
            resources = setOf("stream"),
            prefixes = listOf("tt"),
        )
        val manager = SourceManager().apply { setProviders(listOf(jstrmAddon, ttAddon)) }

        assertEquals(
            listOf("jstrm-addon"),
            manager.getProvidersFor("stream", "Porn", "jstrm:1", "").map { it.id },
        )
        assertEquals(
            listOf("tt-addon"),
            manager.getProvidersFor("stream", "movie", "tt123", "").map { it.id },
        )
        // The addon that supplied the catalog row is exempt from the prefix filter.
        assertEquals(
            listOf("jstrm-addon", "tt-addon"),
            manager.getProvidersFor("stream", "movie", "tt123", "jstrm-addon").map { it.id },
        )
        // Nothing matches -> fall back to the full candidate pool instead of zero streams.
        assertEquals(
            setOf("jstrm-addon", "tt-addon"),
            manager.getProvidersFor("stream", "movie", "weird:1", "").map { it.id }.toSet(),
        )
    }

    @Test
    fun null_or_empty_id_prefixes_match_everything_instead_of_blocking() {
        assertTrue(StremioIdPrefixMatcher.matches("jstrm:x", null))
        assertTrue(StremioIdPrefixMatcher.matches("jstrm:x", emptyList()))
        assertFalse(StremioIdPrefixMatcher.matches("jstrm:x", listOf("tt")))
        assertTrue(StremioIdPrefixMatcher.matches("tt123", listOf("tt")))
        assertTrue(StremioIdPrefixMatcher.matches("porndb:1", listOf("porndb:")))
    }

    @Test
    fun sorting_has_explicit_tie_breakers_across_addons() {
        val aAlpha = link(id = "1", name = "Alpha", providerId = "a", providerName = "Addon A")
        val aBeta = link(id = "2", name = "Beta", providerId = "a", providerName = "Addon A")
        val bAlpha = link(id = "3", name = "Alpha", providerId = "b", providerName = "Addon B")

        val sorted = StreamQualityParser.sort(
            listOf(bAlpha, aBeta, aAlpha),
            StreamSort.BEST_QUALITY,
        )

        assertEquals(listOf("Alpha", "Beta", "Alpha"), sorted.map { it.name })
        assertEquals(listOf("a", "a", "b"), sorted.map { it.providerId })
    }

    @Test
    fun quality_options_keep_per_addon_variants_inside_the_same_bucket() {
        val a1080 = link(
            url = "https://a.example/1080.mp4",
            name = "A 1080p",
            quality = "1080p",
            providerId = "a",
            providerName = "Addon A",
        )
        val b1080 = link(
            url = "https://b.example/1080.mp4",
            name = "B 1080p",
            quality = "1080p",
            providerId = "b",
            providerName = "Addon B",
        )

        val options = StreamQualityOptions.build(listOf(b1080, a1080))

        assertEquals(3, options.size)
        assertTrue(options.first().isAuto)
        val variants = options.drop(1)
        assertEquals(setOf("a", "b"), variants.map { it.stream.providerId }.toSet())
        assertEquals(listOf("Addon A", "Addon B"), variants.map { it.stream.providerName })
        assertEquals(2, variants.map { it.key }.distinct().size)
    }
}
