package com.everythingmedia.app.domain.model

/**
 * User configuration for the Skip Intro control. Explicit intro markers supplied by metadata
 * always take precedence; this fallback window is only used for series/anime when the metadata
 * source does not provide valid timestamps (or provides partial/invalid ones).
 */
data class SkipIntroConfig(
    val enabled: Boolean = true,
    val fallbackStartMs: Long = DEFAULT_FALLBACK_START_MS,
    val fallbackEndMs: Long = DEFAULT_FALLBACK_END_MS,
) {
    companion object {
        const val DEFAULT_FALLBACK_START_MS = 0L
        const val DEFAULT_FALLBACK_END_MS = 90_000L
        const val MIN_WINDOW_MS = 1_000L
        const val MAX_WINDOW_MS = 30 * 60 * 1000L

        /**
         * Returns a bounds-safe configuration: start is clamped to `[0, MAX - MIN]`, end is
         * clamped to `[start + MIN, MAX]`, so persisted values can never produce a negative or
         * inverted intro window.
         */
        fun sanitized(
            enabled: Boolean = true,
            startMs: Long = DEFAULT_FALLBACK_START_MS,
            endMs: Long = DEFAULT_FALLBACK_END_MS,
        ): SkipIntroConfig {
            val safeStart = startMs.coerceIn(0L, MAX_WINDOW_MS - MIN_WINDOW_MS)
            val safeEnd = endMs.coerceIn(safeStart + MIN_WINDOW_MS, MAX_WINDOW_MS)
            return SkipIntroConfig(
                enabled = enabled,
                fallbackStartMs = safeStart,
                fallbackEndMs = safeEnd,
            )
        }
    }
}

/** A resolved intro interval in playback milliseconds. */
data class SkipIntroWindow(
    val startMs: Long,
    val endMs: Long,
    val fromMetadata: Boolean,
)

/** Pure resolver and visibility rules for the in-player Skip Intro pill. */
object SkipIntroPolicy {
    private val SERIES_TYPES = setOf("series", "anime", "tv")

    fun isSeriesType(mediaType: String?): Boolean =
        mediaType?.trim()?.lowercase() in SERIES_TYPES

    /**
     * Resolves the intro window for the current episode.
     *
     * - Returns null when the feature is disabled.
     * - Uses explicit metadata markers when both are present and valid (non-negative, end after
     *   start, start within the known duration). Markers past the known duration are clamped.
     * - Falls back to [SkipIntroConfig]'s window for series/anime when metadata is missing,
     *   partial or invalid. Movies and unknown types without markers never get a fallback window.
     */
    fun resolveWindow(
        mediaType: String?,
        durationMs: Long,
        introStartMs: Long?,
        introEndMs: Long?,
        config: SkipIntroConfig,
    ): SkipIntroWindow? {
        if (!config.enabled) return null
        val knownDuration = durationMs.takeIf { it > 0L }
        metadataWindow(introStartMs, introEndMs, knownDuration)?.let { return it }
        if (!isSeriesType(mediaType)) return null
        val safeConfig = SkipIntroConfig.sanitized(
            enabled = true,
            startMs = config.fallbackStartMs,
            endMs = config.fallbackEndMs,
        )
        var start = safeConfig.fallbackStartMs
        var end = safeConfig.fallbackEndMs
        if (knownDuration != null) {
            if (start >= knownDuration) return null
            end = end.coerceAtMost(knownDuration)
        }
        if (end <= start) return null
        return SkipIntroWindow(startMs = start, endMs = end, fromMetadata = false)
    }

    private fun metadataWindow(
        introStartMs: Long?,
        introEndMs: Long?,
        knownDuration: Long?,
    ): SkipIntroWindow? {
        if (introStartMs == null || introEndMs == null) return null
        if (introStartMs < 0L || introEndMs <= introStartMs) return null
        var end = introEndMs
        if (knownDuration != null) {
            if (introStartMs >= knownDuration) return null
            end = end.coerceAtMost(knownDuration)
        }
        if (end <= introStartMs) return null
        return SkipIntroWindow(startMs = introStartMs, endMs = end, fromMetadata = true)
    }

    fun isWithinWindow(positionMs: Long, window: SkipIntroWindow?): Boolean {
        if (window == null) return false
        return positionMs >= window.startMs && positionMs < window.endMs
    }

    /** True while the pill should be visible; [suppressed] covers clean fullscreen and overlays. */
    fun shouldShow(
        positionMs: Long,
        window: SkipIntroWindow?,
        skipped: Boolean,
        suppressed: Boolean,
    ): Boolean = !skipped && !suppressed && isWithinWindow(positionMs, window)

    /** Seeking to this position lands immediately after the intro. */
    fun skipTarget(window: SkipIntroWindow): Long = window.endMs
}
