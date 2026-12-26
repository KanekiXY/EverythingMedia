package com.everythingmedia.app.player

import com.everythingmedia.app.domain.model.SkipIntroConfig
import com.everythingmedia.app.domain.model.SkipIntroPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipIntroPolicyTest {

    @Test
    fun sanitized_config_clamps_inverted_and_out_of_range_windows() {
        val inverted = SkipIntroConfig.sanitized(enabled = true, startMs = 60_000L, endMs = 30_000L)
        assertEquals(60_000L, inverted.fallbackStartMs)
        assertEquals(61_000L, inverted.fallbackEndMs)

        val negative = SkipIntroConfig.sanitized(startMs = -5_000L, endMs = -1L)
        assertEquals(0L, negative.fallbackStartMs)
        assertEquals(1_000L, negative.fallbackEndMs)

        val huge = SkipIntroConfig.sanitized(startMs = Long.MAX_VALUE, endMs = Long.MAX_VALUE)
        assertEquals(SkipIntroConfig.MAX_WINDOW_MS, huge.fallbackEndMs)
        assertTrue(huge.fallbackEndMs > huge.fallbackStartMs)
    }

    @Test
    fun metadata_window_wins_when_valid() {
        val window = SkipIntroPolicy.resolveWindow(
            mediaType = "series",
            durationMs = 1_800_000L,
            introStartMs = 12_000L,
            introEndMs = 75_000L,
            config = SkipIntroConfig(enabled = true, fallbackStartMs = 0L, fallbackEndMs = 90_000L),
        )
        assertNotNull(window)
        assertEquals(12_000L, window!!.startMs)
        assertEquals(75_000L, window.endMs)
        assertTrue(window.fromMetadata)
    }

    @Test
    fun metadata_window_clamps_to_known_duration_and_rejects_out_of_bounds() {
        val clamped = SkipIntroPolicy.resolveWindow(
            mediaType = "movie",
            durationMs = 50_000L,
            introStartMs = 10_000L,
            introEndMs = 80_000L,
            config = SkipIntroConfig(),
        )
        assertEquals(50_000L, clamped?.endMs)
        assertTrue(clamped?.fromMetadata == true)

        val pastEnd = SkipIntroPolicy.resolveWindow(
            mediaType = "movie",
            durationMs = 40_000L,
            introStartMs = 40_000L,
            introEndMs = 90_000L,
            config = SkipIntroConfig(),
        )
        assertNull(pastEnd)
    }

    @Test
    fun missing_or_partial_metadata_falls_back_for_series_only() {
        val config = SkipIntroConfig(enabled = true, fallbackStartMs = 5_000L, fallbackEndMs = 85_000L)
        val seriesFallback = SkipIntroPolicy.resolveWindow(
            mediaType = "series",
            durationMs = 2_000_000L,
            introStartMs = null,
            introEndMs = 80_000L,
            config = config,
        )
        assertNotNull(seriesFallback)
        assertEquals(5_000L, seriesFallback!!.startMs)
        assertEquals(85_000L, seriesFallback.endMs)
        assertFalse(seriesFallback.fromMetadata)

        val animeFallback = SkipIntroPolicy.resolveWindow(
            mediaType = "ANIME",
            durationMs = 1_200_000L,
            introStartMs = null,
            introEndMs = null,
            config = config,
        )
        assertFalse(animeFallback!!.fromMetadata)

        val movieNoFallback = SkipIntroPolicy.resolveWindow(
            mediaType = "movie",
            durationMs = 1_200_000L,
            introStartMs = null,
            introEndMs = null,
            config = config,
        )
        assertNull(movieNoFallback)
    }

    @Test
    fun invalid_metadata_values_fall_back_safely() {
        val config = SkipIntroConfig(enabled = true, fallbackStartMs = 0L, fallbackEndMs = 90_000L)
        val negativeStart = SkipIntroPolicy.resolveWindow(
            mediaType = "series",
            durationMs = 2_000_000L,
            introStartMs = -100L,
            introEndMs = 60_000L,
            config = config,
        )
        assertNotNull(negativeStart)
        assertFalse(negativeStart!!.fromMetadata)
        assertEquals(90_000L, negativeStart.endMs)

        val zeroLength = SkipIntroPolicy.resolveWindow(
            mediaType = "series",
            durationMs = 2_000_000L,
            introStartMs = 30_000L,
            introEndMs = 30_000L,
            config = config,
        )
        assertFalse(zeroLength!!.fromMetadata)
    }

    @Test
    fun fallback_window_is_clamped_or_hidden_for_short_videos() {
        val config = SkipIntroConfig(enabled = true, fallbackStartMs = 0L, fallbackEndMs = 90_000L)
        val short = SkipIntroPolicy.resolveWindow(
            mediaType = "series",
            durationMs = 45_000L,
            introStartMs = null,
            introEndMs = null,
            config = config,
        )
        assertEquals(45_000L, short?.endMs)

        val shorterThanStart = SkipIntroPolicy.resolveWindow(
            mediaType = "series",
            durationMs = 2_000L,
            introStartMs = null,
            introEndMs = null,
            config = SkipIntroConfig(enabled = true, fallbackStartMs = 5_000L, fallbackEndMs = 90_000L),
        )
        assertNull(shorterThanStart)
    }

    @Test
    fun disabled_config_hides_even_metadata_windows() {
        val window = SkipIntroPolicy.resolveWindow(
            mediaType = "series",
            durationMs = 2_000_000L,
            introStartMs = 5_000L,
            introEndMs = 60_000L,
            config = SkipIntroConfig(enabled = false),
        )
        assertNull(window)
    }

    @Test
    fun visibility_respects_window_bounds_skip_and_suppression() {
        val window = SkipIntroConfig().let {
            SkipIntroPolicy.resolveWindow("series", 1_000_000L, 10_000L, 60_000L, it)!!
        }
        assertFalse(SkipIntroPolicy.shouldShow(9_999L, window, skipped = false, suppressed = false))
        assertTrue(SkipIntroPolicy.shouldShow(10_000L, window, skipped = false, suppressed = false))
        assertTrue(SkipIntroPolicy.shouldShow(59_999L, window, skipped = false, suppressed = false))
        assertFalse(SkipIntroPolicy.shouldShow(60_000L, window, skipped = false, suppressed = false))
        assertFalse(SkipIntroPolicy.shouldShow(20_000L, window, skipped = true, suppressed = false))
        assertFalse(SkipIntroPolicy.shouldShow(20_000L, window, skipped = false, suppressed = true))
        assertFalse(SkipIntroPolicy.shouldShow(20_000L, null, skipped = false, suppressed = false))
        assertEquals(60_000L, SkipIntroPolicy.skipTarget(window))
    }
}
