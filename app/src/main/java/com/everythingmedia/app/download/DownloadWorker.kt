package com.everythingmedia.app.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.everythingmedia.app.BuildConfig
import com.everythingmedia.app.MainActivity
import com.everythingmedia.app.data.local.db.DownloadDao
import com.everythingmedia.app.data.local.db.DownloadEntity
import com.everythingmedia.app.data.preferences.SettingsRepository
import com.everythingmedia.app.util.await
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.coroutines.coroutineContext

@HiltWorker
class DownloadWorker @AssistedInject constructor(
    @Assisted private val context: Context,
    @Assisted params: WorkerParameters,
    private val downloadDao: DownloadDao,
    private val okHttpClient: OkHttpClient,
    private val settingsRepository: SettingsRepository,
) : CoroutineWorker(context, params) {

    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val downloadId = inputData.getString(KEY_DOWNLOAD_ID)
            ?: return@withContext Result.failure()
        val entity = downloadDao.getById(downloadId)
            ?: return@withContext Result.success()
        if (entity.status == "cancelled" || entity.status == "completed") {
            return@withContext Result.success()
        }

        val channel = ensureChannel()
        runCatching {
            setForeground(createForegroundInfo(downloadId, entity, 0, channel))
        }

        // Do not override a pause/cancel that raced with worker startup.
        val marked = downloadDao.markDownloading(downloadId)
        if (marked == 0) return@withContext Result.success()
        val current = downloadDao.getById(downloadId) ?: return@withContext Result.success()

        val file = DownloadStorage.fileFor(applicationContext, current.fileName)
        file.parentFile?.mkdirs()

        var downloaded = current.downloadedBytes.coerceAtLeast(0L)
        var total = current.totalBytes.coerceAtLeast(0L)

        // Reconcile DB progress with the actual file on disk.
        val existingLength = if (file.exists()) file.length() else 0L
        if (existingLength < downloaded) {
            downloaded = existingLength
        }
        if (existingLength > downloaded) {
            runCatching {
                RandomAccessFile(file, "rw").use { it.setLength(downloaded) }
            }
        }
        if (total > 0 && downloaded >= total) {
            finishCompleted(downloadId, downloaded, current.fileName)
            return@withContext Result.success()
        }
        if (downloaded == 0L && file.exists()) {
            runCatching { RandomAccessFile(file, "rw").use { it.setLength(0) } }
        }

        var requestAttempts = 0
        var rangeRequests = 0
        try {
            while (true) {
                coroutineContext.ensureActive()
                if (++rangeRequests > MAX_RANGE_REQUESTS) {
                    throw IOException("Too many range requests")
                }
                val latest = downloadDao.getById(downloadId) ?: return@withContext Result.success()
                if (latest.status == "cancelled") return@withContext Result.success()
                if (total <= 0 && latest.totalBytes > 0) total = latest.totalBytes

                val requestBuilder = Request.Builder()
                    .url(latest.url)
                    .header("User-Agent", UA)
                parseHeaders(latest.headers).forEach { (key, value) ->
                    try {
                        requestBuilder.header(key, value)
                    } catch (_: IllegalArgumentException) {
                        // Ignore malformed header from addon metadata rather than failing the download.
                    }
                }
                // Byte-range resume depends on the raw, uncompressed body being transferred.
                requestBuilder.header("Accept-Encoding", "identity")
                if (downloaded > 0) {
                    requestBuilder.header("Range", "bytes=$downloaded-")
                }

                val response = okHttpClient.newCall(requestBuilder.build()).await()
                response.use { resp ->
                    if (resp.code == 416 && downloaded > 0) {
                        // Server says range is not satisfiable; if we already have all known bytes, finish.
                        val rangeTotal = parseContentRangeTotal(resp.header("Content-Range"))
                        if (rangeTotal != null) total = rangeTotal
                        if (total > 0 && downloaded >= total) {
                            finishCompleted(downloadId, downloaded, latest.fileName)
                            return@withContext Result.success()
                        }
                        // Otherwise restart from scratch.
                        downloaded = 0
                        total = 0
                        runCatching { RandomAccessFile(file, "rw").use { it.setLength(0) } }
                        downloadDao.updateProgress(downloadId, 0, 0, 0)
                        requestAttempts++
                        if (requestAttempts > MAX_RESTARTS) throw IOException("Server rejected range (HTTP 416)")
                        return@use
                    }
                    if (!resp.isSuccessful) {
                        throw IOException("HTTP ${resp.code}")
                    }

                    val body = resp.body ?: throw IOException("Empty response body")
                    val responseCode = resp.code

                    if (responseCode == 200 && downloaded > 0) {
                        // Server ignored Range: restart from byte 0 and truncate the partial file.
                        downloaded = 0
                        total = 0
                        runCatching { RandomAccessFile(file, "rw").use { it.setLength(0) } }
                        downloadDao.updateProgress(downloadId, 0, 0, 0)
                    }

                    if (responseCode == 206) {
                        val contentRange = resp.header("Content-Range")
                        val rangeStart = parseContentRangeStart(contentRange)
                        val rangeTotal = parseContentRangeTotal(contentRange)
                        if (rangeStart != null && rangeStart != downloaded) {
                            throw IOException("Unexpected range start $rangeStart (expected $downloaded)")
                        }
                        if (rangeTotal != null && rangeTotal > 0) total = rangeTotal
                    } else {
                        val length = body.contentLength()
                        if (length >= 0) total = length
                    }

                    if (total > 0 && total != latest.totalBytes) {
                        downloadDao.updateTotalBytes(downloadId, total)
                    }

                    val startedAt = System.currentTimeMillis()
                    var lastUpdate = startedAt
                    var bytesSinceUpdate = 0L
                    val startDownloaded = downloaded

                    RandomAccessFile(file, "rw").use { raf ->
                        raf.seek(downloaded)
                        body.byteStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                if (isStopped) throw CancellationException("Download stopped")
                                val read = input.read(buffer)
                                if (read == -1) break
                                raf.write(buffer, 0, read)
                                downloaded += read
                                bytesSinceUpdate += read

                                val now = System.currentTimeMillis()
                                if (now - lastUpdate >= 750L) {
                                    val elapsedSec = ((now - startedAt) / 1000.0).coerceAtLeast(0.001)
                                    val speed = (bytesSinceUpdate / ((now - lastUpdate) / 1000.0).coerceAtLeast(0.001)).toLong()
                                    val eta = if (speed > 0 && total > downloaded) (total - downloaded) / speed else 0L
                                    downloadDao.updateProgress(downloadId, downloaded, speed, eta)
                                    val pct = if (total > 0) ((downloaded * 100) / total).toInt().coerceIn(0, 100) else 0
                                    runCatching {
                                        setForeground(
                                            createForegroundInfo(
                                                downloadId,
                                                latest.copy(downloadedBytes = downloaded, totalBytes = total),
                                                pct,
                                                channel,
                                            )
                                        )
                                    }
                                    lastUpdate = now
                                    bytesSinceUpdate = 0L
                                }
                            }
                        }
                    }

                    downloadDao.updateProgress(downloadId, downloaded, 0, 0)

                    if (total > 0 && downloaded >= total) {
                        finishCompleted(downloadId, downloaded, latest.fileName)
                        return@withContext Result.success()
                    }
                    if (downloaded <= startDownloaded) {
                        throw IOException("Download made no progress")
                    }
                    if (responseCode == 200 || (responseCode == 206 && total <= 0)) {
                        // Complete representation (or a partial response with unknown total) finished.
                        finishCompleted(downloadId, downloaded, latest.fileName)
                        return@withContext Result.success()
                    }
                    // 206 with more bytes remaining: request the next range.
                    requestAttempts++
                }
            }
            @Suppress("UNREACHABLE_CODE")
            Result.success()
        } catch (e: CancellationException) {
            // Pause/cancel already persisted their requested status before cancelling work; a
            // constraint stop leaves the row resumable. Only persist progress here (never clobber
            // the status, which could race with an immediate resume or a WorkManager retry).
            withContext(NonCancellable) {
                runCatching { downloadDao.updateProgress(downloadId, downloaded, 0, 0) }
            }
            throw e
        } catch (e: Exception) {
            if (!coroutineContext.isActive || isStopped) {
                withContext(NonCancellable) {
                    runCatching { downloadDao.updateProgress(downloadId, downloaded, 0, 0) }
                }
                throw CancellationException("Download stopped")
            }
            Timber.e(e, "Download failed id=%s", downloadId)
            withContext(NonCancellable) {
                val latest = runCatching { downloadDao.getById(downloadId) }.getOrNull()
                if (latest != null && latest.status !in listOf("cancelled", "paused", "completed")) {
                    downloadDao.updateProgress(downloadId, downloaded, 0, 0)
                    downloadDao.updateStatus(downloadId, "failed")
                }
            }
            return@withContext Result.failure()
        }
    }

    /**
     * Publishes the fully downloaded staging file to the user-selected SAF folder when one is
     * configured and reachable, then marks the row completed. If publishing fails for any
     * reason the verified staging file stays in internal storage and remains playable there,
     * so a disconnected or read-only folder can never lose a finished download.
     */
    private suspend fun finishCompleted(downloadId: String, downloaded: Long, fileName: String) {
        // Finalize atomically with respect to cancellation: once the bytes are complete a racing
        // pause/cancel must not leave the row stuck mid-publish. The staging file is only removed
        // after the database records the published document URI, so a crash can never lose it.
        withContext(NonCancellable) {
            downloadDao.updateProgress(downloadId, downloaded, 0, 0)
            val treeUri = try {
                settingsRepository.downloadsTreeUri.first()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Download tree URI read failed id=%s reason=%s", downloadId, e.message)
                null
            }
            val staging = DownloadStorage.fileFor(applicationContext, fileName)
            val publishedUri = if (!treeUri.isNullOrBlank() && staging.exists()) {
                DownloadStorage.publishToTree(
                    context = applicationContext,
                    treeUriString = treeUri,
                    stagingFile = staging,
                    fileName = fileName,
                    deleteStagingOnSuccess = false,
                )
            } else {
                null
            }
            downloadDao.updateOutputUri(downloadId, publishedUri)
            downloadDao.updateStatus(downloadId, "completed")
            if (publishedUri != null) {
                runCatching { staging.delete() }
            }
        }
    }

    private fun ensureChannel(): String {
        val channelId = "download_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "Downloads", NotificationManager.IMPORTANCE_LOW)
            channel.description = "Download progress"
            channel.setShowBadge(false)
            notificationManager.createNotificationChannel(channel)
        }
        return channelId
    }

    private fun createForegroundInfo(
        downloadId: String,
        entity: DownloadEntity,
        progress: Int,
        channelId: String,
    ): ForegroundInfo {
        val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            downloadId.hashCode(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val total = entity.totalBytes
        val progressText = if (total > 0) {
            "${formatBytes(entity.downloadedBytes)} / ${formatBytes(total)}"
        } else {
            formatBytes(entity.downloadedBytes)
        }
        val notification = NotificationCompat.Builder(applicationContext, channelId)
            .setContentTitle("Downloading ${entity.fileName}")
            .setContentText(progressText)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setProgress(100, progress, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(pendingIntent)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                downloadId.hashCode(),
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            ForegroundInfo(downloadId.hashCode(), notification)
        }
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(java.util.Locale.US, "%.0f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(java.util.Locale.US, "%.1f MB", mb)
        return String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
    }

    private fun parseHeaders(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        raw.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@forEach
            val parts = trimmed.split(':', limit = 2)
            if (parts.size == 2) {
                val key = parts[0].trim()
                val value = parts[1].trim()
                if (key.isNotEmpty() && value.isNotEmpty() &&
                    key.none { it == '\r' || it == '\n' } &&
                    value.none { it == '\r' || it == '\n' }
                ) {
                    map[key] = value
                }
            }
        }
        return map
    }

    private fun parseContentRangeStart(header: String?): Long? {
        if (header == null) return null
        val match = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)", RegexOption.IGNORE_CASE).find(header) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    private fun parseContentRangeTotal(header: String?): Long? {
        if (header == null) return null
        // Handles both "bytes 0-99/1000" and a 416 response's "bytes */1000".
        val match = Regex("bytes\\s+(?:\\d+-\\d+|\\*)/(\\d+|\\*)", RegexOption.IGNORE_CASE).find(header) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    companion object {
        const val KEY_DOWNLOAD_ID = "download_id"
        private const val UA = "EverythingMedia/1.0 (Android)"
        private const val MAX_RESTARTS = 3
        private const val MAX_RANGE_REQUESTS = 10_000
    }
}
