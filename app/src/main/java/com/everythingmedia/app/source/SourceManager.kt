package com.everythingmedia.app.source

import com.everythingmedia.app.domain.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SourceManager @Inject constructor() {
    private val _providers = MutableStateFlow<List<SourceProvider>>(emptyList())
    val providers: StateFlow<List<SourceProvider>> = _providers.asStateFlow()

    fun setProviders(list: List<SourceProvider>) {
        _providers.value = list.sortedBy { it.priority }
    }

    fun addProvider(provider: SourceProvider) {
        _providers.update { (it + provider).sortedBy { p -> p.priority } }
    }

    fun removeProvider(id: String) {
        _providers.update { list -> list.filterNot { it.id == id } }
    }

    fun getEnabled(): List<SourceProvider> = _providers.value.filter { it.isEnabled }

    suspend fun getProvidersWithResource(name: String, type: String? = null): List<SourceProvider> {
        val providers = getEnabled()
        if (providers.isEmpty()) return emptyList()
        return coroutineScope {
            providers.map { provider ->
                async {
                    val supported = try {
                        provider.supportsResource(name, type)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                    provider to supported
                }
            }.awaitAll().mapNotNull { (provider, supported) -> provider.takeIf { supported } }
        }
    }

    suspend fun searchAll(query: String, type: String? = null): Flow<MediaItem> = flow {
        val results = coroutineScope {
            getEnabled().map { provider ->
                async {
                    try {
                        provider.search(query, type)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }.awaitAll()
        }
        results.flatten().forEach { emit(it) }
    }

    suspend fun getCatalogItems(
        provider: SourceProvider,
        catalog: Catalog,
        extras: Map<String, String> = emptyMap(),
    ): List<MediaItem> {
        return try {
            provider.getCatalogItems(catalog, extras)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun getMeta(provider: SourceProvider, type: String, id: String): MediaMeta? {
        return try {
            provider.getMeta(type, id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    suspend fun getStreams(provider: SourceProvider, type: String, id: String): List<StreamLink> {
        return try {
            provider.getStreams(type, id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun getSubtitles(
        provider: SourceProvider,
        type: String,
        id: String,
        videoId: String? = null,
    ): List<Subtitle> {
        return try {
            provider.getSubtitles(type, id, videoId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }
}
