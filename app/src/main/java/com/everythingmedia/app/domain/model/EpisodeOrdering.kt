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
}
