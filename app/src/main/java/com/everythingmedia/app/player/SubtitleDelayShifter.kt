package com.everythingmedia.app.player

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale

/**
 * Applies a subtitle delay offset by rewriting SRT / WebVTT cue timestamps and serving the result
 * from a local file. Media3 1.5.x has no `SubtitleConfiguration.timeOffsetUs` API (added in 1.12),
 * so the shift is done on the text itself. ASS/SSA and unsupported formats return null.
 */
object SubtitleDelayShifter {

    private const val USER_AGENT = "EverythingMedia/1.0 (Android)"
    private const val MAX_SUBTITLE_BYTES = 5 * 1024 * 1024

    /** Matches `HH:MM:SS,mmm` (SRT) or `MM:SS.mmm` / `HH:MM:SS.mmm` (VTT). */
    private val TIMESTAMP = Regex("(\\d{1,2}:)?(\\d{2}):(\\d{2})[,.]\\d{3}")

    suspend fun shift(context: Context, client: OkHttpClient, url: String, delayMs: Long): String? =
        withContext(Dispatchers.IO) {
            if (delayMs == 0L) return@withContext url
            if (!url.startsWith("http://") && !url.startsWith("https://")) return@withContext null
            val text = try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", USER_AGENT)
                    .build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@withContext null
                    val body = response.body ?: return@withContext null
                    if (body.contentLength() > MAX_SUBTITLE_BYTES) return@withContext null
                    body.string()
                }
            } catch (_: Exception) {
                return@withContext null
            }
            if (text.isBlank() || text.contains("[Script Info]", ignoreCase = true)) {
                return@withContext null
            }

            var shiftedAny = false
            var isSrt: Boolean? = null
            val shifted = text.lineSequence().map { line ->
                if (!line.contains("-->")) {
                    line
                } else {
                    val parts = line.split("-->", limit = 2)
                    if (parts.size != 2) {
                        line
                    } else {
                        val left = shiftTimestamp(parts[0].trim(), delayMs)
                        val right = shiftTimestamp(parts[1].trim(), delayMs)
                        if (left == null || right == null) {
                            line
                        } else {
                            shiftedAny = true
                            if (isSrt == null) {
                                isSrt = TIMESTAMP.find(parts[0])?.value?.contains(',') == true
                            }
                            "$left --> $right"
                        }
                    }
                }
            }.joinToString("\n")
            if (!shiftedAny) return@withContext null

            val extension = if (isSrt == false) "vtt" else "srt"
            val dir = File(context.cacheDir, "subtitle_delay").apply { mkdirs() }
            val file = File(dir, "shifted_${System.currentTimeMillis()}_$delayMs.$extension")
            try {
                file.writeText(shifted, Charsets.UTF_8)
            } catch (_: Exception) {
                return@withContext null
            }
            file.absolutePath
        }

    /** Returns the timestamp shifted by [delayMs], or null when the text is not a timestamp. */
    private fun shiftTimestamp(raw: String, delayMs: Long): String? {
        val match = TIMESTAMP.find(raw) ?: return null
        val hours = match.groupValues[1]
            .takeIf { it.isNotEmpty() }
            ?.removeSuffix(":")
            ?.toIntOrNull() ?: 0
        val minutes = match.groupValues[2].toIntOrNull() ?: 0
        val seconds = match.groupValues[3].toIntOrNull() ?: 0
        val millis = match.value
            .substringAfterLast(if (match.value.contains('.')) '.' else ',')
            .toIntOrNull() ?: 0
        var total = ((hours * 3600 + minutes * 60 + seconds) * 1000L + millis) + delayMs
        if (total < 0L) total = 0L
        val h = total / 3_600_000L
        val m = (total % 3_600_000L) / 60_000L
        val s = (total % 60_000L) / 1000L
        val ms = total % 1000L
        val separator = if (match.value.contains('.')) '.' else ','
        val hadHours = match.groupValues[1].isNotEmpty()
        val formatted = if (h > 0L || hadHours) {
            String.format(Locale.US, "%02d:%02d:%02d%c%03d", h, m, s, separator, ms)
        } else {
            String.format(Locale.US, "%02d:%02d%c%03d", m, s, separator, ms)
        }
        return formatted + raw.substring(match.range.last + 1)
    }
}
