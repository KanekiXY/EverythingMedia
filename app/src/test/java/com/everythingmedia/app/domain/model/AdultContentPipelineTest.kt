package com.everythingmedia.app.domain.model

import com.everythingmedia.app.source.stremio.StremioMediaMapper
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdultContentPipelineTest {

    @Test
    fun stremio_mapper_keeps_adult_meta_items_and_adult_hints() {
        val adultCatalog = Catalog(
            id = "xxx_recent",
            name = "XXX 4K - Recent",
            type = "Porn",
            addonId = "tpb",
            isAdult = true,
        )
        val item = StremioMediaMapper.toMediaItem(
            meta = StremioMetaItem(
                id = "xxx:scene-1",
                type = "Porn",
                name = "Scene",
                genres = listOf("MILF"),
                tags = listOf("4K"),
                behaviorHints = StremioBehaviorHints(adult = true),
            ),
            providerId = "tpb",
            providerName = "TPB 4K Porn",
            catalog = adultCatalog,
        )

        assertNotNull(item)
        item!!
        assertTrue(item.isAdult)
        assertTrue(item.isAdultContent)
        assertEquals(MediaType.ADULT, item.type)
        assertTrue(MediaType.ADULT in item.types)
        assertTrue(MediaType.ADULT in item.allTypes)
        assertEquals(listOf("MILF"), item.genres)
        assertEquals("tpb", item.providerId)
        assertEquals("TPB 4K Porn", item.providerName)
    }

    @Test
    fun adult_flag_from_catalog_or_type_alias_is_preserved_on_movie_items() {
        val onlyPornCatalog = Catalog(
            id = "eporner",
            name = "OnlyPorn: Eporner",
            type = "movie",
            addonId = "onlyporn",
            isAdult = true,
        )
        val item = StremioMediaMapper.toMediaItem(
            meta = StremioMetaItem(
                id = "eporner-1",
                type = "movie",
                name = "Adult Movie",
            ),
            providerId = "onlyporn",
            providerName = "OnlyPorn",
            catalog = onlyPornCatalog,
        )
        assertNotNull(item)
        item!!
        assertTrue(item.isAdultContent)
        assertEquals(MediaType.MOVIE, item.type)
        assertEquals(setOf(MediaType.MOVIE, MediaType.ADULT), item.types)

        val xxxAliasTypes = MediaTypeNormalizer.resolveTypes(
            rawType = "xxx",
            catalogType = "xxx",
        )
        assertTrue(MediaType.ADULT in xxxAliasTypes)
    }

    @Test
    fun adult_items_survive_search_merge_when_show_adult_is_enabled() {
        val adult = MediaItem(
            id = "scene-1",
            type = MediaType.ADULT,
            name = "Adult Scene",
            types = setOf(MediaType.ADULT),
            isAdult = true,
            providerId = "tpb",
            providerName = "TPB",
        )
        val sfw = MediaItem(
            id = "movie-1",
            type = MediaType.MOVIE,
            name = "SFW Movie",
            types = setOf(MediaType.MOVIE),
            providerId = "cinemeta",
            providerName = "Cinemeta",
        )

        val withAdult = SearchResultPolicy.filterAndMerge(
            items = listOf(sfw, adult),
            type = null,
            showAdult = true,
        )
        assertEquals(setOf("movie-1", "scene-1"), withAdult.map { it.id }.toSet())

        val adultOnlyFilter = SearchResultPolicy.filterAndMerge(
            items = listOf(sfw, adult),
            type = MediaType.ADULT,
            showAdult = true,
        )
        assertEquals(listOf("scene-1"), adultOnlyFilter.map { it.id })

        val hiddenAtPresentation = SearchResultPolicy.filterAndMerge(
            items = listOf(sfw, adult),
            type = null,
            showAdult = false,
        )
        assertEquals(listOf("movie-1"), hiddenAtPresentation.map { it.id })
        assertFalse(hiddenAtPresentation.any { it.isAdultContent })
    }

    @Test
    fun adult_items_survive_cached_catalog_row_serialization() {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val adult = MediaItem(
            id = "scene-42",
            type = MediaType.ADULT,
            name = "Cached Scene",
            genres = listOf("MILF"),
            types = setOf(MediaType.ADULT),
            isAdult = true,
            providerId = "tpb",
            providerName = "TPB 4K Porn",
        )
        val row = CachedCatalogRow(
            addonId = "tpb",
            catalogId = "xxx_recent",
            type = "Porn",
            title = "TPB 4K Porn · XXX 4K - Recent",
            providerName = "TPB 4K Porn",
            catalogName = "XXX 4K - Recent",
            catalogIsAdult = true,
            items = listOf(adult),
        )

        val decoded = json.decodeFromString<CachedCatalogRow>(json.encodeToString(row))

        assertTrue(decoded.catalogIsAdult)
        assertEquals(1, decoded.items.size)
        val cached = decoded.items.single()
        assertTrue(cached.isAdult)
        assertTrue(cached.isAdultContent)
        assertEquals(MediaType.ADULT, cached.type)
        assertEquals(setOf(MediaType.ADULT), cached.types)
        assertEquals(listOf("MILF"), cached.genres)
    }

    @Test
    fun adult_catalog_search_matches_adult_filter_even_with_movie_catalog_type() {
        assertTrue(
            MediaTypeNormalizer.catalogMatchesType(
                catalogType = "movie",
                requestedType = "adult",
                catalogName = "OnlyPorn: Eporner",
                addonId = "onlyporn",
                addonName = "OnlyPorn",
                isAdult = true,
            )
        )
        assertFalse(
            MediaTypeNormalizer.catalogMatchesType(
                catalogType = "movie",
                requestedType = "adult",
                catalogName = "Popular Movies",
                addonId = "cinemeta",
                addonName = "Cinemeta",
                isAdult = false,
            )
        )
    }

    @Test
    fun adult_toggle_filters_search_and_ui_policies_while_custom_ids_survive_merge() {
        val adultTpb = MediaItem(
            id = "jstrm:scene:1",
            type = MediaType.ADULT,
            name = "TPB Scene",
            poster = "https://img.example/poster.jpg",
            types = setOf(MediaType.ADULT),
            isAdult = true,
            rawType = "Porn",
            providerId = "tpb",
            providerName = "TPB 4K Porn",
        )
        val adultTpbDuplicate = MediaItem(
            id = "jstrm:scene:1",
            type = MediaType.ADULT,
            name = "TPB Scene",
            genres = listOf("MILF"),
            types = setOf(MediaType.ADULT),
            isAdult = true,
            rawType = "Porn",
            providerId = "tpb",
            providerName = "TPB 4K Porn",
        )
        // OnlyPorn uses catalog type `movie` with a custom porndb id and no tt/imdb id.
        val adultOnlyPorn = MediaItem(
            id = "porndb:scene-2",
            type = MediaType.MOVIE,
            name = "OnlyPorn Scene",
            types = setOf(MediaType.MOVIE, MediaType.ADULT),
            isAdult = true,
            rawType = "movie",
            providerId = "onlyporn",
            providerName = "OnlyPorn",
        )
        val sfw = MediaItem(
            id = "tt12345",
            type = MediaType.MOVIE,
            name = "SFW Movie",
            types = setOf(MediaType.MOVIE),
            providerId = "cinemeta",
            providerName = "Cinemeta",
        )
        val all = listOf(adultTpb, adultTpbDuplicate, adultOnlyPorn, sfw)

        val withAdult = SearchResultPolicy.filterAndMerge(all, type = null, showAdult = true)
        assertEquals(setOf("jstrm:scene:1", "porndb:scene-2", "tt12345"), withAdult.map { it.id }.toSet())
        val mergedAdult = withAdult.first { it.id == "jstrm:scene:1" }
        assertEquals("Porn", mergedAdult.requestType)
        assertTrue(mergedAdult.isAdultContent)
        assertEquals("https://img.example/poster.jpg", mergedAdult.poster)
        assertEquals(listOf("MILF"), mergedAdult.genres)
        assertEquals("porndb:scene-2", withAdult.first { it.providerId == "onlyporn" }.id)

        val withoutAdult = SearchResultPolicy.filterAndMerge(all, type = null, showAdult = false)
        assertEquals(listOf("tt12345"), withoutAdult.map { it.id })
        assertTrue(withoutAdult.none { it.isAdultContent })

        assertEquals(all, AdultContentPolicy.filterItems(all, adultContentEnabled = true))
        assertEquals(listOf(sfw), AdultContentPolicy.filterItems(all, adultContentEnabled = false))
        assertTrue(AdultContentPolicy.isAdultStored("movie", isAdult = true))
        assertTrue(AdultContentPolicy.isAdultStored("Porn", isAdult = false))
        assertTrue(AdultContentPolicy.isAdultStored("ADULT", isAdult = false))
        assertFalse(AdultContentPolicy.isAdultStored("movie", isAdult = false))

        val adultRow = CatalogRow(
            title = "TPB 4K Porn · XXX Recent",
            items = listOf(adultTpb),
            providerName = "TPB 4K Porn",
            catalog = Catalog(
                id = "xxx_recent",
                name = "XXX Recent",
                type = "Porn",
                addonId = "tpb",
                isAdult = true,
            ),
        )
        val mixedRow = CatalogRow(
            title = "OnlyPorn · Eporner",
            items = listOf(adultOnlyPorn, sfw),
            providerName = "OnlyPorn",
            catalog = Catalog(
                id = "eporner",
                name = "OnlyPorn: Eporner",
                type = "movie",
                addonId = "onlyporn",
                isAdult = true,
            ),
        )
        val sfwRow = CatalogRow(
            title = "Cinemeta · Popular",
            items = listOf(sfw),
            providerName = "Cinemeta",
            catalog = Catalog(
                id = "top",
                name = "Popular",
                type = "movie",
                addonId = "cinemeta",
                isAdult = false,
            ),
        )
        val rows = listOf(adultRow, mixedRow, sfwRow)

        val rowsWithAdult = HomeCatalogPolicy.filterRows(rows, hiddenKeys = emptySet(), showAdult = true)
        assertEquals(listOf("tpb:xxx_recent", "onlyporn:eporner", "cinemeta:top"), rowsWithAdult.map { row ->
            "${row.catalog!!.addonId}:${row.catalog!!.id}"
        })
        assertEquals(
            listOf("porndb:scene-2", "tt12345"),
            rowsWithAdult.first { it.catalog!!.addonId == "onlyporn" }.items.map { it.id },
        )

        val rowsWithoutAdult = HomeCatalogPolicy.filterRows(rows, hiddenKeys = emptySet(), showAdult = false)
        assertEquals(listOf("cinemeta"), rowsWithoutAdult.map { it.catalog!!.addonId })

        // A movie-type catalog that is not marked adult still hides adult movie items when disabled.
        val sfwTypeCatalogWithAdultItem = CatalogRow(
            title = "Mixed",
            items = listOf(adultOnlyPorn, sfw),
            providerName = "Mixed",
            catalog = Catalog(
                id = "mixed",
                name = "Mixed",
                type = "movie",
                addonId = "mixed",
                isAdult = false,
            ),
        )
        val filteredMixed = HomeCatalogPolicy.filterRow(
            row = sfwTypeCatalogWithAdultItem,
            hiddenKeys = emptySet(),
            showAdult = false,
        )
        assertEquals(listOf("tt12345"), filteredMixed?.items?.map { it.id })
        assertEquals(
            2,
            HomeCatalogPolicy.filterRow(sfwTypeCatalogWithAdultItem, emptySet(), showAdult = true)?.items?.size,
        )
    }
}
