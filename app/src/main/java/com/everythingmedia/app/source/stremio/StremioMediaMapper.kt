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
        val itemName = meta.name?.takeIf { it.isNotBlank() } ?: return null
        val rawGenres = meta.genres.orEmpty()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val rawTags = meta.tags.orEmpty()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val adultHint = meta.behaviorHints?.adult == true ||
            catalog.isAdult ||
            MediaTypeNormalizer.isAdultType(meta.type) ||
            MediaTypeNormalizer.isAdultType(catalog.type) ||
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
        )
    }

    fun toMediaMeta(meta: StremioMeta): MediaMeta? {
        val metaId = meta.id?.takeIf { it.isNotBlank() } ?: return null
        val metaName = meta.name?.takeIf { it.isNotBlank() } ?: return null
        val mediaType = MediaTypeNormalizer.primaryType(meta.type)
        return MediaMeta(
            id = metaId,
            type = mediaType,
            name = metaName,
            poster = meta.poster,
            background = meta.background,
            description = meta.description,
            year = parseYear(meta.year, meta.releaseInfo, meta.released),
            runtime = meta.runtime,
            genres = meta.genres ?: emptyList(),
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
