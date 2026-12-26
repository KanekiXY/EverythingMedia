package com.everythingmedia.app.player

import android.util.Base64
import com.everythingmedia.app.domain.model.Episode
import com.everythingmedia.app.domain.model.StreamLink
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class PlayerSubtitle(
    val url: String,
    val lang: String = "und",
    val label: String? = null,
    val mimeType: String? = null,
)

@Serializable
data class PlayerPayload(
    val url: String,
    val title: String = "",
    val headers: Map<String, String> = emptyMap(),
    val imdbId: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val subtitles: List<PlayerSubtitle> = emptyList(),
    val mediaId: String? = null,
    val episodeId: String? = null,
    val mediaType: String? = null,
    /** Exact addon/catalog type (`Porn`, `movie`, `series`, ...) for meta/stream lookups. */
    val rawType: String? = null,
    /** True when the stream came from an adult/NSFW item/source. */
    val isAdult: Boolean = false,
    /** Source provenance of the selected stream (diagnostics/handoff). */
    val addonName: String? = null,
    /** Transport URL of the addon that provided the stream. */
    val transportUrl: String? = null,
    val genres: List<String> = emptyList(),
    val poster: String? = null,
    val providerId: String? = null,
    val episodeTitle: String? = null,
    /** Optional intro/outro markers in milliseconds from metadata; null falls back to settings. */
    val introStartMs: Long? = null,
    val introEndMs: Long? = null,
    val outroStartMs: Long? = null,
)

/**
 * Builds the payload for another episode (or another quality of the same episode) from the
 * currently playing payload, preserving show-level metadata such as title, poster and ids while
 * adopting the selected stream's URL, headers, subtitles and provider.
 */
fun PlayerPayload.forEpisode(episode: Episode, stream: StreamLink): PlayerPayload {
    val streamUrl = stream.url ?: url
    val sameEpisode = episodeId != null && episode.id == episodeId
    return copy(
        url = streamUrl,
        headers = stream.headers,
        season = episode.season ?: season,
        episode = episode.episode ?: this.episode,
        episodeId = episode.id,
        episodeTitle = episode.title.takeIf { it.isNotBlank() },
        providerId = stream.providerId.ifBlank { providerId },
        // Switching quality for the same episode keeps markers already present on the payload;
        // switching episodes never carries the previous episode's intro/outro timestamps over.
        introStartMs = episode.introStartMs ?: introStartMs.takeIf { sameEpisode },
        introEndMs = episode.introEndMs ?: introEndMs.takeIf { sameEpisode },
        outroStartMs = episode.outroStartMs ?: outroStartMs.takeIf { sameEpisode },
        subtitles = stream.subtitles.map { sub ->
            PlayerSubtitle(
                url = sub.url,
                lang = sub.lang.ifBlank { "und" },
                label = sub.label,
            )
        },
    )
}

/**
 * Stable identity of the playback source configured on ExoPlayer (URL, request headers and
 * subtitle tracks). The player is reused across configuration changes when this is unchanged.
 */
fun PlayerPayload.playbackKey(): String = buildString {
    append(url)
    append('|')
    headers.toSortedMap().forEach { (key, value) ->
        append(key).append('=').append(value).append(';')
    }
    append('|')
    subtitles.forEach { subtitle ->
        append(subtitle.url).append(',').append(subtitle.lang).append(',')
            .append(subtitle.label.orEmpty()).append(',')
            .append(subtitle.mimeType.orEmpty()).append(';')
    }
}

object PlayerPayloadCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        coerceInputValues = true
    }

    fun encode(payload: PlayerPayload): String {
        val bytes = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    fun decode(encoded: String?): PlayerPayload? {
        if (encoded.isNullOrBlank()) return null
        return try {
            val bytes = Base64.decode(encoded, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            json.decodeFromString<PlayerPayload>(String(bytes, Charsets.UTF_8))
        } catch (e: Exception) {
            timber.log.Timber.w(e, "PlayerPayload decode failed reason=%s", e.message)
            null
        }
    }
}
