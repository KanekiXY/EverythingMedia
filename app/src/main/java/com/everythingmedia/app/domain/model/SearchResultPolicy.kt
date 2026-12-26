package com.everythingmedia.app.domain.model

/**
 * Pure filtering/ranking/deduplication rules for aggregated search results.
 *
 * A single Stremio id can be returned by more than one catalog of the same addon (for example
 * a `series` catalog and an `anime` catalog). Records are merged by canonical id + source so
 * type/genre hints are never lost just because one record arrived first.
 */
object SearchResultPolicy {
    fun canonicalId(item: MediaItem): String = item.id.trim()

    fun sourceKey(item: MediaItem): String =
        item.providerId.ifBlank { item.providerName }.trim().lowercase()

    /**
     * Adult and SFW records that happen to share an id stay separate, while series/anime
     * records from the same source merge into one multi-type item.
     */
    fun dedupKey(item: MediaItem): String {
        val category = if (item.isAdultContent) "adult" else "sfw"
        return "${sourceKey(item)}|${canonicalId(item)}|$category"
    }

    fun matchesType(item: MediaItem, filter: MediaType?, strictNonAnimeSeries: Boolean = false): Boolean =
        MediaTypeNormalizer.matches(item.allTypes, filter, strictNonAnimeSeries)

    fun matchesAdult(item: MediaItem, showAdult: Boolean): Boolean =
        showAdult || !item.isAdultContent

    fun merge(existing: MediaItem, incoming: MediaItem): MediaItem {
        val base = if (score(incoming) > score(existing)) incoming else existing
        val other = if (base === incoming) existing else incoming
        val allTypes = LinkedHashSet<MediaType>()
        allTypes += existing.types
        allTypes += incoming.types
        allTypes += existing.type
        allTypes += incoming.type
        if (existing.isAdult || incoming.isAdult) allTypes += MediaType.ADULT
        val genres = (existing.genres + incoming.genres)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
        return base.copy(
            name = base.name.ifBlank { other.name },
            poster = base.poster?.takeIf { it.isNotBlank() } ?: other.poster,
            background = base.background?.takeIf { it.isNotBlank() } ?: other.background,
            logo = base.logo?.takeIf { it.isNotBlank() } ?: other.logo,
            description = base.description?.takeIf { it.isNotBlank() } ?: other.description,
            year = base.year ?: other.year,
            runtime = base.runtime?.takeIf { it.isNotBlank() } ?: other.runtime,
            genres = genres,
            types = allTypes,
            isAdult = existing.isAdult || incoming.isAdult,
            rating = base.rating ?: other.rating,
            imdbId = base.imdbId?.takeIf { it.isNotBlank() } ?: other.imdbId,
            providerId = base.providerId.ifBlank { other.providerId },
            providerName = base.providerName.ifBlank { other.providerName },
            rawType = base.rawType.ifBlank { other.rawType },
        )
    }

    /** Adds an item to an existing dedup map, merging type/genre hints when needed. */
    fun add(map: MutableMap<String, MediaItem>, item: MediaItem) {
        val key = dedupKey(item)
        val existing = map[key]
        map[key] = if (existing == null) item else merge(existing, item)
    }

    fun filter(
        items: Iterable<MediaItem>,
        type: MediaType?,
        showAdult: Boolean,
        strictNonAnimeSeries: Boolean = false,
    ): List<MediaItem> = items.filter { item ->
        matchesAdult(item, showAdult) && matchesType(item, type, strictNonAnimeSeries)
    }

    fun filterAndMerge(
        items: Iterable<MediaItem>,
        type: MediaType?,
        showAdult: Boolean,
        strictNonAnimeSeries: Boolean = false,
    ): List<MediaItem> {
        val dedup = LinkedHashMap<String, MediaItem>()
        items.forEach { item ->
            if (matchesAdult(item, showAdult)) add(dedup, item)
        }
        return filter(dedup.values, type, showAdult = true, strictNonAnimeSeries = strictNonAnimeSeries)
    }

    private fun score(item: MediaItem): Int =
        (if (item.poster.isNullOrBlank()) 0 else 1) +
            (if (item.description.isNullOrBlank()) 0 else 1) +
            (if (item.genres.isNotEmpty()) 1 else 0) +
            (if (item.rating != null) 1 else 0)
}

/**
 * Single source of truth for applying the persistent `adultContentEnabled` preference to
 * presentation data. Callers must feed this from SettingsRepository rather than hardcoding.
 */
object AdultContentPolicy {
    fun isAdultStored(mediaType: String?, isAdult: Boolean): Boolean =
        isAdult ||
            MediaTypeNormalizer.isAdultType(mediaType) ||
            mediaType?.trim()?.equals("adult", ignoreCase = true) == true

    fun filterItems(items: List<MediaItem>, adultContentEnabled: Boolean): List<MediaItem> =
        if (adultContentEnabled) items else items.filterNot { it.isAdultContent }
}
