package com.everythingmedia.app.source.stremio

import com.everythingmedia.app.domain.model.Catalog
import com.everythingmedia.app.domain.model.Episode
import com.everythingmedia.app.domain.model.MediaItem
import com.everythingmedia.app.domain.model.MediaMeta
import com.everythingmedia.app.domain.model.MediaType
import com.everythingmedia.app.domain.model.MediaTypeNormalizer
import com.everythingmedia.app.domain.model.StremioMeta
import com.everythingmedia.app.domain.model.StremioMetaItem

/** Maps raw Stremio catalog/meta payloads into domain models with multi-type hints. */
internal object StremioMediaMapper {
    private val YEAR_REGEX = Regex("(?:19|20)\\d{2}")
    private val SEASON_EPISODE_REGEX = Regex(":(\\d+):(\\d+)$")

    fun toMediaItem(
        meta: StremioMetaItem,
        providerId: String,
        providerName: String,
        catalog: Catalog,
    ): MediaItem? {
        val itemId = meta.id?.takeIf { it.isNotBlank() } ?: return null
        // Fall back to the id for a missing display name instead of dropping valid adult/custom
        // items; several addons omit optional metadata.
        val itemName = meta.name?.takeIf { it.isNotBlank() } ?: itemId
        val rawGenres = meta.genres.orEmpty()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val rawTags = meta.tags.orEmpty()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val rawType = catalog.type.trim().ifBlank { meta.type.orEmpty().trim() }
        val adultHint = meta.behaviorHints?.adult == true ||
            catalog.isAdult ||
            MediaTypeNormalizer.isAdultType(meta.type) ||
            MediaTypeNormalizer.isAdultType(catalog.type) ||
            MediaTypeNormalizer.isAdultType(catalog.id) ||
            MediaTypeNormalizer.isAdultType(catalog.name) ||
            rawGenres.any(MediaTypeNormalizer::isAdultType) ||
            rawTags.any(MediaTypeNormalizer::isAdultType)
        val types = MediaTypeNormalizer.resolveTypes(
            rawType = meta.type,
            fallbackType = catalog.type,
            genres = rawGenres,
            tags = rawTags,
            catalogType = catalog.type,
            catalogName = catalog.name,
            catalogId = catalog.id,
            addonId = providerId,
            addonName = providerName,
            isAdultHint = adultHint,
        )
        val primaryType = MediaTypeNormalizer.primaryType(meta.type, catalog.type)
        return MediaItem(
            id = itemId,
            type = primaryType,
            name = itemName,
            poster = meta.poster,
            background = meta.background,
            logo = meta.logo,
            description = meta.description,
            year = parseYear(meta.year, meta.releaseInfo, meta.released),
            genres = rawGenres,
            types = types,
            isAdult = adultHint || MediaType.ADULT in types,
            rating = meta.imdbRating?.toDoubleOrNull(),
            providerId = providerId,
            providerName = providerName,
            rawType = rawType,
        )
    }

    fun toMediaMeta(
        meta: StremioMeta,
        requestedType: String = "",
        requestedId: String = "",
    ): MediaMeta? {
        // Some adult addons answer HTTP 200 with `{"meta":{}}` for ids they do not own.
        // Treat an entirely empty meta payload as no metadata; synthesizing a title from the
        // requested id would otherwise let that stub win the concurrent meta lookup and hide
        // the real catalog provider's title/poster/description.
        val hasPayload = !meta.id.isNullOrBlank() ||
            !meta.name.isNullOrBlank() ||
            !meta.type.isNullOrBlank() ||
            !meta.poster.isNullOrBlank() ||
            !meta.background.isNullOrBlank() ||
            !meta.logo.isNullOrBlank() ||
            !meta.description.isNullOrBlank() ||
            !meta.year.isNullOrBlank() ||
            !meta.releaseInfo.isNullOrBlank() ||
            !meta.released.isNullOrBlank() ||
            !meta.runtime.isNullOrBlank() ||
            !meta.imdbRating.isNullOrBlank() ||
            !meta.genres.isNullOrEmpty() ||
            !meta.videos.isNullOrEmpty() ||
            !meta.cast.isNullOrEmpty() ||
            !meta.director.isNullOrEmpty() ||
            meta.behaviorHints?.adult == true
        if (!hasPayload) return null
        val metaId = meta.id?.takeIf { it.isNotBlank() }
            ?: requestedId.takeIf { it.isNotBlank() }
            ?: return null
        val metaName = meta.name?.takeIf { it.isNotBlank() } ?: metaId
        val rawType = meta.type?.takeIf { it.isNotBlank() } ?: requestedType
        val mediaType = MediaTypeNormalizer.primaryType(rawType, requestedType)
        val rawGenres = meta.genres ?: emptyList()
        val isAdult = meta.behaviorHints?.adult == true ||
            MediaTypeNormalizer.isAdultType(rawType) ||
            MediaTypeNormalizer.isAdultType(requestedType) ||
            rawGenres.any(MediaTypeNormalizer::isAdultType)
        return MediaMeta(
            id = metaId,
            type = mediaType,
            name = metaName,
            poster = meta.poster,
            background = meta.background,
            description = meta.description,
            year = parseYear(meta.year, meta.releaseInfo, meta.released),
            runtime = meta.runtime,
            genres = rawGenres,
            rating = meta.imdbRating?.toDoubleOrNull(),
            videos = meta.videos?.mapNotNull { v ->
                val vid = v.id?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val vtitle = v.title?.takeIf { it.isNotBlank() } ?: "Episode"
                val parsedSeasonEpisode = parseSeasonEpisode(vid)
                Episode(
                    id = vid,
                    title = vtitle,
                    season = v.season ?: parsedSeasonEpisode?.first,
                    episode = v.episode ?: parsedSeasonEpisode?.second,
                    overview = v.overview,
                    thumbnail = v.thumbnail,
                    released = v.released,
                    runtime = v.runtime,
                    introStartMs = v.introStartMs,
                    introEndMs = v.introEndMs,
                    outroStartMs = v.outroStartMs,
                )
            } ?: emptyList(),
            cast = meta.cast ?: emptyList(),
            director = meta.director ?: emptyList(),
            rawType = rawType,
            isAdult = isAdult,
        )
    }

    private fun parseYear(vararg candidates: String?): Int? {
        candidates.forEach { raw ->
            val match = raw?.let { YEAR_REGEX.find(it) } ?: return@forEach
            return match.value.toIntOrNull()
        }
        return null
    }

    private fun parseSeasonEpisode(videoId: String): Pair<Int, Int>? {
        val match = SEASON_EPISODE_REGEX.find(videoId) ?: return null
        val season = match.groupValues[1].toIntOrNull() ?: return null
        val episode = match.groupValues[2].toIntOrNull() ?: return null
        return season to episode
    }
}
