package com.everythingmedia.app.domain.model

import java.util.Locale

/**
 * Normalizes Stremio/addon type strings and genre hints into the app's canonical [MediaType]s.
 *
 * Stremio addons are inconsistent: an anime series may be catalogued as `series` with an
 * `Anime` genre, as `anime`, or as `tv`/`show`; adult catalogs use `Porn`, `xxx`, `nsfw` and
 * similar labels. Keeping every applicable classification in a set prevents exclusive
 * `type == selected` checks from silently hiding valid matches.
 */
object MediaTypeNormalizer {
    private val ADULT_TYPE_ALIASES = setOf(
        "adult", "xxx", "nsfw", "porn", "porno", "pornography", "erotic", "erotica",
        "hentai", "18+", "18plus", "x-rated", "xrated",
    )

    private val ADULT_KEYWORDS = listOf(
        "adult", "xxx", "nsfw", "porn", "erotic", "hentai", "18+", "x-rated",
    )

    private val SERIES_TYPE_ALIASES = setOf(
        "series", "serie", "show", "shows", "tvshow", "tvshows", "tv_show", "tv-show",
        "tv series", "tv-series", "tvseries", "tv show", "tv shows", "tv-show", "tv-shows",
    )

    private val MOVIE_TYPE_ALIASES = setOf("movie", "movies", "film", "films")
    private val ANIME_TYPE_ALIASES = setOf("anime", "animes", "animation-anime")
    private val TV_TYPE_ALIASES = setOf("tv", "channel", "channels", "live", "livetv", "live-tv")

    private val TOKEN_SPLIT = Regex("[^a-z0-9]+")

    /**
     * True for adult/NSFW type labels and adult-labelled addon/catalog slugs (for example
     * `Porn`, `xxx`, `nsfw`, `erotica`, `OnlyPorn`). Used only for classification, never to
     * discard items when the adult preference is enabled.
     */
    fun isAdultType(raw: String?): Boolean {
        val value = raw?.trim()?.lowercase(Locale.ROOT) ?: return false
        if (value.isEmpty()) return false
        if (value in ADULT_TYPE_ALIASES) return true
        val tokens = TOKEN_SPLIT.split(value).filter { it.isNotEmpty() }
        if (tokens.any { it in ADULT_TYPE_ALIASES }) return true
        return ADULT_KEYWORDS.any { keyword -> keyword.length >= 3 && value.contains(keyword) }
    }

    /** Broad text hint detection for manifest/catalog names and ids. */
    fun hasAdultHint(raw: String?): Boolean = isAdultType(raw)

    fun isAnimeHint(raw: String?): Boolean {
        val value = raw?.trim()?.lowercase(Locale.ROOT) ?: return false
        if (value.isBlank()) return false
        if (value in ANIME_TYPE_ALIASES) return true
        return TOKEN_SPLIT.split(value).any { it == "anime" || it == "animes" }
    }

    fun parseFilterType(raw: String?): MediaType? {
        val value = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            value in ADULT_TYPE_ALIASES -> MediaType.ADULT
            value in ANIME_TYPE_ALIASES -> MediaType.ANIME
            value in MOVIE_TYPE_ALIASES -> MediaType.MOVIE
            value in SERIES_TYPE_ALIASES -> MediaType.SERIES
            value in TV_TYPE_ALIASES -> MediaType.TV
            value == "other" || value == "unknown" -> MediaType.OTHER
            else -> null
        }
    }

    /**
     * Exact route/addon type. Preserves custom casing such as `Porn`, while converting legacy
     * rows that stored an enum name (`ADULT`, `MOVIE`, ...) back to their Stremio type.
     */
    fun routeType(raw: String?): String {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return "movie"
        if (MediaType.entries.any { it.name == value }) return value.lowercase(Locale.ROOT)
        return value
    }

    /** Primary type stored on domain models; preserves the app's existing enum mapping. */
    fun primaryType(rawType: String?, fallbackType: String? = null): MediaType {
        val fromRaw = parseFilterType(rawType)
        if (fromRaw != null) return fromRaw
        val rawBlank = rawType.isNullOrBlank()
        if (rawBlank) return parseFilterType(fallbackType) ?: MediaType.OTHER
        return MediaType.OTHER
    }

    /**
     * Resolves every canonical type an item belongs to. The primary type is derived from the
     * item's own `type` with the catalog `type` as fallback; genres/tags/catalog names can add
     * additional classifications (most importantly Anime on a Series item).
     */
    fun resolveTypes(
        rawType: String?,
        fallbackType: String? = null,
        genres: List<String> = emptyList(),
        tags: List<String> = emptyList(),
        catalogType: String? = null,
        catalogName: String? = null,
        catalogId: String? = null,
        addonId: String? = null,
        addonName: String? = null,
        isAdultHint: Boolean = false,
    ): Set<MediaType> {
        val base = primaryType(rawType, fallbackType ?: catalogType)
        val adult = isAdultHint ||
            isAdultType(rawType) ||
            isAdultType(fallbackType) ||
            isAdultType(catalogType) ||
            genres.any(::isAdultType) ||
            tags.any(::isAdultType)
        val animeHint = isAnimeHint(rawType) ||
            isAnimeHint(catalogType) ||
            isAnimeHint(catalogName) ||
            isAnimeHint(catalogId) ||
            isAnimeHint(addonId) ||
            isAnimeHint(addonName) ||
            genres.any(::isAnimeHint) ||
            tags.any(::isAnimeHint)

        val result = linkedSetOf<MediaType>()
        if (base != MediaType.OTHER) result += base
        if (base == MediaType.TV) result += MediaType.SERIES
        if (adult) result += MediaType.ADULT

        if (base == MediaType.ANIME || animeHint) {
            result += MediaType.ANIME
            val looksLikeMovie = base == MediaType.MOVIE || genres.any {
                it.trim().equals("movie", ignoreCase = true) ||
                    it.trim().equals("film", ignoreCase = true)
            }
            if (base == MediaType.MOVIE || looksLikeMovie) {
                result += MediaType.MOVIE
            } else {
                // Anime is series-first for cross-type filters; an anime series must remain
                // visible under both the Anime and Series chips.
                result += MediaType.SERIES
            }
        }

        if (result.isEmpty()) result += MediaType.OTHER
        return result
    }

    fun matches(
        itemTypes: Set<MediaType>,
        filter: MediaType?,
        strictNonAnimeSeries: Boolean = false,
    ): Boolean {
        if (filter == null) return true
        if (filter == MediaType.ADULT) return MediaType.ADULT in itemTypes
        if (filter == MediaType.SERIES && strictNonAnimeSeries) {
            return MediaType.SERIES in itemTypes && MediaType.ANIME !in itemTypes
        }
        if (filter in itemTypes) return true
        // `tv`/`show` and `series` are aliases in addon metadata; anime series count as
        // series unless the caller explicitly asks for strict non-anime series.
        if (filter == MediaType.TV) return MediaType.SERIES in itemTypes
        if (filter == MediaType.SERIES) {
            val animeSeries = MediaType.ANIME in itemTypes && MediaType.MOVIE !in itemTypes
            return animeSeries || MediaType.TV in itemTypes
        }
        return false
    }

    /**
     * Catalog-level matching for search. When Anime is selected we must still query generic
     * series/movie catalogs because their items only reveal their anime genre in the response.
     */
    fun catalogMatchesType(
        catalogType: String,
        requestedType: String?,
        catalogName: String? = null,
        catalogId: String? = null,
        genres: List<String> = emptyList(),
        addonId: String? = null,
        addonName: String? = null,
        isAdult: Boolean = false,
    ): Boolean {
        if (requestedType.isNullOrBlank()) return true
        val catalogTypes = resolveTypes(
            rawType = catalogType,
            genres = genres,
            catalogType = catalogType,
            catalogName = catalogName,
            catalogId = catalogId,
            addonId = addonId,
            addonName = addonName,
            isAdultHint = isAdult || isAdultType(catalogType),
        )
        val requested = parseFilterType(requestedType)
            ?: return catalogType.equals(requestedType.trim(), ignoreCase = true)
        return when (requested) {
            MediaType.ADULT -> isAdult || MediaType.ADULT in catalogTypes
            MediaType.ANIME -> catalogTypes.any {
                it == MediaType.ANIME || it == MediaType.SERIES || it == MediaType.MOVIE || it == MediaType.TV
            }
            MediaType.SERIES -> catalogTypes.any {
                it == MediaType.SERIES || it == MediaType.ANIME || it == MediaType.TV
            }
            MediaType.TV -> catalogTypes.any { it == MediaType.TV || it == MediaType.SERIES }
            MediaType.MOVIE -> catalogTypes.any { it == MediaType.MOVIE || it == MediaType.ANIME }
            MediaType.OTHER -> MediaType.OTHER in catalogTypes
        }
    }

    /** True when a resource's declared types can satisfy the requested type filter. */
    fun resourceTypesMatch(declaredTypes: List<String>, requestedType: String?): Boolean {
        if (requestedType.isNullOrBlank()) return true
        if (declaredTypes.isEmpty()) return true
        if (declaredTypes.any { it.equals(requestedType.trim(), ignoreCase = true) }) return true
        return declaredTypes.any { catalogMatchesType(it, requestedType) }
    }
}

/**
 * Stremio id-prefix matching (`manifest.idPrefixes` and per-resource `idPrefixes`). Custom
 * prefixes such as `jstrm:`, `porndb:` and `https://` must never be dropped or rewritten.
 */
object StremioIdPrefixMatcher {
    fun matches(id: String, prefixes: List<String>?): Boolean {
        val cleanPrefixes = prefixes.orEmpty()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (cleanPrefixes.isEmpty()) return true
        if (id.isBlank()) return false
        return cleanPrefixes.any { prefix ->
            id.startsWith(prefix) || id.startsWith(prefix, ignoreCase = true)
        }
    }

    fun matchingPrefixLength(id: String, prefixes: List<String>?): Int {
        return prefixes.orEmpty()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filter { id.startsWith(it) || id.startsWith(it, ignoreCase = true) }
            .maxOfOrNull { it.length } ?: 0
    }
}
