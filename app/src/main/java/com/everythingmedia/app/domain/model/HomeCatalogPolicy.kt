package com.everythingmedia.app.domain.model

/**
 * Presentation-layer rules for the Home catalog rows. Catalog visibility is stored as the set
 * of hidden `${addonId}:${type}:${catalogId}` keys; absence of a key means visible so newly
 * installed catalogs default to visible.
 */
object HomeCatalogPolicy {
    fun key(addonId: String, type: String, catalogId: String): String =
        "$addonId:$type:$catalogId"

    fun key(catalog: Catalog): String = key(catalog.addonId, catalog.type, catalog.id)

    fun applyToggle(hiddenKeys: Set<String>, key: String, visible: Boolean): Set<String> =
        if (visible) hiddenKeys - key else hiddenKeys + key

    fun isVisible(key: String, hiddenKeys: Set<String>): Boolean = key !in hiddenKeys

    fun isCatalogAdult(catalog: Catalog): Boolean =
        catalog.isAdult || MediaTypeNormalizer.isAdultType(catalog.type)

    fun filterRow(
        row: CatalogRow,
        hiddenKeys: Set<String>,
        showAdult: Boolean,
        visibleAddonIds: Set<String>? = null,
    ): CatalogRow? {
        val catalog = row.catalog
        if (catalog != null) {
            if (visibleAddonIds != null && catalog.addonId !in visibleAddonIds) return null
            if (!isVisible(key(catalog), hiddenKeys)) return null
            if (!showAdult && isCatalogAdult(catalog)) return null
        }
        if (showAdult) return row
        val filtered = row.items.filter { item ->
            !item.isAdultContent &&
                !MediaTypeNormalizer.isAdultType(catalog?.type)
        }
        if (filtered.isEmpty()) return null
        return if (filtered.size == row.items.size) row else row.copy(items = filtered)
    }

    /** Filters rows without reordering the remaining rows. */
    fun filterRows(
        rows: List<CatalogRow>,
        hiddenKeys: Set<String>,
        showAdult: Boolean,
        visibleAddonIds: Set<String>? = null,
    ): List<CatalogRow> = rows.mapNotNull { row ->
        filterRow(row, hiddenKeys, showAdult, visibleAddonIds)
    }
}
