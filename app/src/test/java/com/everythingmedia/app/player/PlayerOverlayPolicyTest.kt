package com.everythingmedia.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerOverlayPolicyTest {

    @Test
    fun single_tap_toggles_or_restores_controls() {
        val initial = PlayerControlsState()
        val hidden = PlayerOverlayPolicy.onSingleTap(initial)
        assertEquals(PlayerControlsState(showControls = false, cleanFullscreen = false), hidden)

        val restored = PlayerOverlayPolicy.onSingleTap(hidden)
        assertEquals(PlayerControlsState(showControls = true, cleanFullscreen = false), restored)
    }

    @Test
    fun hide_controls_enters_clean_fullscreen_and_tap_or_back_restores() {
        val clean = PlayerOverlayPolicy.onHideControls()
        assertFalse(clean.showControls)
        assertTrue(clean.cleanFullscreen)

        // Auto-hide/ended must not silently undo the explicit clean-fullscreen choice.
        assertEquals(clean, PlayerOverlayPolicy.onAutoHide(clean))
        assertEquals(clean, PlayerOverlayPolicy.onPlaybackEnded(clean))

        // Single tap restores controls and leaves clean mode.
        assertEquals(
            PlayerControlsState(showControls = true, cleanFullscreen = false),
            PlayerOverlayPolicy.onSingleTap(clean),
        )
        assertEquals(
            PlayerControlsState(showControls = true, cleanFullscreen = false),
            PlayerOverlayPolicy.onBack(clean),
        )
        assertNull(PlayerOverlayPolicy.onBack(PlayerControlsState()))
    }

    @Test
    fun auto_hide_only_hides_visible_controls() {
        assertEquals(
            PlayerControlsState(showControls = false, cleanFullscreen = false),
            PlayerOverlayPolicy.onAutoHide(PlayerControlsState(showControls = true)),
        )
        val alreadyHidden = PlayerControlsState(showControls = false)
        assertEquals(alreadyHidden, PlayerOverlayPolicy.onAutoHide(alreadyHidden))
    }

    @Test
    fun playback_end_shows_controls_when_not_clean_fullscreen() {
        val visible = PlayerControlsState(showControls = false, cleanFullscreen = false)
        assertEquals(
            PlayerControlsState(showControls = true, cleanFullscreen = false),
            PlayerOverlayPolicy.onPlaybackEnded(visible),
        )
    }

    @Test
    fun near_end_threshold_and_ended_state() {
        assertFalse(UpNextPolicy.isNearEnd(positionMs = 0L, durationMs = 1_000_000L, playbackEnded = false))
        assertTrue(
            UpNextPolicy.isNearEnd(
                positionMs = 1_000_000L - UpNextPolicy.NEAR_END_LEAD_MS,
                durationMs = 1_000_000L,
                playbackEnded = false,
            ),
        )
        assertFalse(
            UpNextPolicy.isNearEnd(
                positionMs = 1_000_000L - UpNextPolicy.NEAR_END_LEAD_MS - 1L,
                durationMs = 1_000_000L,
                playbackEnded = false,
            ),
        )
        assertTrue(UpNextPolicy.isNearEnd(positionMs = 0L, durationMs = 1_000_000L, playbackEnded = true))
        assertFalse(UpNextPolicy.isNearEnd(positionMs = 10_000L, durationMs = 0L, playbackEnded = false))
        // Very short clips show the prompt from the start (threshold clamps to 0).
        assertTrue(UpNextPolicy.isNearEnd(positionMs = 0L, durationMs = 10_000L, playbackEnded = false))
    }

    @Test
    fun outro_metadata_can_trigger_up_next_before_the_time_threshold() {
        // 1 hour episode, credits marker at 55 minutes, normally prompt would wait until 59:25.
        assertTrue(
            UpNextPolicy.isNearEnd(
                positionMs = 55 * 60_000L,
                durationMs = 60 * 60_000L,
                playbackEnded = false,
                outroStartMs = 55 * 60_000L,
            ),
        )
        assertFalse(
            UpNextPolicy.isNearEnd(
                positionMs = 54 * 60_000L,
                durationMs = 60 * 60_000L,
                playbackEnded = false,
                outroStartMs = 55 * 60_000L,
            ),
        )
        // Invalid outro markers (past duration, zero, unknown duration) fall back to the lead time.
        assertFalse(
            UpNextPolicy.isNearEnd(
                positionMs = 10_000L,
                durationMs = 1_000_000L,
                playbackEnded = false,
                outroStartMs = 2_000_000L,
            ),
        )
        assertTrue(
            UpNextPolicy.isNearEnd(
                positionMs = 55 * 60_000L,
                durationMs = 0L,
                playbackEnded = false,
                outroStartMs = 55 * 60_000L,
            ),
        )
    }

    @Test
    fun prompt_visibility_covers_loading_error_next_and_suppression() {
        assertFalse(
            UpNextPolicy.shouldShowPrompt(
                nearEnd = false,
                isSeries = true,
                suppressed = false,
                hasNextEpisode = true,
                loading = false,
                errorMessage = null,
            ),
        )
        assertFalse(
            UpNextPolicy.shouldShowPrompt(
                nearEnd = true,
                isSeries = false,
                suppressed = false,
                hasNextEpisode = true,
                loading = false,
                errorMessage = null,
            ),
        )
        assertTrue(
            UpNextPolicy.shouldShowPrompt(
                nearEnd = true,
                isSeries = true,
                suppressed = false,
                hasNextEpisode = true,
                loading = false,
                errorMessage = null,
            ),
        )
        // Loading and error states are visible even before a next episode is known.
        assertTrue(
            UpNextPolicy.shouldShowPrompt(
                nearEnd = true,
                isSeries = true,
                suppressed = false,
                hasNextEpisode = false,
                loading = true,
                errorMessage = null,
            ),
        )
        assertTrue(
            UpNextPolicy.shouldShowPrompt(
                nearEnd = true,
                isSeries = true,
                suppressed = false,
                hasNextEpisode = false,
                loading = false,
                errorMessage = "network failed",
            ),
        )
        // Loaded successfully with no next episode (e.g. series finale) stays hidden.
        assertFalse(
            UpNextPolicy.shouldShowPrompt(
                nearEnd = true,
                isSeries = true,
                suppressed = false,
                hasNextEpisode = false,
                loading = false,
                errorMessage = null,
            ),
        )
        assertFalse(
            UpNextPolicy.shouldShowPrompt(
                nearEnd = true,
                isSeries = true,
                suppressed = true,
                hasNextEpisode = true,
                loading = false,
                errorMessage = null,
            ),
        )
    }
}
