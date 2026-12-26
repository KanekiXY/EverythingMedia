package com.everythingmedia.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossTypeSearchPolicyTest {

    private fun item(
        id: String,
        type: MediaType,
        types: Set<MediaType> = setOf(type),
        providerId: String = "addon-a",
        isAdult: Boolean = false,
        genres: List<String> = emptyList(),
    ) = MediaItem(
        id = id,
        type = type,
        name = "Item $id",
        types = types,
        isAdult = isAdult,
        genres = genres,
        providerId = providerId,
        providerName = providerId,
    )

    @Test
    fun type_aliases_normalize_to_canonical_media_types() {
        assertEquals(MediaType.TV, MediaTypeNormalizer.parseFilterType("tv"))
        assertEquals(MediaType.SERIES, MediaTypeNormalizer.parseFilterType("show"))
        assertEquals(MediaType.SERIES, MediaTypeNormalizer.parseFilterType("TV Show"))
        assertEquals(MediaType.ANIME, MediaTypeNormalizer.parseFilterType("Anime"))
        assertEquals(MediaType.ADULT, MediaTypeNormalizer.parseFilterType("Porn"))
        assertEquals(MediaType.ADULT, MediaTypeNormalizer.parseFilterType("xxx"))
    }

    @Test
    fun black_clover_series_catalog_with_anime_genre_matches_series_and_anime() {
        val blackCloverTypes = MediaTypeNormalizer.resolveTypes(
            rawType = "series",
            fallbackType = "series",
            genres = listOf("Anime", "Action", "Fantasy"),
            catalogType = "series",
            catalogName = "Popular Series",
        )

        assertTrue(MediaType.SERIES in blackCloverTypes)
        assertTrue(MediaType.ANIME in blackCloverTypes)
        assertTrue(MediaTypeNormalizer.matches(blackCloverTypes, MediaType.SERIES))
        assertTrue(MediaTypeNormalizer.matches(blackCloverTypes, MediaType.ANIME))
        assertTrue(MediaTypeNormalizer.matches(blackCloverTypes, MediaType.TV))
        assertFalse(MediaTypeNormalizer.matches(blackCloverTypes, MediaType.MOVIE))
        // Series remains inclusively anime unless a strict non-anime filter is requested.
        assertTrue(MediaTypeNormalizer.matches(blackCloverTypes, MediaType.SERIES, strictNonAnimeSeries = false))
        assertFalse(MediaTypeNormalizer.matches(blackCloverTypes, MediaType.SERIES, strictNonAnimeSeries = true))
    }

    @Test
    fun anime_catalog_and_anime_typed_items_are_queryable_for_series() {
        assertTrue(
            MediaTypeNormalizer.catalogMatchesType(
                catalogType = "series",
                requestedType = "anime",
                catalogName = "Series",
            )
        )
        assertTrue(
            MediaTypeNormalizer.catalogMatchesType(
                catalogType = "anime",
                requestedType = "series",
                catalogName = "Anime",
            )
        )
        val animeItemTypes = MediaTypeNormalizer.resolveTypes(
            rawType = "anime",
            genres = listOf("Action"),
            catalogType = "anime",
            catalogName = "Anime",
        )
        assertTrue(MediaTypeNormalizer.matches(animeItemTypes, MediaType.ANIME))
        assertTrue(MediaTypeNormalizer.matches(animeItemTypes, MediaType.SERIES))
        assertTrue(MediaTypeNormalizer.matches(animeItemTypes, MediaType.TV))
    }

    @Test
    fun anime_movies_typed_as_movie_stay_movie_and_anime_not_series() {
        val types = MediaTypeNormalizer.resolveTypes(
            rawType = "movie",
            genres = listOf("Anime", "Fantasy"),
            catalogType = "movie",
            addonName = "Anime Addon",
        )
        assertTrue(MediaType.MOVIE in types)
        assertTrue(MediaType.ANIME in types)
        assertFalse(MediaType.SERIES in types)
        assertTrue(MediaTypeNormalizer.matches(types, MediaType.MOVIE))
        assertTrue(MediaTypeNormalizer.matches(types, MediaType.ANIME))
        assertFalse(MediaTypeNormalizer.matches(types, MediaType.SERIES))
    }

    @Test
    fun black_clover_dedup_merges_series_and_anime_regardless_of_arrival_order() {
        val seriesItem = item(
            id = "tt7440726",
            type = MediaType.SERIES,
            types = MediaTypeNormalizer.resolveTypes("series", genres = listOf("Anime")),
        )
        val animeItem = item(
            id = "tt7440726",
            type = MediaType.ANIME,
            types = MediaTypeNormalizer.resolveTypes("anime", genres = listOf("Anime")),
            providerId = "addon-a",
        )

        val seriesFirst = SearchResultPolicy.filterAndMerge(
            items = listOf(seriesItem, animeItem),
            type = MediaType.ANIME,
            showAdult = true,
        )
        val animeFirst = SearchResultPolicy.filterAndMerge(
            items = listOf(animeItem, seriesItem),
            type = MediaType.ANIME,
            showAdult = true,
        )

        assertEquals(1, seriesFirst.size)
        assertEquals(1, animeFirst.size)
        assertEquals("tt7440726", seriesFirst.single().id)
        assertEquals("tt7440726", animeFirst.single().id)
        assertTrue(MediaType.ANIME in seriesFirst.single().allTypes)
        assertTrue(MediaType.SERIES in seriesFirst.single().allTypes)
        assertTrue(MediaType.ANIME in animeFirst.single().allTypes)
        assertTrue(MediaType.SERIES in animeFirst.single().allTypes)

        val asSeries = SearchResultPolicy.filterAndMerge(
            items = listOf(animeItem, seriesItem),
            type = MediaType.SERIES,
            showAdult = true,
        )
        assertEquals(1, asSeries.size)
        assertEquals("tt7440726", asSeries.single().id)
    }

    @Test
    fun same_id_series_and_anime_from_the_same_source_keep_all_type_hints() {
        val map = LinkedHashMap<String, MediaItem>()
        SearchResultPolicy.add(
            map,
            item(
                id = "tt7440726",
                type = MediaType.SERIES,
                types = setOf(MediaType.SERIES),
                genres = listOf("Action"),
            ),
        )
        SearchResultPolicy.add(
            map,
            item(
                id = "tt7440726",
                type = MediaType.ANIME,
                types = setOf(MediaType.ANIME),
                genres = listOf("Anime", "Action"),
            ),
        )

        assertEquals(1, map.size)
        val merged = map.values.single()
        assertTrue(MediaType.SERIES in merged.allTypes)
        assertTrue(MediaType.ANIME in merged.allTypes)
        assertEquals(listOf("Action", "Anime"), merged.genres)
    }

    @Test
    fun same_id_from_different_sources_and_adult_categories_stay_separate() {
        val map = LinkedHashMap<String, MediaItem>()
        SearchResultPolicy.add(map, item("id-1", MediaType.SERIES, providerId = "addon-a"))
        SearchResultPolicy.add(map, item("id-1", MediaType.ANIME, providerId = "addon-a"))
        // Series+Anime from the same source merged above; a second source remains a separate record.
        SearchResultPolicy.add(map, item("id-1", MediaType.SERIES, providerId = "addon-b"))
        SearchResultPolicy.add(
            map,
            item("id-1", MediaType.ADULT, types = setOf(MediaType.ADULT), providerId = "addon-a", isAdult = true),
        )

        assertEquals(3, map.size)
        val sfw = map.values.filterNot { it.isAdultContent }
        val adult = map.values.filter { it.isAdultContent }
        assertEquals(2, sfw.size)
        assertEquals(1, adult.size)
        assertEquals(MediaType.ADULT, adult.single().type)
    }
}
