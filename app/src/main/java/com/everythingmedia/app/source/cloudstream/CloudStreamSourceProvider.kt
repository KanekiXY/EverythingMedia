package com.everythingmedia.app.source.cloudstream

import com.everythingmedia.app.domain.model.*
import com.everythingmedia.app.source.SourceProvider

/**
 * Stub adapter for CloudStream providers loaded via DexClassLoader.
 * Real implementations are loaded dynamically from .cs3 archives.
 * This interface defines the contract the dynamic loader must satisfy.
 */
interface CloudStreamProviderAdapter {
    val name: String
    val lang: String
    val isAdult: Boolean
    val tvTypes: List<String>
    suspend fun search(query: String): List<MediaItem>
    suspend fun getMainPage(): List<Pair<String, List<MediaItem>>>
    suspend fun load(url: String): MediaMeta?
    suspend fun loadLinks(url: String): List<StreamLink>
}

class CloudStreamSourceProvider(
    override val id: String,
    override val name: String,
    private val adapter: CloudStreamProviderAdapter,
    override val priority: Int = 0,
    override val isEnabled: Boolean = true,
    override val isAdult: Boolean = false,
) : SourceProvider {

    override suspend fun getCatalogs(): List<Catalog> = emptyList()

    override suspend fun getCatalogItems(catalog: Catalog, extras: Map<String, String>): List<MediaItem> = emptyList()

    override suspend fun getMeta(type: String, id: String): MediaMeta? = null

    override suspend fun getStreams(type: String, id: String): List<StreamLink> = emptyList()

    override suspend fun getSubtitles(type: String, id: String, videoId: String?): List<Subtitle> = emptyList()

    override suspend fun search(query: String, type: String?): List<MediaItem> {
        return adapter.search(query)
    }

    override suspend fun healthCheck(): Boolean = true

    // CloudStream uses load/loadLinks directly; expose via adapter
    fun adapter(): CloudStreamProviderAdapter = adapter
}
