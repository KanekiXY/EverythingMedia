package com.everythingmedia.app.player

import com.everythingmedia.app.domain.model.SourceType
import com.everythingmedia.app.domain.model.StreamLink
import com.everythingmedia.app.domain.model.StreamQualityCategory
import com.everythingmedia.app.domain.model.StreamQualityParser
import com.everythingmedia.app.domain.model.StreamSort
import com.everythingmedia.app.source.StreamResolution
import com.everythingmedia.app.util.FormatUtils

/**
 * One selectable row in the in-player quality picker. Each option resolves to a concrete
 * playable stream so choosing it never has to re-query addons.
 */
data class StreamQualityOption(
    val key: String,
    val label: String,
    val badge: String,
    val detail: String?,
    val stream: StreamLink,
    val quality: StreamQualityCategory,
    val isAuto: Boolean = false,
    val streamCount: Int = 1,
)

object StreamQualityOptions {
    /** Streams that the internal player can start immediately (direct HTTP(S)/local URLs only). */
    fun playable(streams: List<StreamLink>): List<StreamLink> =
        streams.filter { !it.url.isNullOrBlank() && it.sourceType != SourceType.TORRENT }

    /**
     * Converts a raw stream list into an "Auto" entry (best available source) followed by one
     * row per unique stream, badged with its quality and addon. Every responding provider's
     * streams stay individually selectable — nothing is silently hidden behind a single "best"
     * collapse. Ordering is deterministic: quality first, then addon priority/name, then
     * title/id.
     *
     * A single-source episode yields just the "Auto" row (no duplicate entry for its bucket).
     */
    fun build(streams: List<StreamLink>): List<StreamQualityOption> {
        val candidates = playable(streams)
        if (candidates.isEmpty()) return emptyList()

        val sorted = StreamQualityParser.sort(candidates, StreamSort.BEST_QUALITY)
        val best = sorted.first()
        val bestCategory = StreamQualityParser.parse(best)

        val auto = StreamQualityOption(
            key = "auto",
            label = "Auto",
            badge = "AUTO",
            detail = describe(best, bestCategory, sorted.size, prefix = "Best available"),
            stream = best,
            quality = bestCategory,
            isAuto = true,
            streamCount = sorted.size,
        )

        if (sorted.size == 1) return listOf(auto)

        val usedKeys = HashSet<String>()
        val options = sorted.map { stream ->
            val category = StreamQualityParser.parse(stream)
            val label = when (category) {
                StreamQualityCategory.OTHER -> stream.quality?.takeIf { it.isNotBlank() } ?: "Other"
                else -> category.label
            }
            StreamQualityOption(
                key = uniqueKey(StreamResolution.streamUid(stream), usedKeys),
                label = label,
                badge = badgeFor(category),
                detail = describe(stream, category, 1, prefix = null),
                stream = stream,
                quality = category,
                streamCount = 1,
            )
        }
        return listOf(auto) + options
    }

    private fun uniqueKey(base: String, used: MutableSet<String>): String {
        var key = base
        var counter = 2
        while (!used.add(key)) {
            key = "$base#$counter"
            counter++
        }
        return key
    }

    private fun badgeFor(category: StreamQualityCategory): String = when (category) {
        StreamQualityCategory.UHD -> "4K"
        StreamQualityCategory.FHD -> "1080"
        StreamQualityCategory.HD -> "720"
        StreamQualityCategory.SD480 -> "480"
        StreamQualityCategory.SD360 -> "360"
        StreamQualityCategory.CAM -> "CAM"
        StreamQualityCategory.OTHER -> "SRC"
    }

    private fun describe(
        stream: StreamLink,
        category: StreamQualityCategory,
        count: Int,
        prefix: String?,
    ): String {
        val parts = buildList {
            if (prefix != null) {
                val qualityLabel = stream.quality?.takeIf { it.isNotBlank() } ?: category.label
                add("$prefix \u00b7 $qualityLabel")
            } else if (!stream.quality.isNullOrBlank() && stream.quality != category.label) {
                add(stream.quality)
            }
            stream.source?.takeIf { it.isNotBlank() }?.let(::add)
            stream.codec?.takeIf { it.isNotBlank() }?.let(::add)
            stream.audio?.takeIf { it.isNotBlank() }?.let(::add)
            FormatUtils.formatBytes(stream.sizeBytes)?.let(::add)
            stream.providerName.takeIf { it.isNotBlank() }?.let(::add)
            if (count > 1) add("$count sources")
        }
        return parts.joinToString(" \u00b7 ").takeIf { it.isNotBlank() } ?: category.label
    }
}
