package com.everythingmedia.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackSelectionDefaultsTest {

    private fun audio(
        index: Int,
        language: String? = null,
        label: String? = null,
        default: Boolean = false,
        supported: Boolean = true,
    ) = TrackCandidate(
        groupIndex = index,
        trackIndex = 0,
        label = label,
        language = language,
        selectionFlags = if (default) 1 else 0,
        supported = supported,
    )

    private fun text(
        index: Int,
        language: String? = null,
        label: String? = null,
        forced: Boolean = false,
        commentary: Boolean = false,
        default: Boolean = false,
        supported: Boolean = true,
    ) = TrackCandidate(
        groupIndex = index,
        trackIndex = 0,
        label = label,
        language = language,
        selectionFlags = (if (default) 1 else 0) or (if (forced) 2 else 0),
        roleFlags = if (commentary) 8 else 0,
        supported = supported,
    )

    @Test
    fun animeDetectionCoversMediaTypeAndGenres() {
        assertTrue(TrackSelectionDefaults.isAnime("anime"))
        assertTrue(TrackSelectionDefaults.isAnime("ANIME"))
        assertTrue(TrackSelectionDefaults.isAnime("series", listOf("Anime")))
        assertTrue(TrackSelectionDefaults.isAnime("movie", listOf("Action, Anime")))
        assertTrue(TrackSelectionDefaults.isAnime(null, listOf("Anime & Adventure")))
        assertFalse(TrackSelectionDefaults.isAnime("series", listOf("Action", "Drama")))
        assertFalse(TrackSelectionDefaults.isAnime("movie", listOf("Animation")))
        assertFalse(TrackSelectionDefaults.isAnime(null, emptyList()))
    }

    @Test
    fun standardTitlePrefersEnglishAudioAndEnglishSubtitles() {
        val plan = TrackSelectionDefaults.selectDefaultTracks(
            mediaType = "series",
            genres = listOf("Drama"),
            audioTracks = listOf(audio(0, language = "ja"), audio(1, language = "en")),
            textTracks = listOf(text(0, language = "fr"), text(1, language = "en")),
        )
        assertFalse(plan.preferences.isAnime)
        assertEquals(listOf("en"), plan.preferences.audioLanguages)
        assertEquals(listOf("en"), plan.preferences.textLanguages)
        assertEquals(1, plan.audioTrack?.groupIndex)
        assertEquals(1, plan.textTrack?.groupIndex)
        assertFalse(plan.textShouldBeDisabled)
    }

    @Test
    fun animePrefersJapaneseAudioAndFallsBackToEnglish() {
        val plan = TrackSelectionDefaults.selectDefaultTracks(
            mediaType = "anime",
            audioTracks = listOf(audio(0, language = "en"), audio(1, language = "ja")),
            textTracks = listOf(text(0, language = "en")),
        )
        assertTrue(plan.preferences.isAnime)
        assertEquals(listOf("ja", "en"), plan.preferences.audioLanguages)
        assertEquals(1, plan.audioTrack?.groupIndex)
        assertEquals(0, plan.textTrack?.groupIndex)

        val englishOnly = TrackSelectionDefaults.selectDefaultTracks(
            mediaType = "series",
            genres = listOf("Anime"),
            audioTracks = listOf(audio(0, language = "en"), audio(1, language = "fr")),
            textTracks = emptyList(),
        )
        assertEquals(0, englishOnly.audioTrack?.groupIndex)
    }

    @Test
    fun languageTagsAndLabelsNormalize() {
        assertEquals("en", TrackSelectionDefaults.normalizeLanguage("eng"))
        assertEquals("en", TrackSelectionDefaults.normalizeLanguage("en-US"))
        assertEquals("en", TrackSelectionDefaults.normalizeLanguage("English"))
        assertEquals("ja", TrackSelectionDefaults.normalizeLanguage("jpn"))
        assertEquals("ja", TrackSelectionDefaults.normalizeLanguage("ja-JP"))
        assertEquals("fr", TrackSelectionDefaults.normalizeLanguage("fre"))
        assertEquals("fr", TrackSelectionDefaults.normalizeLanguage("fra"))
        assertEquals("de", TrackSelectionDefaults.normalizeLanguage("ger"))
        assertEquals("de", TrackSelectionDefaults.normalizeLanguage("deu"))
        assertNull(TrackSelectionDefaults.normalizeLanguage("und"))
        assertNull(TrackSelectionDefaults.normalizeLanguage("unknown"))
        assertNull(TrackSelectionDefaults.normalizeLanguage(""))
        assertNull(TrackSelectionDefaults.normalizeLanguage(null))

        assertEquals("ja", TrackSelectionDefaults.languageFromLabel("Japanese 5.1"))
        assertEquals("en", TrackSelectionDefaults.languageFromLabel("English · HI"))
        assertEquals("es", TrackSelectionDefaults.languageFromLabel("Español (Latino)"))
        assertEquals("en", TrackSelectionDefaults.resolveLanguage("und", "English"))
        assertNull(TrackSelectionDefaults.resolveLanguage("und", "Track 1"))
        assertEquals("English", TrackSelectionDefaults.languageDisplayName("eng"))
        assertEquals("Japanese", TrackSelectionDefaults.languageDisplayName("ja"))
        assertNull(TrackSelectionDefaults.languageDisplayName(null))
    }

    @Test
    fun audioFallsBackToUntaggedThenDefaultThenFirstSupported() {
        val untagged = TrackSelectionDefaults.selectDefaultTracks(
            mediaType = "movie",
            audioTracks = listOf(audio(0, language = "fr"), audio(1, language = null, label = "Commentary")),
            textTracks = emptyList(),
        )
        assertEquals(1, untagged.audioTrack?.groupIndex)

        val defaultFlagged = TrackSelectionDefaults.selectDefaultTracks(
            mediaType = "movie",
            audioTracks = listOf(audio(0, language = "fr"), audio(1, language = "de", default = true)),
            textTracks = emptyList(),
        )
        assertEquals(1, defaultFlagged.audioTrack?.groupIndex)

        val firstSupported = TrackSelectionDefaults.selectDefaultTracks(
            mediaType = "movie",
            audioTracks = listOf(
                audio(0, language = "fr", supported = false),
                audio(1, language = "de"),
                audio(2, language = "it"),
            ),
            textTracks = emptyList(),
        )
        assertEquals(1, firstSupported.audioTrack?.groupIndex)
    }

    @Test
    fun englishSubtitlesPreferStandardTrackOverForcedOrCommentary() {
        val plan = TrackSelectionDefaults.selectDefaultTracks(
            mediaType = "movie",
            audioTracks = emptyList(),
            textTracks = listOf(
                text(0, language = "en", forced = true),
                text(1, language = "en", commentary = true),
                text(2, language = "en"),
            ),
        )
        assertEquals(2, plan.textTrack?.groupIndex)
    }

    @Test
    fun unknownLanguageSubtitlesFallBackOnlyWhenSensible() {
        val untagged = TrackSelectionDefaults.selectDefaultTracks(
            mediaType = "movie",
            audioTracks = emptyList(),
            textTracks = listOf(text(0, language = "fr"), text(1, language = "und", label = "Subtitles")),
        )
        assertEquals(1, untagged.textTrack?.groupIndex)
        assertFalse(untagged.textShouldBeDisabled)

        val soleNonEnglish = TrackSelectionDefaults.selectDefaultTracks(
            mediaType = "movie",
            audioTracks = emptyList(),
            textTracks = listOf(text(0, language = "fr")),
        )
        assertEquals(0, soleNonEnglish.textTrack?.groupIndex)
        assertFalse(soleNonEnglish.textShouldBeDisabled)

        val multipleNonEnglish = TrackSelectionDefaults.selectDefaultTracks(
            mediaType = "movie",
            audioTracks = emptyList(),
            textTracks = listOf(text(0, language = "fr"), text(1, language = "de")),
        )
        assertNull(multipleNonEnglish.textTrack)
        assertTrue(multipleNonEnglish.textShouldBeDisabled)

        val noText = TrackSelectionDefaults.selectDefaultTracks(
            mediaType = "movie",
            audioTracks = emptyList(),
            textTracks = emptyList(),
        )
        assertNull(noText.textTrack)
        assertFalse(noText.textShouldBeDisabled)
    }
}
