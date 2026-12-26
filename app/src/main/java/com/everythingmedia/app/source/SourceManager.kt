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
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SourceManager @Inject constructor() {
    private val _providers = MutableStateFlow<List<SourceProvider>>(emptyList())
    val providers: StateFlow<List<SourceProvider>> = _providers.asStateFlow()

    fun setProviders(list: List<SourceProvider>) {
        // Never silently drop a provider: two installed addons must both be queried even if
        // their instance ids collide (StreamResolution.fetchAll disambiguates partitions at
        // fetch time). Only exact duplicate *instances* (the same object listed twice) are
        // removed, which never excludes a distinct addon.
        val deduped = list.distinct()
        if (deduped.size != list.size) {
            Timber.w(
                "SourceManager removed identical duplicate provider instances removed=%d",
                list.size - deduped.size,
            )
        }
        val collidingIds = deduped.groupBy { it.id.ifBlank { it.name } }.filterValues { it.size > 1 }
        if (collidingIds.isNotEmpty()) {
            Timber.w(
                "SourceManager detected providers sharing an instance id; keeping all and " +
                    "disambiguating partitions at fetch time ids=%s",
                collidingIds.keys,
            )
        }
        _providers.value = deduped.sortedBy { it.priority }
        Timber.d(
            "SourceManager providers set count=%d providers=%s",
            deduped.size, deduped.joinToString(",") { "${it.name}(${it.id})${if (it.isAdult) "[adult]" else ""}" },
        )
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
        if (providers.isEmpty()) {
            Timber.d("Resource lookup resource=%s type=%s providers=0 selected=0", name, type)
            return emptyList()
        }
        val evaluated = coroutineScope {
            providers.map { provider ->
                async {
                    val supported = try {
                        provider.supportsResource(name, type)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.w(
                            e,
                            "Provider resource check failed addon=%s id=%s resource=%s type=%s reason=%s",
                            provider.name, provider.id, name, type, e.message,
                        )
                        false
                    }
                    if (!supported) {
                        Timber.d(
                            "Provider skipped addon=%s id=%s resource=%s type=%s reason=resource-not-supported",
                            provider.name, provider.id, name, type,
                        )
                    }
                    provider to supported
                }
            }.awaitAll()
        }
        val selected = evaluated.mapNotNull { (provider, supported) -> provider.takeIf { supported } }
        Timber.d(
            "Resource lookup resource=%s type=%s providers=%d selected=%d skipped=%s",
            name, type, providers.size, selected.size,
            evaluated.filterNot { it.second }.joinToString(",") { it.first.name },
        )
        return selected
    }

    /**
     * Returns providers able to handle the exact addon `type` and custom `id`, ordered so the
     * catalog provider wins first, then providers whose id-prefix rules accept the id.
     */
    suspend fun getProvidersFor(
        resource: String,
        type: String,
        id: String,
        preferredProviderId: String = "",
        fallbackToAllEnabled: Boolean = true,
    ): List<SourceProvider> {
        val withResource = try {
            getProvidersWithResource(resource, type)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(
                e,
                "Resource lookup failed resource=%s type=%s id=%s reason=%s",
                resource, type, id, e.message,
            )
            emptyList()
        }
        val enabled = getEnabled()
        val resourceCandidates = if (withResource.isEmpty() && fallbackToAllEnabled) {
            Timber.d(
                "Resource lookup fallback resource=%s type=%s id=%s reason=no-provider-declares-resource",
                resource, type, id,
            )
            enabled
        } else {
            withResource
        }
        if (resourceCandidates.isEmpty()) return emptyList()
        // The provider that supplied the catalog row is always kept in the lookup pool even if
        // its manifest resource/type declaration is incomplete, so adult/custom addons are not
        // silently skipped during detail/stream handoff.
        val preferred = preferredProviderId.takeIf { it.isNotBlank() }?.let { idOrPrefix ->
            enabled.firstOrNull { it.id == idOrPrefix }
        }
        val candidates = if (preferred != null && resourceCandidates.none { it.id == preferred.id }) {
            Timber.d(
                "Lookup added preferred provider not declared for resource addon=%s id=%s resource=%s type=%s mediaId=%s",
                preferred.name, preferred.id, resource, type, id,
            )
            listOf(preferred) + resourceCandidates
        } else {
            resourceCandidates
        }
        val matched = coroutineScope {
            candidates.map { provider ->
                async {
                    val matches = try {
                        provider.supportsId(type, id, resource)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.w(
                            e,
                            "Provider id check failed addon=%s id=%s type=%s mediaId=%s resource=%s reason=%s",
                            provider.name, provider.id, type, id, resource, e.message,
                        )
                        // Keep the provider in the candidate pool when its manifest is unreadable.
                        true
                    }
                    if (!matches) {
                        Timber.d(
                            "Provider id-prefix skipped addon=%s id=%s type=%s mediaId=%s resource=%s",
                            provider.name, provider.id, type, id, resource,
                        )
                    }
                    // Keyed by provider instance (not id) so two instances sharing an id are
                    // evaluated independently and one can never shadow the other.
                    provider to matches
                }
            }.awaitAll().toMap()
        }
        // Strict id-prefix matching: a provider that declares idPrefixes which reject this id
        // is not queried (declared prefixes act as an allow-list; missing/null prefixes keep
        // matching everything). The provider that supplied the catalog row is always exempt.
        val strictlyMatched = candidates.filter { candidate ->
            candidate.id == preferredProviderId || matched[candidate] == true
        }
        val finalCandidates = if (strictlyMatched.isEmpty()) {
            Timber.w(
                "Id-prefix strict filter removed every candidate resource=%s type=%s mediaId=%s candidates=%s; falling back to full candidate pool",
                resource, type, id,
                candidates.joinToString(",") { "${it.name}(${it.id})" },
            )
            candidates
        } else if (strictlyMatched.size != candidates.size) {
            val excluded = candidates.filterNot { it in strictlyMatched }
            Timber.d(
                "Lookup excluded id-prefix non-matching addons resource=%s type=%s mediaId=%s excluded=%s",
                resource, type, id, excluded.joinToString(",") { "${it.name}(${it.id})" },
            )
            strictlyMatched
        } else {
            strictlyMatched
        }
        val ranked = SourceLookupPolicy.rankProviders(
            providers = finalCandidates,
            preferredProviderId = preferredProviderId,
            idMatchedProviderIds = matched.filterValues { it }.keys.map { it.id }.toSet(),
        )
        Timber.d(
            "Lookup providers resource=%s type=%s mediaId=%s preferred=%s candidates=%d ordered=%s",
            resource, type, id, preferredProviderId, finalCandidates.size,
            ranked.joinToString(",") { it.name },
        )
        return ranked
    }

    suspend fun searchAll(query: String, type: String? = null): Flow<MediaItem> = flow {
        val results = coroutineScope {
            getEnabled().map { provider ->
                async {
                    try {
                        val items = provider.search(query, type)
                        Timber.d(
                            "searchAll provider addon=%s id=%s query=\"%s\" type=%s raw=%d",
                            provider.name, provider.id, query, type, items.size,
                        )
                        items
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.w(
                            e,
                            "searchAll provider failed addon=%s id=%s query=\"%s\" type=%s reason=%s",
                            provider.name, provider.id, query, type, e.message,
                        )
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
        } catch (e: Exception) {
            Timber.w(
                e,
                "Catalog fetch failed addon=%s id=%s catalog=%s type=%s extras=%s reason=%s",
                provider.name, provider.id, catalog.id, catalog.type, extras, e.message,
            )
            emptyList()
        }
    }

    suspend fun getMeta(provider: SourceProvider, type: String, id: String): MediaMeta? {
        return try {
            provider.getMeta(type, id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(
                e,
                "Meta fetch failed addon=%s id=%s type=%s mediaId=%s reason=%s",
                provider.name, provider.id, type, id, e.message,
            )
            null
        }
    }

    suspend fun getStreams(provider: SourceProvider, type: String, id: String): List<StreamLink> {
        return try {
            provider.getStreams(type, id)
                .map { stream -> StreamResolution.withProvenance(stream, provider) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(
                e,
                "Stream fetch failed addon=%s id=%s type=%s mediaId=%s reason=%s",
                provider.name, provider.id, type, id, e.message,
            )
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
        } catch (e: Exception) {
            Timber.w(
                e,
                "Subtitles fetch failed addon=%s id=%s type=%s mediaId=%s videoId=%s reason=%s",
                provider.name, provider.id, type, id, videoId, e.message,
            )
            emptyList()
        }
    }
}
