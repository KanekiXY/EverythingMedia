package com.everythingmedia.app.player

/**
 * Player overlay controls state. [cleanFullscreen] is only set by the deck's Hide Controls
 * action: it hides the deck and every secondary popup (Skip Intro, Up Next) until the user taps
 * the screen (or presses Back), even while paused. Auto-hide and a regular tap-to-hide only
 * toggle [showControls].
 */
data class PlayerControlsState(
    val showControls: Boolean = true,
    val cleanFullscreen: Boolean = false,
)

object PlayerOverlayPolicy {
    /** Single tap on the video surface, after the double-tap window has elapsed. */
    fun onSingleTap(state: PlayerControlsState): PlayerControlsState =
        if (state.cleanFullscreen || !state.showControls) {
            PlayerControlsState(showControls = true, cleanFullscreen = false)
        } else {
            state.copy(showControls = false)
        }

    /** Deck Hide Controls action: closes controls and enters clean fullscreen. */
    fun onHideControls(): PlayerControlsState =
        PlayerControlsState(showControls = false, cleanFullscreen = true)

    /** Auto-hide after inactivity; never overrides an explicit clean-fullscreen choice. */
    fun onAutoHide(state: PlayerControlsState): PlayerControlsState =
        if (state.cleanFullscreen || !state.showControls) state else state.copy(showControls = false)

    /** Back press while in clean fullscreen restores controls instead of leaving the player. */
    fun onBack(state: PlayerControlsState): PlayerControlsState? =
        if (state.cleanFullscreen) {
            PlayerControlsState(showControls = true, cleanFullscreen = false)
        } else {
            null
        }

    /** Shows the deck again when playback ends, preserving clean fullscreen if active. */
    fun onPlaybackEnded(state: PlayerControlsState): PlayerControlsState =
        if (state.cleanFullscreen) state else state.copy(showControls = true)

    /** Secondary popups (Skip Intro / Up Next) are hidden in clean fullscreen. */
    fun isCleanFullscreen(state: PlayerControlsState): Boolean = state.cleanFullscreen
}

/** Pure visibility rules for the near-end Up Next prompt. */
object UpNextPolicy {
    /** How long before the end of an episode the Up Next prompt appears. */
    const val NEAR_END_LEAD_MS = 35_000L

    fun isNearEnd(
        positionMs: Long,
        durationMs: Long,
        playbackEnded: Boolean,
        outroStartMs: Long? = null,
    ): Boolean {
        if (playbackEnded) return true
        val knownDuration = durationMs.takeIf { it > 0L }
        val outro = outroStartMs?.takeIf { marker ->
            marker > 0L && (knownDuration == null || marker < knownDuration)
        }
        if (outro != null && positionMs >= outro) return true
        if (knownDuration == null) return false
        val threshold = (knownDuration - NEAR_END_LEAD_MS).coerceAtLeast(0L)
        return positionMs >= threshold
    }

    /**
     * The prompt is visible near the end of a series episode unless suppressed (clean fullscreen,
     * open drawer/sheet, dismissed), while episodes are loading or failed, or a next episode is
     * known. When episodes loaded successfully with no next episode the prompt stays hidden.
     */
    fun shouldShowPrompt(
        nearEnd: Boolean,
        isSeries: Boolean,
        suppressed: Boolean,
        hasNextEpisode: Boolean,
        loading: Boolean,
        errorMessage: String?,
    ): Boolean {
        if (!nearEnd || !isSeries || suppressed) return false
        return loading || errorMessage != null || hasNextEpisode
    }
}
