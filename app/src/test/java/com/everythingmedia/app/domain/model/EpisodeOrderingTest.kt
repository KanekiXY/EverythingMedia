package com.everythingmedia.app.domain.model

import com.everythingmedia.app.player.PlayerPayload
import com.everythingmedia.app.player.forEpisode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EpisodeOrderingTest {

    private fun ep(id: String, season: Int?, episode: Int?) = Episode(
        id = id,
        title = "Episode $id",
        season = season,
        episode = episode,
    )

    @Test
    fun next_episode_follows_season_and_episode_order() {
        val videos = listOf(
            ep("s2e1", 2, 1),
            ep("s1e2", 1, 2),
            ep("s1e1", 1, 1),
            ep("s0e1", 0, 1),
        )
        assertEquals("s1e2", EpisodeOrdering.nextEpisode(videos, "s1e1", 1, 1)?.id)
        assertEquals("s2e1", EpisodeOrdering.nextEpisode(videos, "s1e2", 1, 2)?.id)
        // Season 2's last episode rolls into season 0 (Specials last), not back into season 1.
        assertEquals("s0e1", EpisodeOrdering.nextEpisode(videos, "s2e1", 2, 1)?.id)
        // Final episode has no next.
        assertNull(EpisodeOrdering.nextEpisode(videos, "s0e1", 0, 1))
    }

    @Test
    fun next_episode_falls_back_to_season_numbers_without_id() {
        val videos = listOf(ep("a", 1, 1), ep("b", 1, 2), ep("c", 1, 3))
        assertEquals("b", EpisodeOrdering.nextEpisode(videos, null, 1, 1)?.id)
        assertEquals("c", EpisodeOrdering.nextEpisode(videos, "unknown-id", 1, 2)?.id)
        assertNull(EpisodeOrdering.nextEpisode(emptyList(), "a", 1, 1))
        assertNull(EpisodeOrdering.nextEpisode(videos, null, null, null))
    }

    @Test
    fun payload_for_episode_carries_markers_and_does_not_leak_between_episodes() {
        val first = Episode(
            id = "e1",
            title = "First",
            season = 1,
            episode = 1,
            introStartMs = 5_000L,
            introEndMs = 60_000L,
            outroStartMs = 2_400_000L,
        )
        val base = PlayerPayload(
            url = "https://example.com/e1.mp4",
            title = "Show",
            mediaId = "show-1",
            mediaType = "series",
            episodeId = "e1",
            season = 1,
            episode = 1,
        )
        val stream = StreamLink(url = "https://example.com/e1-1080.mp4", providerId = "addon")
        val switched = base.forEpisode(first, stream)
        assertEquals("https://example.com/e1-1080.mp4", switched.url)
        assertEquals(5_000L, switched.introStartMs)
        assertEquals(60_000L, switched.introEndMs)
        assertEquals(2_400_000L, switched.outroStartMs)

        val second = Episode(id = "e2", title = "Second", season = 1, episode = 2)
        val next = switched.forEpisode(second, StreamLink(url = "https://example.com/e2.mp4"))
        assertNull(next.introStartMs)
        assertNull(next.introEndMs)
        assertNull(next.outroStartMs)

        // Same-episode quality switch preserves markers already on the payload.
        val sameEpisode = switched.forEpisode(
            first.copy(introStartMs = null, introEndMs = null, outroStartMs = null),
            StreamLink(url = "https://example.com/e1-720.mp4"),
        )
        assertEquals(5_000L, sameEpisode.introStartMs)
        assertEquals(60_000L, sameEpisode.introEndMs)
        assertEquals(2_400_000L, sameEpisode.outroStartMs)
    }
}
