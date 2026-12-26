package com.everythingmedia.app.source

import com.everythingmedia.app.domain.model.StreamLink
import com.everythingmedia.app.domain.model.StreamQualityParser
import com.everythingmedia.app.domain.model.StreamSort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/**
 * Central stream aggregation policy for multi-addon playback:
 *
 * - Every installed addon is queried independently in parallel with its own timeout; one slow,
 *   empty, or failing addon can never cancel or clear another addon's results.
 * - Streams are deduplicated by a composite identity (`addonId + canonicalStreamKey`) so two
 *   addons returning the same URL (with different headers/proxy/Debrid routes) both survive.
 * - Snapshot publishing is guarded by a caller-supplied request token so stale responses from
 *   an earlier episode/media selection never overwrite the active picker.
 */
object StreamResolution {

    /** Per-addon fetch outcome used for diagnostics and per-addon counters. */
    data class AddonFetchResult(
        val addonId: String,
        val addonName: String,
        val raw: Int,
        val kept: Int,
        val timedOut: Boolean,
        val error: String? = null,
    )

    /**
     * Content identity of a stream *within one addon*. Prefers the infoHash, then the URL, then
     * the id/name. The URL is never the sole key when a hash exists, and identical URLs from
     * different addons are never collapsed (see [identity]).
     */
    fun canonicalKey(stream: StreamLink): String {
        val hash = stream.infoHash?.takeIf { it.isNotBlank() }
        if (hash != null) return "hash:$hash"
        val url = stream.url?.takeIf { it.isNotBlank() }
        if (url != null) return "url:$url"
        val fallback = stream.id.takeIf { it.isNotBlank() } ?: stream.name
        return "id:$fallback"
    }

    /** Composite dedup identity: addon + content key. */
    fun identity(stream: StreamLink): String =
        "${stream.providerId.ifBlank { stream.providerName }}|${canonicalKey(stream)}"

    /** LazyColumn/Compose key for picker rows (falls back to the full content identity). */
    fun rowKey(stream: StreamLink): String =
        stream.id.takeIf { it.isNotBlank() } ?: identity(stream)

    /**
     * Merges streams so each addon's variants stay visible. Duplicates from the *same* addon
     * are collapsed, keeping the richer one; duplicates across addons are kept as separate
     * selectable sources.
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

    /** Immutable source provenance attached to every stream before merging. */
    fun withProvenance(stream: StreamLink, provider: SourceProvider): StreamLink =
        stream.copy(
            providerId = provider.id,
            providerName = provider.name,
            providerPriority = provider.priority,
            transportUrl = provider.transportUrl,
        )

    /**
     * Queries [providers] concurrently (one coroutine per addon, each bounded by
     * [perAddonTimeoutMs]) and returns the deduplicated, deterministically sorted stream list.
     *
     * @param fetch called once per provider; exceptions other than cancellation are converted
     *   into per-addon errors instead of failing the whole batch.
     * @param onAddonResult invoked (from a background thread) as each addon finishes, for
     *   per-addon counters/diagnostics.
     * @param onPublish invoked after each addon finishes with the merged snapshot so the UI can
     *   stream results in; guarded by [isCurrentRequest].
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
    ): List<StreamLink> {
        if (providers.isEmpty()) return emptyList()
        val collected = LinkedHashMap<String, StreamLink>()
        coroutineScope {
            providers.forEach { provider ->
                launch {
                    var timedOut = false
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
                            timedOut = true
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
                    val (kept, snapshot) = synchronized(collected) {
                        raw.forEach { stream ->
                            val key = identity(stream)
                            val existing = collected[key]
                            if (existing == null || score(stream) > score(existing)) {
                                collected[key] = stream
                            }
                        }
                        raw.size to sort(collected.values.toList())
                    }
                    if (isCurrentRequest()) {
                        onAddonResult(
                            AddonFetchResult(
                                addonId = provider.id,
                                addonName = provider.name,
                                raw = raw.size,
                                kept = kept,
                                timedOut = timedOut,
                                error = error,
                            )
                        )
                        onPublish(snapshot)
                    }
                }
            }
        }
        return sort(collected.values.toList())
    }

    /** Richer streams win within one addon when the same content appears twice. */
    private fun score(stream: StreamLink): Int =
        (if (!stream.url.isNullOrBlank()) 2 else 0) +
            (if (!stream.infoHash.isNullOrBlank()) 1 else 0) +
            (if (stream.subtitles.isNotEmpty()) 1 else 0) +
            (if ((stream.seeders ?: 0) > 0) 1 else 0) +
            (if (!stream.quality.isNullOrBlank()) 1 else 0)
}
