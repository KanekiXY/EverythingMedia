package com.everythingmedia.app.download

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.everythingmedia.app.data.local.db.DownloadDao
import com.everythingmedia.app.data.local.db.DownloadEntity
import com.everythingmedia.app.data.preferences.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class MigrationResult(
    val total: Int,
    val moved: Int,
    val skipped: Int,
    val failed: Int,
)

/**
 * Relocates completed downloads to the currently selected downloads folder.
 *
 * Every file is copied to a temporary/new target, its size is verified, the database row is
 * updated, and only then is the old copy removed. If anything fails before the database commit,
 * the new copy is deleted and the original file is left untouched, so a partial failure never
 * loses a download.
 */
@Singleton
class DownloadMigrator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val downloadDao: DownloadDao,
    private val settingsRepository: SettingsRepository,
) {

    suspend fun moveCompletedDownloads(
        onProgress: (done: Int, total: Int) -> Unit,
    ): MigrationResult = withContext(Dispatchers.IO) {
        val treeUriString = try {
            settingsRepository.downloadsTreeUri.first()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val treeUri = treeUriString?.takeIf { it.isNotBlank() }
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val completed = downloadDao.getCompletedOnce()
        val total = completed.size
        if (total == 0) return@withContext MigrationResult(0, 0, 0, 0)

        if (treeUri != null && !DownloadStorage.isTreeAccessible(context, treeUri)) {
            // Target folder is disconnected/revoked: keep every source untouched.
            return@withContext MigrationResult(total, moved = 0, skipped = 0, failed = total)
        }

        var done = 0
        var moved = 0
        var skipped = 0
        var failed = 0
        onProgress(0, total)
        for (entity in completed) {
            val source = DownloadStorage.resolveSource(context, entity.fileName, entity.outputUri)
            if (source == null) {
                failed++
            } else if (isAlreadyAtTarget(source, treeUri)) {
                skipped++
            } else {
                val ok = try {
                    if (treeUri != null) moveToTree(entity, source, treeUri) else moveToInternal(entity, source)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(e, "Could not move download %s", entity.id)
                    false
                }
                if (ok) moved++ else failed++
            }
            done++
            onProgress(done, total)
        }
        MigrationResult(total = total, moved = moved, skipped = skipped, failed = failed)
    }

    private fun isAlreadyAtTarget(source: DownloadStorage.DownloadSource, treeUri: Uri?): Boolean =
        when (source) {
            is DownloadStorage.DownloadSource.Local -> treeUri == null
            is DownloadStorage.DownloadSource.TreeDocument ->
                treeUri != null && DownloadStorage.isDocumentUnderTree(source.uri, treeUri)
        }

    private suspend fun moveToTree(
        entity: DownloadEntity,
        source: DownloadStorage.DownloadSource,
        treeUri: Uri,
    ): Boolean {
        if (!DownloadStorage.isTreeAccessible(context, treeUri)) return false
        val root = DownloadStorage.treeRootDocumentUri(treeUri) ?: return false
        val existingNames = DownloadStorage.childDocumentUris(context, treeUri)?.keys ?: emptySet()
        val targetName = DownloadStorage.uniqueFileName(
            existingNames,
            DownloadStorage.sanitizeFileName(entity.fileName),
        )
        var newUri: Uri? = null
        var dbUpdated = false
        return try {
            newUri = DocumentsContract.createDocument(
                context.contentResolver,
                root,
                DownloadStorage.mimeTypeFor(targetName),
                targetName,
            ) ?: throw IOException("Could not create destination document")
            writeToDocument(source, newUri)
            verifyDocumentSize(source, newUri)
            downloadDao.updateCompletedLocation(
                entity.id,
                targetName,
                newUri.toString(),
                System.currentTimeMillis(),
            )
            dbUpdated = true
            cleanupOldCopy(source, entity.fileName)
            true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Timber.w(e, "Move to selected folder failed for %s", entity.fileName)
            if (!dbUpdated) {
                newUri?.let { uri ->
                    runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                }
            }
            false
        }
    }

    private suspend fun moveToInternal(entity: DownloadEntity, source: DownloadStorage.DownloadSource): Boolean {
        val dir = DownloadStorage.downloadDir(context)
        val existingNames = dir.list()?.toSet().orEmpty()
        val targetName = DownloadStorage.uniqueFileName(
            existingNames,
            DownloadStorage.sanitizeFileName(entity.fileName),
        )
        val target = File(dir, targetName)
        val temp = File(dir, ".migrate-${UUID.randomUUID()}.tmp")
        var dbUpdated = false
        return try {
            openSourceStream(source).use { input ->
                temp.outputStream().use { output ->
                    input.copyTo(output, DownloadStorage.COPY_BUFFER_BYTES)
                    output.flush()
                }
            }
            verifyLocalSize(source, temp.length())
            if (!temp.renameTo(target)) throw IOException("Could not finalize moved file")
            downloadDao.updateCompletedLocation(
                entity.id,
                targetName,
                null,
                System.currentTimeMillis(),
            )
            dbUpdated = true
            cleanupOldCopy(source, entity.fileName)
            true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Timber.w(e, "Move to internal storage failed for %s", entity.fileName)
            runCatching { temp.delete() }
            if (!dbUpdated) runCatching { target.delete() }
            false
        }
    }

    private fun openSourceStream(source: DownloadStorage.DownloadSource): InputStream =
        when (source) {
            is DownloadStorage.DownloadSource.Local -> source.file.inputStream()
            is DownloadStorage.DownloadSource.TreeDocument ->
                context.contentResolver.openInputStream(source.uri)
                    ?: throw IOException("Could not open source document")
        }

    private fun sourceLength(source: DownloadStorage.DownloadSource): Long? = when (source) {
        is DownloadStorage.DownloadSource.Local -> source.file.length()
        is DownloadStorage.DownloadSource.TreeDocument -> DownloadStorage.documentLength(context, source.uri)
    }

    private fun writeToDocument(source: DownloadStorage.DownloadSource, documentUri: Uri) {
        val output = context.contentResolver.openOutputStream(documentUri, "w")
            ?: throw IOException("Could not open destination document for writing")
        output.use { out ->
            openSourceStream(source).use { input ->
                input.copyTo(out, DownloadStorage.COPY_BUFFER_BYTES)
                out.flush()
            }
        }
    }

    private fun verifyDocumentSize(source: DownloadStorage.DownloadSource, documentUri: Uri) {
        val expected = sourceLength(source) ?: return
        val actual = DownloadStorage.documentLength(context, documentUri) ?: return
        if (expected != actual) throw IOException("Size mismatch after copy ($actual != $expected)")
    }

    private fun verifyLocalSize(source: DownloadStorage.DownloadSource, actual: Long) {
        val expected = sourceLength(source) ?: return
        if (expected != actual) throw IOException("Size mismatch after copy ($actual != $expected)")
    }

    private fun cleanupOldCopy(source: DownloadStorage.DownloadSource, fileName: String) {
        runCatching {
            when (source) {
                is DownloadStorage.DownloadSource.Local -> source.file.delete()
                is DownloadStorage.DownloadSource.TreeDocument ->
                    DocumentsContract.deleteDocument(context.contentResolver, source.uri)
            }
        }.onFailure { Timber.w(it, "Could not remove previous copy of %s", fileName) }
    }
}
