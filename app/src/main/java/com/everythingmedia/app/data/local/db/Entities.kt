package com.everythingmedia.app.data.local.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "addons")
data class AddonEntity(
    @PrimaryKey val id: String,
    val name: String,
    val manifestUrl: String,
    val baseUrl: String = "",
    val version: String = "",
    val isEnabled: Boolean = true,
    val isAdult: Boolean = false,
    val priority: Int = 0,
    val type: String = "stremio", // stremio | cloudstream_repo
    val installedAt: Long = System.currentTimeMillis(),
    /** Serialized manifest snapshot preserving types, catalogs, idPrefixes and behaviorHints. */
    val manifestJson: String = "",
)

@Entity(tableName = "repos")
data class RepoEntity(
    @PrimaryKey val id: String,
    val name: String,
    val repoUrl: String,
    val description: String? = null,
    val manifestVersion: Int? = null,
    val pluginLists: String = "", // comma separated
    val isEnabled: Boolean = true,
    val isAdult: Boolean = false,
    val priority: Int = 0,
    val installedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "plugins")
data class PluginEntity(
    @PrimaryKey val id: String,
    val repoId: String,
    val name: String,
    val internalName: String? = null,
    val author: String? = null,
    val version: Int = 0,
    val language: String? = null,
    val adult: Boolean = false,
    val url: String? = null,
    val isEnabled: Boolean = true,
    val installedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "library")
data class LibraryEntity(
    @PrimaryKey val id: String,
    val mediaId: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val providerId: String? = null,
    val addedAt: Long = System.currentTimeMillis(),
    /** Exact addon/catalog type (`Porn`, `movie`, `series`, ...) used for detail requests. */
    val rawType: String = "",
    /** True when saved from an adult catalog/item so NSFW filtering works for movie-type rows too. */
    val isAdult: Boolean = false,
)

@Entity(tableName = "watch_progress")
data class WatchProgressEntity(
    @PrimaryKey val mediaId: String,
    val episodeId: String? = null,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val updatedAt: Long = System.currentTimeMillis(),
    val name: String = "",
    val poster: String? = null,
    val mediaType: String = "",
    val providerId: String = "",
    /** Exact addon/catalog type for Continue Watching detail/stream handoff. */
    val rawType: String = "",
    /** True when playback came from an adult source/item. */
    val isAdult: Boolean = false,
)

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val id: String,
    val url: String,
    val fileName: String,
    val mediaId: String? = null,
    val episodeId: String? = null,
    val totalBytes: Long = 0,
    val downloadedBytes: Long = 0,
    val status: String = "queued", // queued, downloading, paused, completed, failed, cancelled
    val headers: String = "", // newline-separated key:value request headers
    val outputUri: String? = null,
    val speedBytesPerSec: Long = 0,
    val etaSeconds: Long = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val mediaType: String? = null,
    /** Pipe-delimited media genres captured at enqueue time for playback defaults. */
    val genres: String = "",
    /** Exact addon/catalog type captured at enqueue time for playback handoff. */
    val rawType: String = "",
    /** True when the download came from adult content. */
    val isAdult: Boolean = false,
)

@Entity(
    tableName = "catalog_cache",
    primaryKeys = ["addonId", "catalogId", "type"],
    indices = [Index("addonId"), Index("type"), Index("updatedAt")],
)
data class CatalogCacheEntity(
    val addonId: String,
    val catalogId: String,
    val type: String,
    val title: String,
    val providerName: String = "",
    val payload: String,
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "watchlist")
data class WatchlistEntity(
    @PrimaryKey val id: String,
    val mediaId: String,
    val name: String,
    val poster: String? = null,
    val type: String,
    val addedAt: Long = System.currentTimeMillis(),
    /** Exact addon/catalog type (`Porn`, `movie`, `series`, ...) used for detail requests. */
    val rawType: String = "",
    /** True when saved from an adult catalog/item. */
    val isAdult: Boolean = false,
)
