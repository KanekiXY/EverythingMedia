package com.everythingmedia.app.player

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Framework-free snapshot of one audio or text track. Keeping default selection independent of
 * Media3's [androidx.media3.common.Tracks] lets the policy be unit-tested and memoized cheaply.
 */
data class TrackCandidate(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String? = null,
    val language: String? = null,
    val channels: Int = 0,
    val selectionFlags: Int = 0,
    val roleFlags: Int = 0,
    val selected: Boolean = false,
    val supported: Boolean = true,
)

/** Language policy for a title: anime prefers Japanese audio, everything else English. */
data class TrackLanguagePreferences(
    val isAnime: Boolean,
    val audioLanguages: List<String>,
    val textLanguages: List<String>,
)

/** Tracks resolved for the current media, or null when no sensible match exists yet. */
data class DefaultTrackSelection(
    val preferences: TrackLanguagePreferences,
    val audioTrack: TrackCandidate?,
    val textTrack: TrackCandidate?,
    /**
     * True when text tracks exist and are supported, but every identified language is outside the
     * preferred subtitle languages. The caller should disable the text type so Media3 does not
     * auto-select an unrelated (or forced) subtitle track.
     */
    val textShouldBeDisabled: Boolean,
)

/**
 * Single source of truth for automatic audio/subtitle defaults.
 *
 * Rules:
 *  - Anime (`mediaType == "anime"` or a genre containing "anime"): Japanese audio, then English.
 *  - Series/movies/everything else: English audio.
 *  - All titles: English subtitles.
 *
 * Fallback is graceful and deterministic:
 *  - Language tags are read from both the track's declared language and its display label
 *    (`eng`, `en-US`, `English`, `Japanese 5.1`, ...). Untagged tracks are treated as unknown.
 *  - Audio falls back to an untagged track, then the default-flagged track, then the first
 *    supported track so playback is never left without sound.
 *  - Subtitles fall back to an untagged/unknown track when present, then to the sole supported
 *    track; if multiple clearly non-English subtitles exist, subtitles are left off instead of
 *    showing the wrong language.
 */
object TrackSelectionDefaults {
    const val ENGLISH = "en"
    const val JAPANESE = "ja"

    private const val SELECTION_FLAG_DEFAULT = 1
    private const val SELECTION_FLAG_FORCED = 2
    private const val ROLE_FLAG_COMMENTARY = 8
    private const val ROLE_FLAG_DESCRIBES_VIDEO = 512
    private const val ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND = 1024

    private val TOKEN_SPLIT = Regex("[\\s_\\-/().,;:|·\\[\\]{}]+")

    private val UNDEFINED_LANGUAGE_TAGS = setOf(
        "", "und", "unknown", "unk", "none", "null", "n/a", "na", "auto", "default",
        "original", "multi", "dual", "zxx", "mul", "mis", "??", "???",
    )

    /**
     * Maps ISO 639-1/639-2 codes and common English/native language names to an ISO 639-1 code.
     * Keeping a compact alias table avoids allocating [Locale] objects for every track.
     */
    private val LANGUAGE_ALIASES: Map<String, String> = buildMap {
        fun add(code: String, vararg aliases: String) {
            aliases.forEach { put(it.lowercase(Locale.ROOT), code) }
        }
        add("en", "en", "eng", "english", "inglés", "ingles", "anglais", "englisch", "英语", "英文")
        add("ja", "ja", "jpn", "japanese", "日本語", "日语", "日語", "japonés", "japones", "japonais", "giapponese")
        add("es", "es", "spa", "spanish", "español", "espanol", "castellano", "espagnol", "spanisch", "西班牙语")
        add("fr", "fr", "fra", "fre", "french", "français", "francais", "francés", "frances", "französisch", "法语")
        add("de", "de", "deu", "ger", "german", "deutsch", "alemán", "aleman", "allemand", "德语")
        add("it", "it", "ita", "italian", "italiano", "italien", "italienisch", "意大利语")
        add("pt", "pt", "por", "portuguese", "português", "portugues", "português (br)", "portugais", "葡萄牙语")
        add("ru", "ru", "rus", "russian", "русский", "russe", "俄语")
        add("ko", "ko", "kor", "korean", "한국어", "韩语", "한국어")
        add("zh", "zh", "zho", "chi", "chinese", "中文", "汉语", "普通话", "mandarin", "cantonese", "粤语")
        add("ar", "ar", "ara", "arabic", "العربية", "arabisch", "arabe", "阿拉伯语")
        add("hi", "hi", "hin", "hindi", "हिन्दी", "हिंदी", "印地语")
        add("tr", "tr", "tur", "turkish", "türkçe", "turkce")
        add("pl", "pl", "pol", "polish", "polski")
        add("nl", "nl", "nld", "dut", "dutch", "nederlands")
        add("sv", "sv", "swe", "swedish", "svenska")
        add("no", "no", "nor", "nb", "nn", "norwegian", "norsk")
        add("da", "da", "dan", "danish", "dansk")
        add("fi", "fi", "fin", "finnish", "suomi")
        add("cs", "cs", "ces", "cze", "czech", "čeština", "cestina")
        add("el", "el", "ell", "gre", "greek", "ελληνικά")
        add("he", "he", "heb", "hebrew", "עברית")
        add("th", "th", "tha", "thai", "ไทย")
        add("vi", "vi", "vie", "vietnamese", "tiếng việt")
        add("id", "id", "ind", "indonesian", "bahasa indonesia")
        add("uk", "uk", "ukr", "ukrainian", "українська")
        add("hu", "hu", "hun", "hungarian", "magyar")
        add("ro", "ro", "ron", "rum", "romanian", "română")
        add("bg", "bg", "bul", "bulgarian", "български")
        add("sr", "sr", "srp", "serbian", "српски")
        add("hr", "hr", "hrv", "croatian", "hrvatski")
        add("sl", "sl", "slv", "slovenian", "slovenščina")
        add("sk", "sk", "slk", "slo", "slovak", "slovenčina")
        add("ca", "ca", "cat", "catalan", "català")
        add("fil", "fil", "tgl", "tl", "filipino", "tagalog")
        add("bn", "bn", "ben", "bengali", "bangla")
        add("ta", "ta", "tam", "tamil")
        add("te", "te", "tel", "telugu")
        add("ml", "ml", "mal", "malayalam")
        add("kn", "kn", "kan", "kannada")
        add("mr", "mr", "mar", "marathi")
        add("gu", "gu", "guj", "gujarati")
        add("pa", "pa", "pan", "punjabi")
        add("ur", "ur", "urd", "urdu")
        add("fa", "fa", "fas", "per", "persian", "farsi")
        add("ms", "ms", "msa", "may", "malay", "melayu")
        add("sw", "sw", "swa", "swahili", "kiswahili")
        add("af", "af", "afr", "afrikaans")
    }

    /** True when the title should use the anime language profile (Japanese audio). */
    fun isAnime(mediaType: String?, genres: List<String> = emptyList()): Boolean {
        if (mediaType?.trim()?.equals("anime", ignoreCase = true) == true) return true
        return genres.any { genre ->
            val normalized = genre.trim().lowercase(Locale.ROOT)
            normalized == "anime" ||
                TOKEN_SPLIT.split(normalized).any { token -> token == "anime" }
        }
    }

    fun preferencesFor(mediaType: String?, genres: List<String> = emptyList()): TrackLanguagePreferences {
        val anime = isAnime(mediaType, genres)
        return TrackLanguagePreferences(
            isAnime = anime,
            audioLanguages = if (anime) listOf(JAPANESE, ENGLISH) else listOf(ENGLISH),
            textLanguages = listOf(ENGLISH),
        )
    }

    /**
     * Central default-track policy. Pass every audio and text track reported by the player and
     * receive the audio track to play, the text track to enable (if any), and the preferred
     * language ordering for the underlying selector.
     */
    fun selectDefaultTracks(
        mediaType: String?,
        genres: List<String> = emptyList(),
        audioTracks: List<TrackCandidate>,
        textTracks: List<TrackCandidate>,
    ): DefaultTrackSelection {
        val preferences = preferencesFor(mediaType, genres)
        val audio = pickAudio(audioTracks, preferences.audioLanguages)
        val text = pickText(textTracks, preferences.textLanguages)
        val hasSupportedText = textTracks.any { it.supported }
        return DefaultTrackSelection(
            preferences = preferences,
            audioTrack = audio,
            textTrack = text,
            textShouldBeDisabled = text == null && hasSupportedText,
        )
    }

    /** Normalizes a language code, BCP-47 tag, localized name or label token to ISO 639-1. */
    fun normalizeLanguage(raw: String?): String? {
        val value = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        if (value in UNDEFINED_LANGUAGE_TAGS) return null
        LANGUAGE_ALIASES[value]?.let { return it }
        val tokens = TOKEN_SPLIT.split(value).filter { it.isNotEmpty() }
        for (token in tokens) {
            if (token in UNDEFINED_LANGUAGE_TAGS) continue
            LANGUAGE_ALIASES[token]?.let { return it }
        }
        return null
    }

    /** Extracts a language from a free-form track label such as "English 5.1" or "Jpn (SDH)". */
    fun languageFromLabel(label: String?): String? {
        val value = label?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        // Try the whole label first (e.g. "Português (BR)" or "日本語").
        val whole = value.lowercase(Locale.ROOT)
        if (whole in UNDEFINED_LANGUAGE_TAGS) return null
        LANGUAGE_ALIASES[whole]?.let { return it }
        val tokens = TOKEN_SPLIT.split(whole).filter { it.isNotEmpty() }
        for (token in tokens) {
            if (token in UNDEFINED_LANGUAGE_TAGS) continue
            LANGUAGE_ALIASES[token]?.let { return it }
        }
        return null
    }

    /** Resolves the effective language of a track from its language tag, falling back to label. */
    fun languageOf(track: TrackCandidate): String? =
        resolveLanguage(track.language, track.label)

    /** Resolves a raw language tag + optional display label to an ISO 639-1 code. */
    fun resolveLanguage(language: String?, label: String?): String? =
        normalizeLanguage(language) ?: languageFromLabel(label)

    private val DISPLAY_NAMES = ConcurrentHashMap<String, String>()

    /** Human-readable English language name for pickers, or null when the tag is unknown. */
    fun languageDisplayName(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val code = normalizeLanguage(trimmed) ?: return trimmed
        return DISPLAY_NAMES[code] ?: try {
            val display = Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH)
                .takeIf { it.isNotBlank() && !it.equals(code, ignoreCase = true) }
                ?: trimmed
            DISPLAY_NAMES.putIfAbsent(code, display) ?: display
        } catch (_: Exception) {
            trimmed
        }
    }

    private fun pickAudio(tracks: List<TrackCandidate>, preferred: List<String>): TrackCandidate? {
        val supported = tracks.filter { it.supported }
        if (supported.isEmpty()) return null
        for (language in preferred) {
            val matches = supported.filter { languageOf(it) == language }
            if (matches.isNotEmpty()) return matches.minWithOrNull(AUDIO_RANKING)
        }
        val untagged = supported.filter { languageOf(it) == null }
        if (untagged.isNotEmpty()) return untagged.minWithOrNull(AUDIO_RANKING)
        return supported.minWithOrNull(AUDIO_RANKING)
    }

    private fun pickText(tracks: List<TrackCandidate>, preferred: List<String>): TrackCandidate? {
        val supported = tracks.filter { it.supported }
        if (supported.isEmpty()) return null
        for (language in preferred) {
            val matches = supported.filter { languageOf(it) == language }
            if (matches.isNotEmpty()) return matches.minWithOrNull(TEXT_RANKING)
        }
        // Missing/unrecognized language metadata: choose the best untagged track rather than
        // leaving the viewer with no subtitles at all.
        val untagged = supported.filter { languageOf(it) == null }
        if (untagged.isNotEmpty()) return untagged.minWithOrNull(TEXT_RANKING)
        // A single clearly-identified track is unambiguous; for several non-preferred languages
        // leave subtitles off rather than displaying the wrong language.
        return supported.singleOrNull()
    }

    private fun isCommentaryOrDescription(track: TrackCandidate): Boolean {
        if (track.roleFlags and ROLE_FLAG_COMMENTARY != 0) return true
        if (track.roleFlags and ROLE_FLAG_DESCRIBES_VIDEO != 0) return true
        if (track.roleFlags and ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND != 0) return true
        val label = track.label?.lowercase(Locale.ROOT) ?: return false
        return "commentary" in label ||
            "audio description" in label ||
            "descriptive" in label
    }

    private fun isForced(track: TrackCandidate): Boolean =
        track.selectionFlags and SELECTION_FLAG_FORCED != 0

    private fun isDefault(track: TrackCandidate): Boolean =
        track.selectionFlags and SELECTION_FLAG_DEFAULT != 0

    private val AUDIO_RANKING: Comparator<TrackCandidate> = compareBy(
        { isCommentaryOrDescription(it) },
        { !isDefault(it) },
        { it.groupIndex },
        { it.trackIndex },
    )

    private val TEXT_RANKING: Comparator<TrackCandidate> = compareBy(
        { isForced(it) },
        { isCommentaryOrDescription(it) },
        { !isDefault(it) },
        { it.groupIndex },
        { it.trackIndex },
    )
}
