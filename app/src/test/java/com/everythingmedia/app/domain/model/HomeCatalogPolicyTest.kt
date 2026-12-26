package com.everythingmedia.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeCatalogPolicyTest {

    private fun catalogRow(
        addonId: String,
        catalogId: String,
        type: String = "movie",
        isAdult: Boolean = false,
        items: List<MediaItem> = listOf(
            MediaItem(
                id = "$addonId-$catalogId-item",
                type = MediaTypeNormalizer.primaryType(type),
                name = "Item",
                providerId = addonId,
            )
        ),
    ) = CatalogRow(
        title = "$addonId · $catalogId",
        items = items,
        providerName = addonId,
        catalog = Catalog(
            id = catalogId,
            name = catalogId,
            type = type,
            addonId = addonId,
            isAdult = isAdult,
        ),
    )

    @Test
    fun visibility_key_is_addon_type_catalog_and_catalogs_default_visible() {
        val key = HomeCatalogPolicy.key("addon-1", "series", "popular")
        assertEquals("addon-1:series:popular", key)
        assertEquals(
            "addon-1:series:popular",
            HomeCatalogPolicy.key(
                Catalog(id = "popular", name = "Popular", type = "series", addonId = "addon-1"),
            ),
        )
        assertTrue(HomeCatalogPolicy.isVisible(key, hiddenKeys = emptySet()))

        val hidden = HomeCatalogPolicy.applyToggle(emptySet(), key, visible = false)
        assertFalse(HomeCatalogPolicy.isVisible(key, hidden))
        val shownAgain = HomeCatalogPolicy.applyToggle(hidden, key, visible = true)
        assertTrue(HomeCatalogPolicy.isVisible(key, shownAgain))
        // New/newly installed catalog keys absent from the hidden set stay visible.
        assertTrue(HomeCatalogPolicy.isVisible("addon-2:movie:new", hidden))
    }

    @Test
    fun hiding_one_catalog_preserves_remaining_row_order_without_mutation() {
        val rows = listOf(
            catalogRow("addon-a", "movies"),
            catalogRow("addon-a", "series", type = "series"),
            catalogRow("addon-b", "anime", type = "anime"),
            catalogRow("addon-b", "documentaries"),
        )
        val hiddenSeries = HomeCatalogPolicy.applyToggle(
            emptySet(),
            HomeCatalogPolicy.key("addon-a", "series", "series"),
            visible = false,
        )

        val filtered = HomeCatalogPolicy.filterRows(
            rows = rows,
            hiddenKeys = hiddenSeries,
            showAdult = true,
        )
        assertEquals(
            listOf("movies", "anime", "documentaries"),
            filtered.map { it.catalog!!.id },
        )
        // Original list/catalogs are untouched (cache still has all rows).
        assertEquals(4, rows.size)

        val reset = HomeCatalogPolicy.filterRows(
            rows = rows,
            hiddenKeys = emptySet(),
            showAdult = true,
        )
        assertEquals(listOf("movies", "series", "anime", "documentaries"), reset.map { it.catalog!!.id })
    }

    @Test
    fun resetting_hidden_keys_shows_every_catalog_again() {
        val rows = listOf(
            catalogRow("addon-a", "movies"),
            catalogRow("addon-b", "series", type = "series"),
        )
        var hidden = emptySet<String>()
        rows.forEach { row ->
            val key = HomeCatalogPolicy.key(row.catalog!!)
            hidden = HomeCatalogPolicy.applyToggle(hidden, key, visible = false)
        }
        assertTrue(HomeCatalogPolicy.filterRows(rows, hidden, showAdult = true).isEmpty())

        hidden = emptySet() // Settings "Reset to all" clears the persisted hidden set.
        assertEquals(2, HomeCatalogPolicy.filterRows(rows, hidden, showAdult = true).size)
    }

    @Test
    fun adult_toggle_is_presentation_only_and_filters_rows_or_items() {
        val adult = MediaItem(
            id = "adult-1",
            type = MediaType.ADULT,
            name = "Adult",
            types = setOf(MediaType.ADULT),
            isAdult = true,
            providerId = "addon-a",
        )
        val sfw = MediaItem(
            id = "sfw-1",
            type = MediaType.MOVIE,
            name = "SFW",
            providerId = "addon-a",
        )
        val mixedRow = catalogRow(
            addonId = "addon-a",
            catalogId = "mixed",
            items = listOf(sfw, adult),
        )
        val adultCatalogRow = catalogRow(
            addonId = "addon-a",
            catalogId = "xxx",
            type = "Porn",
            isAdult = true,
            items = listOf(adult),
        )

        val visibleWithAdult = HomeCatalogPolicy.filterRows(
            listOf(mixedRow, adultCatalogRow),
            hiddenKeys = emptySet(),
            showAdult = true,
        )
        assertEquals(listOf("mixed", "xxx"), visibleWithAdult.map { it.catalog!!.id })
        assertEquals(2, visibleWithAdult.first().items.size)
        assertEquals(1, visibleWithAdult.last().items.size)

        val visibleWithoutAdult = HomeCatalogPolicy.filterRows(
            listOf(mixedRow, adultCatalogRow),
            hiddenKeys = emptySet(),
            showAdult = false,
        )
        assertEquals(listOf("mixed"), visibleWithoutAdult.map { it.catalog!!.id })
        assertEquals(listOf("sfw-1"), visibleWithoutAdult.single().items.map { it.id })
        // Source row/cache still contains the adult item; only the presentation row is filtered.
        assertEquals(2, mixedRow.items.size)
        assertNotNull(mixedRow.items.firstOrNull { it.isAdultContent })
    }

    @Test
    fun disabled_or_hidden_addon_rows_are_not_visible() {
        val rows = listOf(
            catalogRow("addon-a", "movies"),
            catalogRow("addon-b", "series", type = "series"),
        )
        val filter = HomeCatalogPolicy.filterRows(
            rows = rows,
            hiddenKeys = emptySet(),
            showAdult = true,
            visibleAddonIds = setOf("addon-b"),
        )
        assertEquals(listOf("addon-b"), filter.map { it.catalog!!.addonId })
        assertNull(
            HomeCatalogPolicy.filterRow(
                rows.first(),
                hiddenKeys = setOf(HomeCatalogPolicy.key("addon-a", "movie", "movies")),
                showAdult = true,
            )
        )
    }
}
