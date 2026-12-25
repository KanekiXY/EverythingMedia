package com.everythingmedia.app.data.local.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface AddonDao {
    @Query("SELECT * FROM addons ORDER BY priority ASC")
    fun getAll(): Flow<List<AddonEntity>>

    @Query("SELECT * FROM addons ORDER BY priority ASC")
    fun getAllAddons(): Flow<List<AddonEntity>>

    @Query("SELECT * FROM addons WHERE isEnabled = 1 ORDER BY priority ASC")
    fun getEnabled(): Flow<List<AddonEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(addon: AddonEntity)

    @Update
    suspend fun update(addon: AddonEntity)

    @Delete
    suspend fun delete(addon: AddonEntity)

    @Query("DELETE FROM addons WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT * FROM addons WHERE id = :id")
    suspend fun getById(id: String): AddonEntity?
}

@Dao
interface RepoDao {
    @Query("SELECT * FROM repos ORDER BY priority ASC")
    fun getAll(): Flow<List<RepoEntity>>

    @Query("SELECT * FROM repos WHERE isEnabled = 1 ORDER BY priority ASC")
    fun getEnabled(): Flow<List<RepoEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(repo: RepoEntity)

    @Update
    suspend fun update(repo: RepoEntity)

    @Delete
    suspend fun delete(repo: RepoEntity)

    @Query("DELETE FROM repos WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface PluginDao {
    @Query("SELECT * FROM plugins WHERE repoId = :repoId")
    fun getByRepo(repoId: String): Flow<List<PluginEntity>>

    @Query("SELECT * FROM plugins")
    fun getAll(): Flow<List<PluginEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(plugin: PluginEntity)

    @Delete
    suspend fun delete(plugin: PluginEntity)

    @Query("DELETE FROM plugins WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface LibraryDao {
    @Query("SELECT * FROM library ORDER BY addedAt DESC")
    fun getAll(): Flow<List<LibraryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: LibraryEntity)

    @Delete
    suspend fun delete(item: LibraryEntity)

    @Query("DELETE FROM library WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT * FROM library WHERE mediaId = :mediaId")
    suspend fun getByMediaId(mediaId: String): LibraryEntity?
}

@Dao
interface WatchProgressDao {
    @Query("SELECT * FROM watch_progress ORDER BY updatedAt DESC LIMIT 20")
    fun getRecent(): Flow<List<WatchProgressEntity>>

    @Query("SELECT * FROM watch_progress WHERE mediaId = :mediaId AND ((episodeId IS NULL AND :episodeId IS NULL) OR episodeId = :episodeId)")
    suspend fun get(mediaId: String, episodeId: String?): WatchProgressEntity?

    @Query("SELECT * FROM watch_progress WHERE mediaId = :mediaId ORDER BY updatedAt DESC LIMIT 1")
    suspend fun getLatestForMedia(mediaId: String): WatchProgressEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(progress: WatchProgressEntity)

    @Query("DELETE FROM watch_progress WHERE mediaId = :mediaId AND ((episodeId IS NULL AND :episodeId IS NULL) OR episodeId = :episodeId)")
    suspend fun delete(mediaId: String, episodeId: String?)
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun getAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE status = :status ORDER BY createdAt DESC")
    fun getByStatus(status: String): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE status IN ('queued','downloading','paused') ORDER BY createdAt ASC")
    fun getActive(): Flow<List<DownloadEntity>>

    @Query("SELECT COUNT(*) FROM downloads WHERE status IN ('queued','downloading','paused')")
    fun getActiveCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(download: DownloadEntity)

    @Update
    suspend fun update(download: DownloadEntity)

    @Query("UPDATE downloads SET status = :status, updatedAt = :now WHERE id = :id")
    suspend fun updateStatus(id: String, status: String, now: Long = System.currentTimeMillis())

    @Query("UPDATE downloads SET status = 'downloading', updatedAt = :now WHERE id = :id AND status IN ('queued', 'downloading')")
    suspend fun markDownloading(id: String, now: Long = System.currentTimeMillis()): Int

    @Query("UPDATE downloads SET totalBytes = :totalBytes, updatedAt = :now WHERE id = :id")
    suspend fun updateTotalBytes(id: String, totalBytes: Long, now: Long = System.currentTimeMillis())

    @Query("UPDATE downloads SET downloadedBytes = 0, speedBytesPerSec = 0, etaSeconds = 0, outputUri = NULL, status = 'queued', updatedAt = :now WHERE id = :id")
    suspend fun resetForRetry(id: String, now: Long = System.currentTimeMillis())

    @Query("UPDATE downloads SET downloadedBytes = :bytes, speedBytesPerSec = :speed, etaSeconds = :eta, updatedAt = :now WHERE id = :id")
    suspend fun updateProgress(id: String, bytes: Long, speed: Long, eta: Long, now: Long = System.currentTimeMillis())

    /** Records the SAF document URI of a completed download; null means it lives in internal storage. */
    @Query("UPDATE downloads SET outputUri = :outputUri, updatedAt = :now WHERE id = :id")
    suspend fun updateOutputUri(id: String, outputUri: String?, now: Long = System.currentTimeMillis())

    /** Updates both the file name and storage URI after relocating a completed download. */
    @Query("UPDATE downloads SET fileName = :fileName, outputUri = :outputUri, updatedAt = :now WHERE id = :id")
    suspend fun updateCompletedLocation(id: String, fileName: String, outputUri: String?, now: Long = System.currentTimeMillis())

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT * FROM downloads WHERE id = :id")
    suspend fun getById(id: String): DownloadEntity?

    @Query("SELECT * FROM downloads WHERE status = 'completed' ORDER BY createdAt DESC")
    suspend fun getCompletedOnce(): List<DownloadEntity>

    @Query("SELECT COUNT(*) FROM downloads WHERE status = 'completed'")
    fun getCompletedCount(): Flow<Int>
}

@Dao
interface CatalogCacheDao {
    @Query("SELECT * FROM catalog_cache ORDER BY updatedAt DESC")
    fun getAll(): Flow<List<CatalogCacheEntity>>

    @Query("SELECT * FROM catalog_cache")
    suspend fun getAllOnce(): List<CatalogCacheEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CatalogCacheEntity)

    @Query("DELETE FROM catalog_cache WHERE addonId = :addonId AND catalogId = :catalogId AND type = :type")
    suspend fun delete(addonId: String, catalogId: String, type: String)

    @Query("DELETE FROM catalog_cache WHERE addonId = :addonId")
    suspend fun deleteByAddon(addonId: String)

    @Query("DELETE FROM catalog_cache")
    suspend fun clear()
}

@Dao
interface WatchlistDao {
    @Query("SELECT * FROM watchlist ORDER BY addedAt DESC")
    fun getAll(): Flow<List<WatchlistEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: WatchlistEntity)

    @Delete
    suspend fun delete(item: WatchlistEntity)

    @Query("DELETE FROM watchlist WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT * FROM watchlist WHERE mediaId = :mediaId")
    suspend fun getByMediaId(mediaId: String): WatchlistEntity?
}
