package com.everythingmedia.app.ui.search

import com.everythingmedia.app.domain.model.Catalog
import com.everythingmedia.app.domain.model.MediaItem
import com.everythingmedia.app.domain.model.MediaMeta
import com.everythingmedia.app.domain.model.MediaType
import com.everythingmedia.app.domain.model.SearchResultPolicy
import com.everythingmedia.app.domain.model.StreamLink
import com.everythingmedia.app.domain.model.Subtitle
import com.everythingmedia.app.source.SearchAggregator
import com.everythingmedia.app.source.SourceProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression test: Torrentio must never overwrite or hide SceneFTP search results for the
 * same query/title/id, and both addons must appear in the aggregated list and SearchUiState.
 */
class SearchAddonIsolationTest {

    private class FakeSearchProvider(
        override val id: String,
        override val name: String,
        override val transportUrl: String,
        val results: List<MediaItem>,
    ) : SourceProvider {
        override val priority: Int = 0
        override val isEnabled: Boolean = true
        override val isAdult: Boolean = false

        override suspend fun getCatalogs(): List<Catalog> = emptyList()
        override suspend fun getCatalogItems(catalog: Catalog, extras: Map<String, String>): List<MediaItem> =
            emptyList()
        override suspend fun getMeta(type: String, id: String): MediaMeta? = null
        override suspend fun getStreams(type: String, id: String): List<StreamLink> = emptyList()
        override suspend fun getSubtitles(type: String, id: String, videoId: String?): List<Subtitle> =
            emptyList()
        override suspend fun search(query: String, type: String?): List<MediaItem> = results
        override suspend fun healthCheck(): Boolean = true
    }

    private fun item(
        id: String,
        name: String,
        providerId: String,
        providerName: String,
        type: MediaType = MediaType.MOVIE,
    ) = MediaItem(
        id = id,
        type = type,
        name = name,
        types = setOf(type),
        providerId = providerId,
        providerName = providerName,
    )

    @Test
    fun same_title_and_id_from_torrentio_and_scenefp_both_appear() = runBlocking {
        val torrentioUrl = "https://torrentio.strem.fun/manifest.json"
        val scenefpUrl = "https://scenefp.example/manifest.json"
        val torrentio = FakeSearchProvider(
            id = "https://torrentio.strem.fun",
            name = "Torrentio TB",
            transportUrl = torrentioUrl,
            results = listOf(
                item("tt1160419", "Dune", "https://torrentio.strem.fun", "Torrentio TB"),
            ),
        )
        val scenefp = FakeSearchProvider(
            id = "https://scenefp.example",
            name = "SceneFTP",
            transportUrl = scenefpUrl,
            results = listOf(
                item("tt1160419", "Dune", "https://scenefp.example", "SceneFTP"),
            ),
        )

        val finalList = SearchAggregator.aggregate(
            providers = listOf(torrentio, scenefp),
            query = "dune",
            type = null,
            showAdult = true,
        )

        assertEquals(2, finalList.size)
        assertEquals(
            setOf("https://torrentio.strem.fun", "https://scenefp.example"),
            finalList.map { it.providerId }.toSet(),
        )

        val uiState = SearchUiState(
            query = "dune",
            results = finalList,
            completedSources = 2,
            totalSources = 2,
        )
        assertEquals(2, uiState.results.size)
        assertTrue(uiState.results.any { it.providerName == "SceneFTP" })
        assertTrue(uiState.results.any { it.providerName == "Torrentio TB" })

        // The composite dedup key must differ for the same id/title from two addons.
        assertNotEquals(
            SearchResultPolicy.dedupKey(torrentio.results.single()),
            SearchResultPolicy.dedupKey(scenefp.results.single()),
        )
    }

    @Test
    fun empty_or_overlapping_torrentio_response_does_not_hide_scenefp_catalog_search() = runBlocking {
        val torrentio = FakeSearchProvider(
            id = "https://torrentio.strem.fun",
            name = "Torrentio TB",
            transportUrl = "https://torrentio.strem.fun/manifest.json",
            results = emptyList(),
        )
        val scenefp = FakeSearchProvider(
            id = "https://scenefp.example",
            name = "SceneFTP",
            transportUrl = "https://scenefp.example/manifest.json",
            results = listOf(
                item("tt1160419", "Dune", "https://scenefp.example", "SceneFTP"),
            ),
        )

        val finalList = SearchAggregator.aggregate(
            providers = listOf(torrentio, scenefp),
            query = "dune",
            type = null,
            showAdult = true,
        )

        assertEquals(1, finalList.size)
        assertEquals("SceneFTP", finalList.single().providerName)
        assertEquals(listOf("SceneFTP"), SearchUiState(results = finalList).results.map { it.providerName })
    }
}
