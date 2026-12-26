package com.everythingmedia.app.domain.model

enum class StreamQualityCategory(val label: String) {
    UHD("4K / 2160p"),
    FHD("1080p"),
    HD("720p"),
    SD480("480p"),
    SD360("360p / SD"),
    CAM("CAM / TS"),
    OTHER("Other"),
}

enum class StreamSort(val label: String) {
    BEST_QUALITY("Best Quality"),
    SMALLEST_SIZE("Smallest Size"),
    LARGEST_SIZE("Largest Size"),
    MOST_SEEDERS("Most Seeders"),
}

object StreamQualityParser {
    private val camRegex = Regex(
        "(?i)(?<![a-z0-9])(cam|hdcam|camrip|ts|hdts|telesync|telecine|tc|screener|scr)(?![a-z0-9])"
    )
    private val uhdRegex = Regex("(?i)(?<![a-z0-9])(2160p|4k|uhd)(?![a-z0-9])")
    private val fhdRegex = Regex("(?i)(?<![a-z0-9])(1080p|fhd)(?![a-z0-9])")
    private val hdRegex = Regex("(?i)(?<![a-z0-9])(720p|hd)(?![a-z0-9])")
    private val sd480Regex = Regex("(?i)(?<![a-z0-9])(480p)(?![a-z0-9])")
    private val sd360Regex = Regex("(?i)(?<![a-z0-9])(360p|240p|sd|dvdrip|xvid)(?![a-z0-9])")

    fun parse(stream: StreamLink): StreamQualityCategory {
        val text = buildString {
            append(stream.title.orEmpty())
            append(' ')
            append(stream.name.orEmpty())
            if (!stream.quality.isNullOrBlank()) {
                append(' ')
                append(stream.quality)
            }
        }
        if (camRegex.containsMatchIn(text)) return StreamQualityCategory.CAM
        if (uhdRegex.containsMatchIn(text)) return StreamQualityCategory.UHD
        if (fhdRegex.containsMatchIn(text)) return StreamQualityCategory.FHD
        if (hdRegex.containsMatchIn(text)) return StreamQualityCategory.HD
        if (sd480Regex.containsMatchIn(text)) return StreamQualityCategory.SD480
        if (sd360Regex.containsMatchIn(text)) return StreamQualityCategory.SD360
        return StreamQualityCategory.OTHER
    }

    fun sort(streams: List<StreamLink>, sort: StreamSort): List<StreamLink> {
        return when (sort) {
            StreamSort.BEST_QUALITY -> streams.sortedWith(
                compareBy<StreamLink> { parse(it).ordinal }
                    .thenByDescending { it.seeders ?: 0 }
                    .thenByDescending { it.sizeBytes ?: 0L }
                    .thenStable()
            )
            StreamSort.SMALLEST_SIZE -> streams.sortedWith(
                compareBy<StreamLink> { it.sizeBytes == null }
                    .thenBy { it.sizeBytes ?: Long.MAX_VALUE }
                    .thenByDescending { it.seeders ?: 0 }
                    .thenStable()
            )
            StreamSort.LARGEST_SIZE -> streams.sortedWith(
                compareByDescending<StreamLink> { it.sizeBytes ?: -1L }
                    .thenByDescending { it.seeders ?: 0 }
                    .thenStable()
            )
            StreamSort.MOST_SEEDERS -> streams.sortedWith(
                compareByDescending<StreamLink> { it.seeders ?: 0 }
                    .thenByDescending { it.sizeBytes ?: 0L }
                    .thenStable()
            )
        }
    }

    /**
     * Explicit tie-breakers so adding/removing an addon never scrambles picker order: addon
     * priority, then addon name, then stream title, then the stream id.
     */
    private fun Comparator<StreamLink>.thenStable(): Comparator<StreamLink> =
        thenBy { it.providerPriority }
            .thenBy { it.providerName.lowercase() }
            .thenBy { it.name.lowercase() }
            .thenBy { it.id }
}
