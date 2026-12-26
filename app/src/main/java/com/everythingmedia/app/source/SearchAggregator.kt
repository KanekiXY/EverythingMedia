package com.everythingmedia.app.source

import com.everythingmedia.app.domain.model.MediaItem
import com.everythingmedia.app.domain.model.MediaTypeNormalizer
import com.everythingmedia.app.domain.model.SearchResultPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/**
 * Aggregates search results across every eligible provider.
 *
 * Guarantees:
 * - Every provider is queried independently in parallel; failures/timeouts never cancel
 *   another provider's results.
 * - The merge key is `canonicalId + contentType + addonId`, so results from one addon
 *   (Torrentio) can never replace or hide results from another addon (SceneFTP).
 * - Every search item carries its provider's addonId/providerName provenance, so a catalog
 *   search addon cannot be mistaken for a stream addon even when both return the same title.
 */
object SearchAggregator {

    /** Exact per-addon result counts for diagnostics/logging. */
    data class AddonSearchResult(
        val addonId: String,
        val addonName: String,
        val manifestUrl: String,
        val raw: Int,
        val adult: Int,
        val accepted: Int,
        val merged: Int,
        val postFilter: Int,
    )

    suspend fun aggregate(
        providers: List<SourceProvider>,
        query: String,
        type: String?,
        showAdult: Boolean,
        timeoutMs: Long = 6_000L,
        onProviderResult: ((List<MediaItem>, AddonSearchResult) -> Unit)? = null,
    ): List<MediaItem> {
        val dedup = LinkedHashMap<String, MediaItem>()
        val filterType = MediaTypeNormalizer.parseFilterType(type)
        val mutex = Mutex()
        supervisorScope {
            providers.forEach { provider ->
                Timber.d(
                    "Search dispatch addonId=%s manifestUrl=%s query=\"%s\" type=%s",
                    provider.id, provider.transportUrl, query, type,
                )
                launch(Dispatchers.IO) {
                    val items = try {
                        val result = withTimeoutOrNull(timeoutMs) {
                            provider.search(query, type)
                        }
                        if (result == null) {
                            Timber.w(
                                "Search provider timeout addonId=%s manifestUrl=%s query=\"%s\" type=%s timeoutMs=%d",
                                provider.id, provider.transportUrl, query, type, timeoutMs,
                            )
                            emptyList()
                        } else {
                            result
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.w(
                            e,
                            "Search provider failed addonId=%s manifestUrl=%s query=\"%s\" type=%s reason=%s",
                            provider.id, provider.transportUrl, query, type, e.message,
                        )
                        emptyList()
                    }
                    // Attach provenance before merging so the composite key always has an addonId.
                    val owned = items.map { item ->
                        if (item.providerId.isBlank() || item.providerName.isBlank()) {
                            item.copy(
                                providerId = item.providerId.ifBlank { provider.id },
                                providerName = item.providerName.ifBlank { provider.name },
                            )
                        } else {
                            item
                        }
                    }
                    val adult = owned.count { it.isAdultContent }
                    Timber.d(
                        "Search provider raw addonId=%s manifestUrl=%s query=\"%s\" type=%s raw=%d",
                        provider.id, provider.transportUrl, query, type, owned.size,
                    )
                    mutex.withLock {
                        var accepted = 0
                        owned.forEach { item ->
                            if (SearchResultPolicy.matchesAdult(item, showAdult)) {
                                accepted++
                                SearchResultPolicy.add(dedup, item)
                            }
                        }
                        val snapshot = SearchResultPolicy.filter(dedup.values, filterType, showAdult = showAdult)
                        val stats = AddonSearchResult(
                            addonId = provider.id,
                            addonName = provider.name,
                            manifestUrl = provider.transportUrl,
                            raw = owned.size,
                            adult = adult,
                            accepted = accepted,
                            merged = dedup.size,
                            postFilter = snapshot.size,
                        )
                        Timber.d(
                            "Search provider done addonId=%s manifestUrl=%s query=\"%s\" type=%s raw=%d adult=%d accepted=%d merged=%d postFilter=%d",
                            provider.id, provider.transportUrl, query, type, stats.raw, stats.adult,
                            stats.accepted, stats.merged, stats.postFilter,
                        )
                        if (stats.raw == 0) {
                            Timber.d(
                                "Search provider empty addonId=%s manifestUrl=%s query=\"%s\" type=%s",
                                provider.id, provider.transportUrl, query, type,
                            )
                        }
                        // Emit in merge-lock order so a slower/earlier snapshot can never
                        // overwrite a later snapshot that already contains another addon.
                        onProviderResult?.invoke(snapshot, stats)
                    }
                }
            }
        }
        return mutex.withLock {
            SearchResultPolicy.filter(dedup.values, filterType, showAdult = showAdult)
        }
    }
}
