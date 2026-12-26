package com.everythingmedia.app.source

import com.everythingmedia.app.domain.model.StreamLink
import com.everythingmedia.app.domain.model.StreamQualityParser
import com.everythingmedia.app.domain.model.StreamSort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.concurrent.atomic.AtomicInteger

/**
 * Central stream aggregation policy for multi-addon playback.
 *
 * Guarantees:
 * - Every eligible provider is queried independently in parallel with its own timeout; one slow,
 *   empty, or failing addon can never cancel or clear another addon's results.
 * - Results are partitioned per provider instance id, never keyed by addon name, host, infoHash,
 *   or media id alone, so duplicate configs of the same addon family cannot collide.
 * - Deduplication is scoped: exact duplicates are collapsed only within one provider instance
 *   and only when truly identical (content + headers + behavior hints); cross-provider matches
 *   are always retained as separate selectable variants.
 * - Snapshot publishing is guarded by a caller-supplied request token so stale responses from an
 *   earlier episode/media selection never overwrite the active picker.
 */
object StreamResolution {

    /** Per-provider fetch outcome used for diagnostics and per-provider counters. */
    data class AddonFetchResult(
        val addonId: String,
        val addonName: String,
        val raw: Int,
        val kept: Int,
        val timedOut: Boolean,
        val error: String? = null,
    )

    /** Per-request diagnostic summary (providers queried / responded / empty / timed out / failed). */
    data class FetchDiagnostics(
        val providersQueried: Int = 0,
        val responded: Int = 0,
        val empty: Int = 0,
        val timedOut: Int = 0,
        val failed: Int = 0,
        val rawTotal: Int = 0,
        val dedupTotal: Int = 0,
    )

    /** Result of a multi-provider stream fetch: merged stream list plus diagnostics. */
    data class FetchOutcome(
        val streams: List<StreamLink>,
        val diagnostics: FetchDiagnostics,
    )

    /** One provider chip in the picker UI: stable key, display label, and stream count. */
    data class ProviderChip(
        val key: String,
        val label: String,
        val count: Int,
    )

    /** Stable per-instance identity of the addon that returned a stream. */
    fun providerKeyOf(stream: StreamLink): String =
        stream.providerId.ifBlank { stream.providerName }

    /**
     * Stable stream identity for UI keys/selection/handoff:
     * `providerInstanceId + streamIndex/hash`. Never changes when other addons are added.
     */
    fun streamUid(stream: StreamLink): String {
        val suffix = stream.id.takeIf { it.isNotBlank() } ?: canonicalKey(stream)
        return "${providerKeyOf(stream)}|$suffix"
    }

    /**
     * Content identity of a stream *within one provider*. Prefers the infoHash, then the URL,
     * then id/name, and appends a signature of the request headers and behavior hints so two
     * entries that differ only by proxy headers/Debrid route are never collapsed into one.
     */
    fun canonicalKey(stream: StreamLink): String {
        val content = stream.infoHash?.takeIf { it.isNotBlank() }?.let { "hash:$it" }
            ?: stream.url?.takeIf { it.isNotBlank() }?.let { "url:$it" }
            ?: "id:" + (stream.id.takeIf { it.isNotBlank() } ?: stream.name)
        val headerSignature = stream.headers.entries
            .sortedBy { it.key.lowercase() }
            .joinToString("&") { "${it.key.lowercase()}=${it.value}" }
        val hintSignature = stream.behaviorHints?.let { hints ->
            buildString {
                append("nwr=").append(hints.notWebReady)
                append("|bg=").append(hints.bingeGroup.orEmpty())
                append('|').append(
                    (hints.proxyHeaders ?: emptyMap()).entries
                        .sortedBy { it.key.lowercase() }
                        .joinToString("&") { "${it.key.lowercase()}=${it.value}" }
                )
            }
        }.orEmpty()
        return buildString {
            append(content)
            if (headerSignature.isNotEmpty()) {
                append('?')
                append(headerSignature)
            }
            if (hintSignature.isNotEmpty()) {
                append('#')
                append(hintSignature)
            }
        }
    }

    /** Composite dedup identity: provider instance + content/headers/hints signature. */
    fun identity(stream: StreamLink): String =
        "${providerKeyOf(stream)}|${canonicalKey(stream)}"

    /** LazyColumn/Compose key for picker rows. */
    fun rowKey(stream: StreamLink): String = streamUid(stream)

    /**
     * Non-destructive dedup: collapses only exact duplicates within the same provider instance
     * (keeping the richer one); streams from different providers are always kept.
     */
    fun dedup(streams: Iterable<StreamLink>): List<StreamLink> {
        val byKey = LinkedHashMap<String, StreamLink>()
        streams.forEach { stream ->
            val key = identity(stream)
            val existing = byKey[key]
            if (existing == null || score(stream) > score(existing)) {
                byKey[key] = stream
            }
        }
        return byKey.values.toList()
    }

    /** Deterministic default ordering; the picker's user-selected sort applies afterwards. */
    fun sort(streams: List<StreamLink>, sort: StreamSort = StreamSort.BEST_QUALITY): List<StreamLink> =
        StreamQualityParser.sort(streams, sort)

    /** Ordered provider chips (by deterministic stream order) with per-provider stream counts. */
    fun groupProviders(streams: List<StreamLink>): List<ProviderChip> {
        val sorted = sort(streams)
        return sorted
            .groupBy { providerKeyOf(it) }
            .map { (key, list) ->
                val first = list.first()
                ProviderChip(
                    key = key,
                    label = first.providerName.ifBlank { key.ifBlank { "Addon" } },
                    count = list.size,
                )
            }
    }

    /**
     * Pure provider filter used by the picker chips. `null` = "All providers" and never drops
     * any stream; a specific key returns only that provider's streams. Switching chips never
     * mutates or loses the underlying stream list.
     */
    fun filterByProvider(streams: List<StreamLink>, providerKey: String?): List<StreamLink> =
        if (providerKey.isNullOrBlank()) streams
        else streams.filter { providerKeyOf(it) == providerKey }

    /** Immutable source provenance attached to every stream before merging. */
    fun withProvenance(stream: StreamLink, provider: SourceProvider): StreamLink =
        stream.copy(
            providerId = provider.id,
            providerName = provider.name,
            providerPriority = provider.priority,
            transportUrl = provider.transportUrl,
        )

    /**
     * Queries [providers] concurrently (one coroutine per provider, each bounded by
     * [perAddonTimeoutMs]), partitions the raw results per provider instance id, then returns
     * the non-destructively deduplicated, deterministically sorted stream list plus per-request
     * diagnostics.
     *
     * @param fetch called once per provider; exceptions other than cancellation are converted
     *   into per-provider errors instead of failing the whole batch.
     * @param onAddonResult invoked (from a background thread) as each provider finishes, for
     *   per-provider counters/diagnostics.
     * @param onPublish invoked after each provider finishes with the merged snapshot so the UI
     *   can stream results in; guarded by [isCurrentRequest].
     * @param isCurrentRequest request-token guard: once this returns false, the fetch stops
     *   publishing so a newer selection is never overwritten by stale responses.
     */
    suspend fun fetchAll(
        providers: List<SourceProvider>,
        type: String,
        id: String,
        perAddonTimeoutMs: Long,
        fetch: suspend (SourceProvider, String, String) -> List<StreamLink>,
        onAddonResult: (AddonFetchResult) -> Unit = {},
        onPublish: (List<StreamLink>) -> Unit = {},
        isCurrentRequest: () -> Boolean = { true },
    ): FetchOutcome {
        if (providers.isEmpty()) {
            return FetchOutcome(emptyList(), FetchDiagnostics(providersQueried = 0))
        }
        val partitions = LinkedHashMap<String, LinkedHashMap<String, StreamLink>>()
        val responded = AtomicInteger()
        val empty = AtomicInteger()
        val timedOut = AtomicInteger()
        val failed = AtomicInteger()
        val rawTotal = AtomicInteger()
        coroutineScope {
            providers.forEach { provider ->
                launch {
                    var didTimeOut = false
                    var error: String? = null
                    val raw = try {
                        val result = withTimeoutOrNull(perAddonTimeoutMs) {
                            try {
                                fetch(provider, type, id)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = e.message
                                Timber.w(
                                    e,
                                    "Stream addon failed addon=%s id=%s type=%s mediaId=%s reason=%s",
                                    provider.name, provider.id, type, id, e.message,
                                )
                                emptyList()
                            }
                        }
                        if (result == null) {
                            didTimeOut = true
                            Timber.w(
                                "Stream addon timeout addon=%s id=%s type=%s mediaId=%s timeoutMs=%d",
                                provider.name, provider.id, type, id, perAddonTimeoutMs,
                            )
                            emptyList()
                        } else {
                            result
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = e.message
                        Timber.w(
                            e,
                            "Stream addon failed addon=%s id=%s type=%s mediaId=%s reason=%s",
                            provider.name, provider.id, type, id, e.message,
                        )
                        emptyList()
                    }
                    if (!isCurrentRequest()) return@launch
                    val kept: Int
                    val snapshot: List<StreamLink>
                    synchronized(partitions) {
                        val providerPartition = partitions.getOrPut(provider.id.ifBlank { provider.name }) {
                            LinkedHashMap()
                        }
                        raw.forEach { stream ->
                            val key = identity(stream)
                            val existing = providerPartition[key]
                            if (existing == null || score(stream) > score(existing)) {
                                providerPartition[key] = stream
                            }
                        }
                        kept = raw.size
                        rawTotal.addAndGet(raw.size)
                        snapshot = sort(partitions.values.flatMap { it.values })
                    }
                    when {
                        didTimeOut -> timedOut.incrementAndGet()
                        error != null -> failed.incrementAndGet()
                        raw.isEmpty() -> empty.incrementAndGet()
                        else -> responded.incrementAndGet()
                    }
                    if (isCurrentRequest()) {
                        onAddonResult(
                            AddonFetchResult(
                                addonId = provider.id,
                                addonName = provider.name,
                                raw = raw.size,
                                kept = kept,
                                timedOut = didTimeOut,
                                error = error,
                            )
                        )
                        onPublish(snapshot)
                    }
                }
            }
        }
        val merged = sort(partitions.values.flatMap { it.values })
        val diagnostics = FetchDiagnostics(
            providersQueried = providers.size,
            responded = responded.get(),
            empty = empty.get(),
            timedOut = timedOut.get(),
            failed = failed.get(),
            rawTotal = rawTotal.get(),
            dedupTotal = merged.size,
        )
        return FetchOutcome(streams = merged, diagnostics = diagnostics)
    }

    /** Richer streams win within one provider when the same content appears twice. */
    private fun score(stream: StreamLink): Int =
        (if (!stream.url.isNullOrBlank()) 2 else 0) +
            (if (!stream.infoHash.isNullOrBlank()) 1 else 0) +
            (if (stream.subtitles.isNotEmpty()) 1 else 0) +
            (if ((stream.seeders ?: 0) > 0) 1 else 0) +
            (if (!stream.quality.isNullOrBlank()) 1 else 0)
}
