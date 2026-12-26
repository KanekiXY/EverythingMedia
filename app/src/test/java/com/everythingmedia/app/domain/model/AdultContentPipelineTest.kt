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
}
