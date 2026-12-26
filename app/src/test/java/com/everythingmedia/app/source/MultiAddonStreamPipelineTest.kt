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
 * Multi-addon stream resolution: zero-clash provider discovery/routing, isolated per-provider
 * fetching, scoped non-destructive dedup, per-provider partitioning, deterministic ordering,
 * strict id-prefix resource matching, provenance attachment, diagnostics, and stale-request
 * guarding.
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
        providerPriority: Int = 0,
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
        providerPriority = providerPriority,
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
                // Same-provider duplicate of the same URL with identical headers; must collapse
                // keeping the richer one.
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

        val outcome = StreamResolution.fetchAll(
            providers = listOf(addonA, addonB),
            type = "movie",
            id = "tt1",
            perAddonTimeoutMs = 2_000L,
            fetch = { provider, type, id -> provider.getStreams(type, id) },
        )

        // 4 unique sources: A(1080p deduped to one, 720p) + B(1080p proxy, 4K).
        assertEquals(4, outcome.streams.size)
        val byAddon = outcome.streams.groupBy { it.providerId }
        assertEquals(2, byAddon["addon-a"]?.size)
        assertEquals(2, byAddon["addon-b"]?.size)

        // The shared URL exists as two selectable variants, each keeping its own headers.
        val shared = outcome.streams.filter { it.url == "https://cdn.example/movie.mp4" }
        assertEquals(2, shared.size)
        assertEquals(
            mapOf("Referer" to "a.example"),
            shared.first { it.providerId == "addon-a" }.headers,
        )
        assertEquals(
            mapOf("Referer" to "b.example"),
            shared.first { it.providerId == "addon-b" }.headers,
        )
        // Same-provider duplicate collapsed to the richer stream.
        assertEquals(5, shared.first { it.providerId == "addon-a" }.seeders)
    }

    @Test
    fun same_provider_same_url_with_different_headers_kept_as_variants() = runBlocking {
        val provider = FakeProvider(id = "torrentio", name = "Torrentio TB") {
            listOf(
                link(
                    url = "https://debrid.example/stream.mp4",
                    name = "Debrid cached",
                    providerId = "torrentio",
                    headers = mapOf("Authorization" to "Bearer token-a"),
                ),
                link(
                    url = "https://debrid.example/stream.mp4",
                    name = "Debrid uncached",
                    providerId = "torrentio",
                    headers = mapOf("Authorization" to "Bearer token-b"),
                ),
            )
        }

        val outcome = StreamResolution.fetchAll(
            providers = listOf(provider),
            type = "movie",
            id = "tt1",
            perAddonTimeoutMs = 2_000L,
            fetch = { p, t, i -> p.getStreams(t, i) },
        )

        // Identical URL but different request headers: both variants must survive.
        assertEquals(2, outcome.streams.size)
        assertEquals(
            setOf("Bearer token-a", "Bearer token-b"),
            outcome.streams.map { it.headers.getValue("Authorization") }.toSet(),
        )
        // Distinct stable UIDs for selection/handoff.
        assertEquals(2, outcome.streams.map { StreamResolution.streamUid(it) }.distinct().size)
    }

    @Test
    fun cached_debrid_stream_never_hides_other_provider_streams() = runBlocking {
        val debrid = FakeProvider(id = "torrentio", name = "Torrentio TB") {
            listOf(
                link(
                    url = "https://debrid.example/v.mp4",
                    name = "Cached",
                    providerId = "torrentio",
                ),
            )
        }
        val scenefp = FakeProvider(id = "scenefp", name = "SceneFTP") {
            listOf(
                link(url = "ftp://scenefp.example/v.mp4", name = "FTP direct", providerId = "scenefp"),
                link(
                    url = "https://debrid.example/v.mp4",
                    name = "SceneFTP mirror",
                    providerId = "scenefp",
                ),
            )
        }

        val outcome = StreamResolution.fetchAll(
            providers = listOf(debrid, scenefp),
            type = "movie",
            id = "tt1",
            perAddonTimeoutMs = 2_000L,
            fetch = { p, t, i -> p.getStreams(t, i) },
        )

        assertEquals(3, outcome.streams.size)
        assertEquals(
            setOf("torrentio", "scenefp"),
            outcome.streams.map { it.providerId }.toSet(),
        )
        // The shared URL is present from both providers.
        assertEquals(
            2,
            outcome.streams.count { it.url == "https://debrid.example/v.mp4" },
        )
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

        val outcome = StreamResolution.fetchAll(
            providers = listOf(slow, fast),
            type = "movie",
            id = "tt1",
            perAddonTimeoutMs = 50L,
            fetch = { provider, type, id -> provider.getStreams(type, id) },
            onAddonResult = { addonResults.add(it) },
        )

        assertEquals(1, outcome.streams.size)
        assertEquals("https://fast.example/v.mp4", outcome.streams.single().url)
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

        val outcome = StreamResolution.fetchAll(
            providers = listOf(broken, ok),
            type = "movie",
            id = "tt1",
            perAddonTimeoutMs = 2_000L,
            fetch = { provider, type, id -> provider.getStreams(type, id) },
            onAddonResult = { addonResults.add(it) },
        )

        assertEquals(1, outcome.streams.size)
        assertEquals("https://ok.example/v.mp4", outcome.streams.single().url)
        assertEquals("boom", addonResults.first { it.addonId == "broken" }.error)
    }

    @Test
    fun partial_provider_failures_report_diagnostics_and_keep_responded_streams() = runBlocking {
        val slow = FakeProvider(id = "slow", name = "Slow Addon") {
            delay(300)
            listOf(link(url = "https://slow.example/v.mp4", providerId = "slow"))
        }
        val broken = FakeProvider(id = "broken", name = "Broken Addon") {
            throw IOException("boom")
        }
        val emptyProvider = FakeProvider(id = "empty", name = "Empty Addon") {
            emptyList()
        }
        val ok = FakeProvider(id = "ok", name = "Working Addon") {
            listOf(
                link(url = "https://ok.example/a.mp4", name = "A", providerId = "ok"),
                link(url = "https://ok.example/b.mp4", name = "B", providerId = "ok"),
            )
        }

        val outcome = StreamResolution.fetchAll(
            providers = listOf(slow, broken, emptyProvider, ok),
            type = "movie",
            id = "tt1",
            perAddonTimeoutMs = 50L,
            fetch = { provider, type, id -> provider.getStreams(type, id) },
        )

        assertEquals(2, outcome.streams.size)
        assertEquals(listOf("ok", "ok"), outcome.streams.map { it.providerId })
        val diagnostics = outcome.diagnostics
        assertEquals(4, diagnostics.providersQueried)
        assertEquals(1, diagnostics.responded)
        assertEquals(1, diagnostics.empty)
        assertEquals(1, diagnostics.timedOut)
        assertEquals(1, diagnostics.failed)
        assertEquals(2, diagnostics.dedupTotal)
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
        assertEquals("https://fresh.example/v.mp4", active.streams.single().url)
    }

    @Test
    fun torrentio_tb_and_scenefp_for_same_tt_id_both_contribute_streams() = runBlocking {
        val torrentio = FakeProvider(
            id = "https://torrentio.strem.fun",
            name = "Torrentio TB",
            priority = 0,
            resources = setOf("stream"),
            prefixes = listOf("tt"),
        ) {
            listOf(
                link(url = "https://debrid.example/1080.mp4", name = "1080p", providerId = "https://torrentio.strem.fun"),
                link(url = "https://debrid.example/4k.mp4", name = "4K", providerId = "https://torrentio.strem.fun"),
            )
        }
        val scenefp = FakeProvider(
            id = "https://scenefp.example",
            name = "SceneFTP",
            priority = 1,
            resources = setOf("stream"),
            prefixes = null, // unrestricted: null idPrefixes must never act as a blocklist
        ) {
            listOf(
                link(url = "ftp://scenefp.example/1080.mkv", name = "FTP 1080p", providerId = "https://scenefp.example"),
            )
        }
        val manager = SourceManager().apply { setProviders(listOf(torrentio, scenefp)) }

        // Both providers are eligible for the same tt id.
        val providers = manager.getProvidersFor("stream", "movie", "tt123", "")
        assertEquals(setOf("https://torrentio.strem.fun", "https://scenefp.example"), providers.map { it.id }.toSet())

        val outcome = StreamResolution.fetchAll(
            providers = providers,
            type = "movie",
            id = "tt123",
            perAddonTimeoutMs = 2_000L,
            fetch = { provider, type, id -> manager.getStreams(provider, type, id) },
        )

        assertEquals(3, outcome.streams.size)
        assertEquals(
            setOf("https://torrentio.strem.fun", "https://scenefp.example"),
            outcome.streams.map { it.providerId }.toSet(),
        )
        assertEquals(2, outcome.diagnostics.responded)
        assertEquals(
            listOf("Torrentio TB (2)", "SceneFTP (1)"),
            StreamResolution.groupProviders(outcome.streams).map { "${it.label} (${it.count})" },
        )
    }

    @Test
    fun duplicate_variant_configs_of_same_addon_kept_separately() = runBlocking {
        val configA = FakeProvider(
            id = "https://torrentio.strem.fun/a1b2c3/manifest.json",
            name = "Torrentio TB",
        ) {
            listOf(
                link(
                    url = "https://debrid.example/v.mp4",
                    name = "Config A",
                    providerId = "https://torrentio.strem.fun/a1b2c3/manifest.json",
                    headers = mapOf("Authorization" to "Bearer config-a"),
                ),
            )
        }
        val configB = FakeProvider(
            id = "https://torrentio.strem.fun/d4e5f6/manifest.json",
            name = "Torrentio TB",
        ) {
            listOf(
                link(
                    url = "https://debrid.example/v.mp4",
                    name = "Config B",
                    providerId = "https://torrentio.strem.fun/d4e5f6/manifest.json",
                    headers = mapOf("Authorization" to "Bearer config-b"),
                ),
            )
        }

        val outcome = StreamResolution.fetchAll(
            providers = listOf(configA, configB),
            type = "movie",
            id = "tt1",
            perAddonTimeoutMs = 2_000L,
            fetch = { p, t, i -> p.getStreams(t, i) },
        )

        // Two configs of the same addon family, same URL: both variants must remain selectable.
        assertEquals(2, outcome.streams.size)
        assertEquals(
            setOf("Bearer config-a", "Bearer config-b"),
            outcome.streams.map { it.headers.getValue("Authorization") }.toSet(),
        )
        assertEquals(2, outcome.streams.map { StreamResolution.streamUid(it) }.distinct().size)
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
    fun quality_options_list_every_stream_without_silent_best_stream_collapse() {
        val a1080 = link(
            url = "https://a.example/1080.mp4",
            name = "A 1080p",
            quality = "1080p",
            providerId = "a",
            providerName = "Addon A",
        )
        val a1080Alt = link(
            url = "https://a.example/1080-alt.mp4",
            name = "A 1080p alt",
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

        val options = StreamQualityOptions.build(listOf(b1080, a1080Alt, a1080))

        // Auto + one row per unique stream: nothing is collapsed behind a single "best".
        assertEquals(4, options.size)
        assertTrue(options.first().isAuto)
        val rows = options.drop(1)
        assertEquals(setOf("a", "b"), rows.map { it.stream.providerId }.toSet())
        assertEquals(3, rows.size)
        assertEquals(3, rows.map { it.key }.distinct().size)
    }

    @Test
    fun filter_chips_switch_without_losing_streams() {
        val streams = listOf(
            link(url = "https://torrentio.example/1.mp4", name = "T1", providerId = "torrentio", providerName = "Torrentio TB", providerPriority = 0),
            link(url = "https://torrentio.example/2.mp4", name = "T2", providerId = "torrentio", providerName = "Torrentio TB", providerPriority = 0),
            link(url = "https://scenefp.example/1.mp4", name = "S1", providerId = "scenefp", providerName = "SceneFTP", providerPriority = 1),
        )

        val chips = StreamResolution.groupProviders(streams)
        assertEquals(listOf("torrentio", "scenefp"), chips.map { it.key })
        assertEquals(listOf(2, 1), chips.map { it.count })

        // "All" never drops a provider.
        assertEquals(3, StreamResolution.filterByProvider(streams, null).size)
        // Switching to a provider chip keeps only that provider, without mutating the list.
        assertEquals(
            listOf("torrentio", "torrentio"),
            StreamResolution.filterByProvider(streams, "torrentio").map { it.providerId },
        )
        assertEquals(
            listOf("scenefp"),
            StreamResolution.filterByProvider(streams, "scenefp").map { it.providerId },
        )
        // The underlying list is untouched by any chip switch.
        assertEquals(3, streams.size)
    }
}
