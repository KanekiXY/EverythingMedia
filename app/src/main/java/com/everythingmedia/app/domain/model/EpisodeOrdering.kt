package com.everythingmedia.app.domain.model

object EpisodeOrdering {
    /** Seasons 1, 2, 3… ascending, with season 0 ("Specials") always last. */
    fun seasons(videos: List<Episode>): List<Int> {
        val keys = videos.map { it.season ?: 0 }.distinct()
        val positive = keys.filter { it > 0 }.sorted()
        return if (0 in keys) positive + 0 else positive
    }

    fun episodesForSeason(videos: List<Episode>, season: Int): List<Episode> =
        videos.filter { (it.season ?: 0) == season }
            .sortedWith(
                compareBy<Episode> { it.episode ?: Int.MAX_VALUE }
                    .thenBy { it.released ?: "" }
            )

    fun firstEpisode(videos: List<Episode>): Episode? =
        seasons(videos).firstOrNull()?.let { season ->
            episodesForSeason(videos, season).firstOrNull()
        }

    /**
     * Returns the episode that naturally follows the currently playing one in season/episode
     * order. Resolution prefers the stable episode id and falls back to the season/episode
     * numbers when a payload has no episode id. Specials sort last and never roll into season 1.
     */
    fun nextEpisode(
        videos: List<Episode>,
        currentEpisodeId: String?,
        currentSeason: Int?,
        currentEpisode: Int?,
    ): Episode? {
        if (videos.isEmpty()) return null
        val ordered = seasons(videos).flatMap { season -> episodesForSeason(videos, season) }
        val byId = currentEpisodeId
            ?.takeIf { it.isNotBlank() }
            ?.let { id -> ordered.indexOfFirst { it.id == id } }
            ?.takeIf { it >= 0 }
        val index = byId
            ?: if (currentSeason != null && currentEpisode != null) {
                ordered.indexOfFirst {
                    (it.season ?: 0) == currentSeason && it.episode == currentEpisode
                }.takeIf { it >= 0 }
            } else {
                null
            }
            ?: return null
        return ordered.getOrNull(index + 1)
    }
}
