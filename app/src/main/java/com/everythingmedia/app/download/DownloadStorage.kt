package com.everythingmedia.app.download

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import timber.log.Timber
import java.io.File
import java.io.IOException

/**
 * File naming plus storage placement for downloads.
 *
 * In-progress downloads (and resumable paused downloads) always live in app-private internal
 * storage so byte-range resume can use random access safely. Completed downloads stay there for
 * the default location, or are published into the user-selected Storage Access Framework tree
 * when one is configured. The published document URI is stored on the download row so existing
 * downloads stay playable no matter how the preference changes later.
 */
object DownloadStorage {
    private const val DOWNLOAD_DIR = "downloads"
    private val unsafeChars = Regex("[^A-Za-z0-9._ -]")
    private val allowedExtensions = setOf(
        "mp4", "mkv", "webm", "mov", "avi", "m4v", "ts", "flv", "3gp", "mp3", "m4a", "ogg", "opus", "wav", "flac", "m3u8", "mpd"
    )

    /** Produces a safe single path component (no slashes or traversal segments). */
    fun sanitizeFileName(raw: String, fallback: String = "media"): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        val cleaned = base.replace(unsafeChars, "_").trim('.', ' ').replace(Regex("\\s+"), " ")
        val safe = cleaned.ifBlank { fallback }.take(140)
        return if (safe == "." || safe == "..") fallback else safe
    }

    fun baseName(raw: String, fallback: String = "media"): String {
        val safe = sanitizeFileName(raw, fallback)
        val dot = safe.lastIndexOf('.')
        return if (dot > 0) safe.substring(0, dot).ifBlank { fallback } else safe
    }

    fun extensionFromUrl(url: String): String? {
        val parsed = url.toHttpUrlOrNull()
        val path = parsed?.encodedPath ?: url.substringBefore('?').substringBefore('#')
        val candidate = path.substringAfterLast('.', "").lowercase()
        return candidate.takeIf { it in allowedExtensions }
    }

    /** Picks a safe on-disk name, preferring the stream's own extension, then the URL's. */
    fun fileNameFor(
        rawName: String?,
        url: String,
        fallback: String = "media",
        disambiguator: String? = null,
    ): String {
        val cleaned = sanitizeFileName(rawName.orEmpty(), fallback)
        val nameExt = cleaned.substringAfterLast('.', "").lowercase().takeIf { it in allowedExtensions }
        val ext = nameExt ?: extensionFromUrl(url) ?: "mp4"
        val suffix = sanitizeFileName(disambiguator.orEmpty(), "").take(12)
            .takeIf { it.isNotBlank() }
            ?.let { "_$it" }
            .orEmpty()
        val base = baseName(cleaned, fallback).take((120 - suffix.length).coerceAtLeast(1))
        return "$base$suffix.$ext"
    }

    /** HLS/DASH manifests reference external segment URLs and cannot be saved as a single file. */
    fun isAdaptiveStream(url: String): Boolean {
        val path = url.toHttpUrlOrNull()?.encodedPath
            ?: url.substringBefore('?').substringBefore('#')
        val lower = path.lowercase()
        return lower.endsWith(".m3u8") || lower.endsWith(".mpd")
    }

    fun mimeTypeFor(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "avi" -> "video/x-msvideo"
        "ts" -> "video/mp2t"
        "flv" -> "video/x-flv"
        "3gp" -> "video/3gpp"
        "m3u8" -> "application/x-mpegURL"
        "mpd" -> "application/dash+xml"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "ogg", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        "flac" -> "audio/flac"
        else -> "application/octet-stream"
    }

    /** Returns [desired] or "name (n).ext" when the name is already taken in the target folder. */
    fun uniqueFileName(existing: Set<String>, desired: String): String {
        if (desired !in existing) return desired
        val dot = desired.lastIndexOf('.')
        val base = if (dot > 0) desired.substring(0, dot) else desired
        val ext = if (dot > 0) desired.substring(dot) else ""
        var index = 1
        while (true) {
            val candidate = "$base ($index)$ext"
            if (candidate !in existing) return candidate
            index++
        }
    }

    /** Internal app-private downloads directory (also used as the staging area for SAF downloads). */
    fun internalDownloadDir(context: Context): File = File(context.filesDir, DOWNLOAD_DIR)

    fun downloadDir(context: Context): File {
        val dir = internalDownloadDir(context)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** Internal location for a file: final destination for the default location, staging otherwise. */
    fun fileFor(context: Context, fileName: String): File =
        File(downloadDir(context), sanitizeFileName(fileName))

    // ---------------------------------------------------------------------------------------
    // Storage Access Framework helpers
    // ---------------------------------------------------------------------------------------

    private fun queryString(context: Context, uri: Uri, column: String): String? = try {
        context.contentResolver.query(uri, arrayOf(column), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }
    } catch (_: Exception) {
        null
    }

    fun treeRootDocumentUri(treeUri: Uri): Uri? = try {
        DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
    } catch (_: Exception) {
        null
    }

    fun queryDisplayName(context: Context, documentUri: Uri): String? =
        queryString(context, documentUri, DocumentsContract.Document.COLUMN_DISPLAY_NAME)

    fun documentExists(context: Context, documentUri: Uri): Boolean =
        queryString(context, documentUri, DocumentsContract.Document.COLUMN_DOCUMENT_ID) != null

    fun documentLength(context: Context, documentUri: Uri): Long? = try {
        context.contentResolver.query(
            documentUri,
            arrayOf(DocumentsContract.Document.COLUMN_SIZE),
            null, null, null,
        )?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }
    } catch (_: Exception) {
        null
    }

    fun hasPersistedWritePermission(context: Context, treeUri: Uri): Boolean = try {
        context.contentResolver.persistedUriPermissions.any { it.uri == treeUri && it.isWritePermission }
    } catch (_: Exception) {
        false
    }

    /** True only when the persisted grant is still held and the tree root document is reachable. */
    fun isTreeAccessible(context: Context, treeUri: Uri): Boolean {
        if (!hasPersistedWritePermission(context, treeUri)) return false
        val root = treeRootDocumentUri(treeUri) ?: return false
        return queryString(context, root, DocumentsContract.Document.COLUMN_DOCUMENT_ID) != null
    }

    /** Direct children of the tree root keyed by display name, or null if the tree is unavailable. */
    fun childDocumentUris(context: Context, treeUri: Uri): Map<String, Uri>? = try {
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootId)
        val result = LinkedHashMap<String, Uri>()
        context.contentResolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            ),
            null, null, null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val documentId = cursor.getString(0) ?: continue
                val displayName = cursor.getString(1) ?: continue
                result[displayName] = DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId)
            }
        }
        result
    } catch (_: Exception) {
        null
    }

    fun isDocumentUnderTree(documentUri: Uri, treeUri: Uri): Boolean =
        documentUri.toString().startsWith(treeUri.toString().trimEnd('/') + "/document/")

    data class LocationDescription(
        val isCustom: Boolean,
        val displayName: String,
        val folderName: String,
        val available: Boolean,
        val detail: String,
    )

    /** Resolves a human-readable description of a downloads location, including availability. */
    fun describeLocation(
        context: Context,
        treeUriString: String?,
        savedFolderName: String?,
    ): LocationDescription {
        if (treeUriString.isNullOrBlank()) {
            val dir = internalDownloadDir(context)
            return LocationDescription(
                isCustom = false,
                displayName = "Internal storage",
                folderName = DOWNLOAD_DIR,
                available = true,
                detail = dir.absolutePath,
            )
        }
        val treeUri = runCatching { Uri.parse(treeUriString) }.getOrNull()
        val root = treeUri?.let { treeRootDocumentUri(it) }
        val resolvedName = root?.let { queryDisplayName(context, it) }
            ?.takeIf { it.isNotBlank() }
            ?: savedFolderName?.takeIf { it.isNotBlank() }
            ?: "Selected folder"
        val available = treeUri != null && isTreeAccessible(context, treeUri)
        return LocationDescription(
            isCustom = true,
            displayName = resolvedName,
            folderName = resolvedName,
            available = available,
            detail = if (available) {
                "Shared folder via Storage Access Framework"
            } else {
                "Folder unavailable \u2014 access was revoked or the storage is disconnected. New downloads fall back to internal storage."
            },
        )
    }

    /**
     * Copies a fully downloaded staging file into the configured SAF folder. Returns the created
     * document URI, or null when the file should stay in internal storage (no custom folder,
     * unavailable folder, or any SAF failure). On failure the new document is rolled back and
     * the staging file is left untouched so it becomes a valid internal download.
     */
    fun publishToTree(
        context: Context,
        treeUriString: String,
        stagingFile: File,
        fileName: String,
        deleteStagingOnSuccess: Boolean = true,
    ): String? {
        val treeUri = runCatching { Uri.parse(treeUriString) }.getOrNull() ?: return null
        if (!isTreeAccessible(context, treeUri)) {
            Timber.w("Downloads folder unavailable; keeping %s in internal storage", fileName)
            return null
        }
        val root = treeRootDocumentUri(treeUri) ?: return null
        val existingNames = childDocumentUris(context, treeUri)?.keys ?: emptySet()
        val targetName = uniqueFileName(existingNames, sanitizeFileName(fileName))
        var documentUri: Uri? = null
        return try {
            documentUri = DocumentsContract.createDocument(
                context.contentResolver,
                root,
                mimeTypeFor(targetName),
                targetName,
            ) ?: throw IOException("Could not create document in selected folder")
            val output = context.contentResolver.openOutputStream(documentUri, "w")
                ?: throw IOException("Could not open document for writing")
            output.use { out ->
                stagingFile.inputStream().use { input -> input.copyTo(out, COPY_BUFFER_BYTES) }
                out.flush()
            }
            val copiedLength = documentLength(context, documentUri)
            if (copiedLength != null && copiedLength != stagingFile.length()) {
                throw IOException("Size mismatch after copying to selected folder")
            }
            if (deleteStagingOnSuccess) runCatching { stagingFile.delete() }
            documentUri.toString()
        } catch (e: Exception) {
            Timber.w(e, "Failed to publish %s to selected folder; falling back to internal storage", fileName)
            documentUri?.let { uri ->
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
            }
            null
        }
    }

    // ---------------------------------------------------------------------------------------
    // Resolving and deleting stored downloads
    // ---------------------------------------------------------------------------------------

    sealed interface DownloadSource {
        data class Local(val file: File) : DownloadSource
        data class TreeDocument(val uri: Uri) : DownloadSource
    }

    /** Resolves where a download's bytes currently live, checking that they are still accessible. */
    suspend fun resolveSource(context: Context, fileName: String, outputUri: String?): DownloadSource? =
        withContext(Dispatchers.IO) {
            if (!outputUri.isNullOrBlank()) {
                val uri = runCatching { Uri.parse(outputUri) }.getOrNull()
                if (uri != null && documentExists(context, uri)) DownloadSource.TreeDocument(uri) else null
            } else {
                val file = fileFor(context, fileName)
                if (file.exists() && file.length() > 0L) DownloadSource.Local(file) else null
            }
        }

    /**
     * Deletes stored bytes for a download. Partial/cancelled downloads only ever have an internal
     * staging file, so [includeCompleted] is false for those and true for full deletion.
     */
    suspend fun deleteStoredFiles(
        context: Context,
        fileName: String,
        outputUri: String?,
        includeCompleted: Boolean,
    ) = withContext(Dispatchers.IO) {
        if (includeCompleted && !outputUri.isNullOrBlank()) {
            val uri = runCatching { Uri.parse(outputUri) }.getOrNull()
            if (uri != null) {
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                    .onFailure { Timber.w(it, "Could not delete document for %s", fileName) }
            }
        }
        runCatching { fileFor(context, fileName).delete() }
        Unit
    }

    const val COPY_BUFFER_BYTES = 64 * 1024
}
