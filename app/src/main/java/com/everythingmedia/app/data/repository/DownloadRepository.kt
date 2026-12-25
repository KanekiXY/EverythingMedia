package com.everythingmedia.app.data.repository

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.everythingmedia.app.data.local.db.DownloadDao
import com.everythingmedia.app.data.local.db.DownloadEntity
import com.everythingmedia.app.data.preferences.SettingsRepository
import com.everythingmedia.app.download.DownloadStorage
import com.everythingmedia.app.download.DownloadWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DownloadRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: DownloadDao,
    private val workManager: WorkManager,
    private val settingsRepository: SettingsRepository,
) {
    fun getAll(): Flow<List<DownloadEntity>> = dao.getAll()
    fun getActive(): Flow<List<DownloadEntity>> = dao.getActive()
    fun getActiveCount(): Flow<Int> = dao.getActiveCount()
    fun getByStatus(status: String): Flow<List<DownloadEntity>> = dao.getByStatus(status)

    /** Resolves where the download's bytes live (internal file or SAF document), off the main thread. */
    suspend fun resolveSource(download: DownloadEntity): DownloadStorage.DownloadSource? =
        DownloadStorage.resolveSource(context, download.fileName, download.outputUri)

    suspend fun enqueue(entity: DownloadEntity) = withContext(Dispatchers.IO) {
        dao.insert(entity)
        enqueueWork(entity.id)
    }

    suspend fun pause(id: String) {
        dao.updateStatus(id, "paused")
        workManager.cancelUniqueWork(workName(id))
    }

    suspend fun resume(entity: DownloadEntity) {
        dao.updateStatus(entity.id, "queued")
        enqueueWork(entity.id)
    }

    suspend fun cancel(id: String) {
        dao.updateStatus(id, "cancelled")
        workManager.cancelUniqueWork(workName(id))
        deletePartialFile(id)
    }

    suspend fun delete(id: String) {
        workManager.cancelUniqueWork(workName(id))
        val entity = dao.getById(id)
        if (entity != null) {
            DownloadStorage.deleteStoredFiles(
                context = context,
                fileName = entity.fileName,
                outputUri = entity.outputUri,
                includeCompleted = true,
            )
        }
        dao.deleteById(id)
    }

    suspend fun retry(entity: DownloadEntity) {
        deletePartialFile(entity.id)
        dao.resetForRetry(entity.id)
        enqueueWork(entity.id)
    }

    private suspend fun deletePartialFile(id: String) {
        val entity = dao.getById(id) ?: return
        // Only the staging file belongs to an unfinished download; never touch a published document.
        DownloadStorage.deleteStoredFiles(
            context = context,
            fileName = entity.fileName,
            outputUri = null,
            includeCompleted = false,
        )
    }

    private suspend fun enqueueWork(id: String) {
        val wifiOnly = settingsRepository.wifiOnlyDownloads.first()
        val networkType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.KEY_DOWNLOAD_ID to id))
            .addTag(id)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(networkType)
                    .build()
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .build()
        workManager.enqueueUniqueWork(workName(id), ExistingWorkPolicy.REPLACE, request)
    }

    private fun workName(id: String): String = "download-$id"
}
