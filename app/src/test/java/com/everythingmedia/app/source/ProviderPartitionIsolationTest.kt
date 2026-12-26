package com.everythingmedia.app.source

import com.everythingmedia.app.domain.model.Catalog
import com.everythingmedia.app.domain.model.MediaItem
import com.everythingmedia.app.domain.model.MediaMeta
import com.everythingmedia.app.domain.model.StreamLink
import com.everythingmedia.app.domain.model.Subtitle
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Zero-clash provider isolation: no provider may ever be dropped, merged, or shadowed because
 * another addon shares its instance id, name, URL, protocol, or payload. Partitions are keyed by
 * provider *instance* with deterministic disambiguation, provider-set signatures are collision
 * proof, chips stay individually selectable, and diagnostics report every queried addon.
 */
class ProviderPartitionIsolationTest {

    private class FakeProvider(
        override val id: String,
        override val name: String = id,
        override val priority: Int = 0,
        override val transportUrl: String = "https://$id.example/manifest.json",
        private val fetch: suspend () -> List<StreamLink> = { emptyList() },
    ) : SourceProvider {
        override val isEnabled: Boolean = true
        override val isAdult: Boolean = false

        override suspend fun getCatalogs(): List<Catalog> = emptyList()
        override suspend fun getCatalogItems(catalog: Catalog, extras: Map<String, String>): List<MediaItem> =
            emptyList()
        override suspend fun getMeta(type: String, id: String): MediaMeta? = null
        override suspend fun getStreams(type: String, id: String): List<StreamLink> = fetch()
        override suspend fun getSubtitles(type: String, id: String, videoId: String?): List<Subtitle> =
            emptyList()
        override suspend fun search(query: String, type: String?): List<MediaItem> = emptyList()
        override suspend fun healthCheck(): Boolean = true
    }

    private fun link(
        url: String,
        id: String = "",
        name: String = "Stream",
        providerId: String = "",
        providerName: String = "",
        headers: Map<String, String> = emptyMap(),
    ) = StreamLink(
        id = id,
        name = name,
        url = url,
        providerId = providerId,
        providerName = providerName,
        headers = headers,
    )

    @Test
    fun setProviders_keeps_every_provider_even_with_duplicate_instance_ids() = runBlocking {
        val first = FakeProvider(id = "shared", name = "First Instance") {
            listOf(link(url = "https://cdn.example/first.mp4", providerId = "shared"))
        }
        val second = FakeProvider(id = "shared", name = "Second Instance") {
            listOf(link(url = "https://cdn.example/second.mp4", providerId = "shared"))
        }
        val manager = SourceManager().apply { setProviders(listOf(first, second)) }

        // No silent drop: both instances stay enabled and queried.
        assertEquals(2, manager.getEnabled().size)
    }

    @Test
    fun same_id_instances_partition_without_collision_or_drop() = runBlocking {
        val first = FakeProvider(id = "https://torrentio.strem.fun/config-a", name = "Torrentio TB") {
            listOf(
                link(url = "https://debrid.example/a-1.mp4", providerId = "https://torrentio.strem.fun/config-a"),
                link(url = "https://debrid.example/a-2.mp4", providerId = "https://torrentio.strem.fun/config-a"),
            )
        }
        val second = FakeProvider(id = "https://torrentio.strem.fun/config-a", name = "Torrentio TB") {
            listOf(
                link(url = "https://debrid.example/b-1.mp4", providerId = "https://torrentio.strem.fun/config-a"),
            )
        }
        val manager = SourceManager().apply { setProviders(listOf(first, second)) }

        val outcome = StreamResolution.fetchAll(
            providers = manager.getEnabled(),
            type = "movie",
            id = "tt1",
            perAddonTimeoutMs = 2_000L,
            fetch = { p, t, i -> manager.getStreams(p, t, i) },
        )

        // Both instances contribute every raw stream; nothing is merged or dropped.
        assertEquals(3, outcome.streams.size)
        assertEquals(
            setOf(
                "https://debrid.example/a-1.mp4",
                "https://debrid.example/a-2.mp4",
                "https://debrid.example/b-1.mp4",
            ),
            outcome.streams.map { it.url }.toSet(),
        )
        assertEquals(2, outcome.diagnostics.responded)
        // Each kept stream has a unique selection UID even though the provider ids collide.
        assertEquals(3, outcome.streams.map { StreamResolution.streamUid(it) }.distinct().size)
    }

    @Test
    fun identical_raw_streams_from_same_id_instances_keep_unique_row_keys() = runBlocking {
        val raw = StreamLink(
            id = "https://torrentio.strem.fun/config-a:0:abc",
            name = "1080p",
            url = "https://debrid.example/v.mp4",
            providerId = "https://torrentio.strem.fun/config-a",
        )
        val first = FakeProvider(id = "https://torrentio.strem.fun/config-a", name = "Torrentio TB") {
            listOf(raw.copy(headers = mapOf("Authorization" to "Bearer a")))
        }
        val second = FakeProvider(id = "https://torrentio.strem.fun/config-a", name = "Torrentio TB") {
            listOf(raw.copy(headers = mapOf("Authorization" to "Bearer b")))
        }
        val manager = SourceManager().apply { setProviders(listOf(first, second)) }

        val outcome = StreamResolution.fetchAll(
            providers = manager.getEnabled(),
            type = "movie",
            id = "tt1",
            perAddonTimeoutMs = 2_000L,
            fetch = { p, t, i -> manager.getStreams(p, t, i) },
        )

        // Both variants survive (different request headers = different Debrid routes).
        assertEquals(2, outcome.streams.size)
        assertEquals(
            setOf("Bearer a", "Bearer b"),
            outcome.streams.map { it.headers.getValue("Authorization") }.toSet(),
        )
        // Row keys stay unique so the picker LazyColumn can never hit duplicate-key crashes.
        val rowKeys = outcome.streams.map { StreamResolution.rowKey(it) }
        assertEquals(2, rowKeys.distinct().size)
    }

    @Test
    fun blank_id_same_name_providers_kept_separately() = runBlocking {
        val first = FakeProvider(id = "", name = "Unidentified Addon") {
            listOf(link(url = "https://cdn.example/one.mp4", providerName = "Unidentified Addon"))
        }
        val second = FakeProvider(id = "", name = "Unidentified Addon") {
            listOf(link(url = "https://cdn.example/two.mp4", providerName = "Unidentified Addon"))
        }
        val manager = SourceManager().apply { setProviders(listOf(first, second)) }
        assertEquals(2, manager.getEnabled().size)

        val outcome = StreamResolution.fetchAll(
            providers = manager.getEnabled(),
            type = "movie",
            id = "tt1",
            perAddonTimeoutMs = 2_000L,
            fetch = { p, t, i -> manager.getStreams(p, t, i) },
        )

        assertEquals(2, outcome.streams.size)
        assertEquals(2, outcome.streams.map { StreamResolution.streamUid(it) }.distinct().size)
    }

    @Test
    fun provider_set_signature_is_collision_proof() {
        // Comma inside one id must never equal two ids separated by commas.
        assertNotEquals(
            StreamResolution.setSignature(listOf("https://a.example/x?g=a,b")),
            StreamResolution.setSignature(listOf("https://a.example/x?g=a", "b")),
        )
        // Length-prefixing keeps concatenations unambiguous.
        assertNotEquals(
            StreamResolution.setSignature(listOf("ab", "c")),
            StreamResolution.setSignature(listOf("a", "bc")),
        )
        // Order-independent and stable.
        assertEquals(
            StreamResolution.setSignature(listOf("z", "a")),
            StreamResolution.setSignature(listOf("a", "z")),
        )
        // Blank ids never contribute phantom members.
        assertEquals(
            StreamResolution.setSignature(listOf("a")),
            StreamResolution.setSignature(listOf("a", "")),
        )
        assertTrue(StreamResolution.setSignature(emptyList()).isNotBlank())
    }

    @Test
    fun per_addon_diagnostics_details_match_queried_order_and_dedup_kept() = runBlocking {
        val slow = FakeProvider(id = "slow", name = "Slow Addon") {
            delay(300)
            listOf(link(url = "https://slow.example/v.mp4", providerId = "slow"))
        }
        val broken = FakeProvider(id = "broken", name = "Broken Addon") {
            throw IOException("boom")
        }
        val emptyProvider = FakeProvider(id = "empty", name = "Empty Addon") { emptyList() }
        val ok = FakeProvider(id = "ok", name = "Working Addon") {
            listOf(
                link(url = "https://ok.example/v.mp4", providerId = "ok"),
                // Exact same-provider duplicate (same content + headers): collapses to one kept.
                link(url = "https://ok.example/v.mp4", providerId = "ok"),
            )
        }

        val outcome = StreamResolution.fetchAll(
            providers = listOf(slow, broken, emptyProvider, ok),
            type = "movie",
            id = "tt1",
            perAddonTimeoutMs = 50L,
            fetch = { p, t, i -> p.getStreams(t, i) },
        )

        val details = outcome.diagnostics.details
        // Details follow the queried order, one entry per provider, none silently omitted.
        assertEquals(listOf("slow", "broken", "empty", "ok"), details.map { it.addonId })
        assertTrue(details.first { it.addonId == "slow" }.timedOut)
        assertEquals("boom", details.first { it.addonId == "broken" }.error)
        assertEquals(0, details.first { it.addonId == "empty" }.raw)
        val okDetail = details.first { it.addonId == "ok" }
        assertEquals(2, okDetail.raw)
        // kept reflects the actual unique count for this provider, not the raw count.
        assertEquals(1, okDetail.kept)
        assertEquals(1, outcome.diagnostics.responded)
        assertEquals(1, outcome.diagnostics.empty)
        assertEquals(1, outcome.diagnostics.timedOut)
        assertEquals(1, outcome.diagnostics.failed)
        assertEquals(4, outcome.diagnostics.providersQueried)
    }

    @Test
    fun provider_chips_order_by_priority_and_disambiguate_duplicate_labels() {
        val configA = link(
            url = "https://torrentio-a.example/v.mp4",
            providerId = "config-a",
            providerName = "Torrentio TB",
        ).copy(providerPriority = 2, transportUrl = "https://torrentio-a.example/manifest.json")
        val configB = link(
            url = "https://torrentio-b.example/v.mp4",
            providerId = "config-b",
            providerName = "Torrentio TB",
        ).copy(providerPriority = 1, transportUrl = "https://torrentio-b.example/manifest.json")

        val chips = StreamResolution.groupProviders(listOf(configA, configB))

        // Lower priority first; both instances stay individually selectable.
        assertEquals(listOf("config-b", "config-a"), chips.map { it.key })
        assertEquals(
            listOf("Torrentio TB \u00b7 torrentio-b.example", "Torrentio TB \u00b7 torrentio-a.example"),
            chips.map { it.label },
        )
        assertEquals(listOf(1, 1), chips.map { it.count })
    }

    @Test
    fun duplicate_chip_labels_without_transport_fall_back_to_provider_key() {
        val a = link(url = "https://a.example/v.mp4", providerId = "key-a", providerName = "Same Name")
        val b = link(url = "https://b.example/v.mp4", providerId = "key-b", providerName = "Same Name")

        val chips = StreamResolution.groupProviders(listOf(a, b))

        assertEquals(2, chips.size)
        assertTrue(chips[0].label.endsWith("key-a"))
        assertTrue(chips[1].label.endsWith("key-b"))
    }

    @Test
    fun cross_provider_duplicates_with_same_url_and_hash_never_collapse() = runBlocking {
        val torrentio = FakeProvider(id = "torrentio", name = "Torrentio TB", priority = 0) {
            listOf(
                link(
                    url = "https://cdn.example/v.mp4",
                    providerId = "torrentio",
                    providerName = "Torrentio TB",
                ),
            )
        }
        val scenefp = FakeProvider(id = "scenefp", name = "SceneFTP", priority = 1) {
            listOf(
                link(
                    url = "https://cdn.example/v.mp4",
                    providerId = "scenefp",
                    providerName = "SceneFTP",
                ),
            )
        }

        val manager = SourceManager().apply { setProviders(listOf(torrentio, scenefp)) }
        val outcome = StreamResolution.fetchAll(
            providers = listOf(torrentio, scenefp),
            type = "movie",
            id = "tt1",
            perAddonTimeoutMs = 2_000L,
            fetch = { p, t, i -> manager.getStreams(p, t, i) },
        )

        // Same URL from two providers: two selectable entries, each with its own badge.
        assertEquals(2, outcome.streams.size)
        assertEquals(setOf("torrentio", "scenefp"), outcome.streams.map { it.providerId }.toSet())
        assertEquals(
            listOf("Torrentio TB (1)", "SceneFTP (1)"),
            StreamResolution.groupProviders(outcome.streams).map { "${it.label} (${it.count})" },
        )
    }
}
