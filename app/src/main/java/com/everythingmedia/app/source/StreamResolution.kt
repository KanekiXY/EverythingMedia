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
 * - Results are partitioned per provider instance, never keyed by addon name, host, infoHash,
 *   or media id alone, so duplicate configs of the same addon family cannot collide. When two
 *   provider instances happen to share an instance id, their partitions are disambiguated
 *   deterministically instead of merging or dropping either one.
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
        /** Per-addon outcome in the queried order, for the picker's diagnostics breakdown. */
        val details: List<AddonFetchResult> = emptyList(),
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
        stream.providerId.ifBlank { stream.providerName.ifBlank { "addon" } }

    /**
     * Unambiguous signature of a provider set. Length-prefixes each id so no concatenation of
     * ids can ever collide with a single id containing the join delimiter (addon URLs routinely
     * contain commas in their query strings). `["a,b"]` and `["a", "b"]` produce different
     * signatures, so cache keys and generations built from it can never mix provider sets.
     */
    fun setSignature(ids: Iterable<String>): String {
        val sorted = ids.filter { it.isNotBlank() }.sorted()
        if (sorted.isEmpty()) return "0"
        return sorted.joinToString(separator = "|") { "${it.length}:$it" }
    }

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

    /** Ordered provider chips (by addon priority, then label) with per-provider stream counts. */
    fun groupProviders(streams: List<StreamLink>): List<ProviderChip> {
        val sorted = sort(streams)
        val grouped = LinkedHashMap<String, MutableList<StreamLink>>()
        sorted.forEach { stream ->
            grouped.getOrPut(providerKeyOf(stream)) { mutableListOf() }.add(stream)
        }
        val chips = grouped.map { (key, list) ->
            val first = list.first()
            ProviderChip(
                key = key,
                label = first.providerName.ifBlank { key.ifBlank { "Addon" } },
                count = list.size,
            )
        }.sortedWith(
            compareBy<ProviderChip> { chip ->
                grouped.getValue(chip.key).first().providerPriority
            }.thenBy { it.label.lowercase() }.thenBy { it.key },
        )
        // Two configs of the same addon family share a display name (e.g. two "Torrentio TB"
        // instances); disambiguate their chips with the transport host so every responding
        // provider stays individually identifiable and selectable.
        val labelCounts = chips.groupingBy { it.label }.eachCount()
        return chips.map { chip ->
            if ((labelCounts[chip.label] ?: 0) > 1) {
                val host = grouped.getValue(chip.key).first().transportUrl
                    .substringAfter("://", missingDelimiterValue = "")
                    .substringBefore('/')
                    .takeIf { it.isNotBlank() }
                chip.copy(label = chip.label + (host?.let { " \u00b7 $it" } ?: " \u00b7 ${chip.key}"))
            } else {
                chip
            }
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
     * [perAddonTimeoutMs]), partitions the raw results per provider instance, then returns
     * the non-destructively deduplicated, deterministically sorted stream list plus per-request
     * diagnostics.
     *
     * Partitioning is keyed by the provider *instance*, not by name/host/hash/media id. When two
     * distinct provider instances share the same instance id (defensive: the installer normally
     * guarantees unique URL-based ids), their partitions are deterministically disambiguated and
     * their stream ids re-stamped, so neither instance is dropped or merged into the other.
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
        // Deterministic, collision-proof partition keys computed synchronously before any
        // coroutine runs: identical provider objects share one partition; distinct instances
        // that happen to share an id get `#2`, `#3`, ... suffixes in queried order.
        val baseIdOf = HashMap<SourceProvider, String>()
        val partitionKeyOf = HashMap<SourceProvider, String>()
        val idCounts = HashMap<String, Int>()
        providers.forEach { provider ->
            val base = provider.id.ifBlank { provider.name.ifBlank { "addon" } }
            baseIdOf[provider] = base
            val count = (idCounts[base] ?: 0) + 1
            idCounts[base] = count
            partitionKeyOf.putIfAbsent(provider, if (count == 1) base else "$base#$count")
        }
        val queryIndex = HashMap<SourceProvider, Int>()
        providers.forEachIndexed { index, provider -> queryIndex.putIfAbsent(provider, index) }
        val partitions = LinkedHashMap<String, LinkedHashMap<String, StreamLink>>()
        val responded = AtomicInteger()
        val empty = AtomicInteger()
        val timedOut = AtomicInteger()
        val failed = AtomicInteger()
        val rawTotal = AtomicInteger()
        val detailSlots = arrayOfNulls<AddonFetchResult>(providers.size)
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
                    val partitionKey = partitionKeyOf.getValue(provider)
                    // Distinct instances sharing one id get their stream ids re-stamped with the
                    // partition suffix so row keys and selection UIDs stay unique even then.
                    val colliding = idCounts.getValue(baseIdOf.getValue(provider)) > 1
                    val disambiguator = partitionKey.substringAfter('#', missingDelimiterValue = "")
                    val kept: Int
                    val snapshot: List<StreamLink>
                    synchronized(partitions) {
                        val providerPartition = partitions.getOrPut(partitionKey) { LinkedHashMap() }
                        raw.forEach { stream ->
                            val stamped = if (colliding && disambiguator.isNotEmpty()) {
                                stream.copy(
                                    id = (stream.id.ifBlank { canonicalKey(stream) }) + "#$disambiguator"
                                )
                            } else {
                                stream
                            }
                            val key = identity(stamped)
                            val existing = providerPartition[key]
                            if (existing == null || score(stamped) > score(existing)) {
                                providerPartition[key] = stamped
                            }
                        }
                        kept = providerPartition.size
                        rawTotal.addAndGet(raw.size)
                        snapshot = sort(partitions.values.flatMap { it.values })
                    }
                    when {
                        didTimeOut -> timedOut.incrementAndGet()
                        error != null -> failed.incrementAndGet()
                        raw.isEmpty() -> empty.incrementAndGet()
                        else -> responded.incrementAndGet()
                    }
                    val addonResult = AddonFetchResult(
                        addonId = provider.id.ifBlank { provider.name },
                        addonName = provider.name,
                        raw = raw.size,
                        kept = kept,
                        timedOut = didTimeOut,
                        error = error,
                    )
                    queryIndex[provider]?.let { slot ->
                        synchronized(detailSlots) { detailSlots[slot] = addonResult }
                    }
                    if (isCurrentRequest()) {
                        onAddonResult(addonResult)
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
            details = detailSlots.filterNotNull(),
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
