package com.everythingmedia.app.source

import com.everythingmedia.app.domain.model.*

interface SourceProvider {
    val id: String
    val name: String
    val priority: Int
    val isEnabled: Boolean
    val isAdult: Boolean

    /**
     * Transport URL of the addon (manifest URL for Stremio, repository URL for other kinds).
     * Attached to every returned [StreamLink] as immutable source provenance for diagnostics
     * and debrid/proxy routing.
     */
    val transportUrl: String get() = ""

    suspend fun getCatalogs(): List<Catalog>
    suspend fun getCatalogItems(catalog: Catalog, extras: Map<String, String> = emptyMap()): List<MediaItem>
    suspend fun getMeta(type: String, id: String): MediaMeta?
    suspend fun getStreams(type: String, id: String): List<StreamLink>
    suspend fun getSubtitles(type: String, id: String, videoId: String? = null): List<Subtitle>
    suspend fun search(query: String, type: String? = null): List<MediaItem>
    suspend fun healthCheck(): Boolean
    suspend fun supportsResource(name: String, type: String? = null): Boolean = false

    /**
     * True when this provider accepts [id] for [type] and optional [resource]. Stremio providers
     * check manifest/resource `idPrefixes` so custom ids (`jstrm:`, `porndb:`, `https://...`)
     * are routed to the right addon.
     */
    suspend fun supportsId(type: String, id: String, resource: String? = null): Boolean = true
}
