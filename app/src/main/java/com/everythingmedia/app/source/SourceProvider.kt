package com.everythingmedia.app.source

import com.everythingmedia.app.domain.model.*

interface SourceProvider {
    val id: String
    val name: String
    val priority: Int
    val isEnabled: Boolean
    val isAdult: Boolean

    suspend fun getCatalogs(): List<Catalog>
    suspend fun getCatalogItems(catalog: Catalog, extras: Map<String, String> = emptyMap()): List<MediaItem>
    suspend fun getMeta(type: String, id: String): MediaMeta?
    suspend fun getStreams(type: String, id: String): List<StreamLink>
    suspend fun getSubtitles(type: String, id: String, videoId: String? = null): List<Subtitle>
    suspend fun search(query: String, type: String? = null): List<MediaItem>
    suspend fun healthCheck(): Boolean
    suspend fun supportsResource(name: String, type: String? = null): Boolean = false
}
