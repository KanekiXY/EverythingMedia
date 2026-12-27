package com.everythingmedia.app.source.stremio

import com.everythingmedia.app.domain.model.*
import com.everythingmedia.app.source.SourceProvider
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.IOException
import java.util.Locale

class StremioSourceProvider(
    override val id: String,
    override val name: String,
    private val manifestUrl: String,
    private val baseUrlStored: String = "",
    override val priority: Int = 0,
    override val isEnabled: Boolean = true,
    override val isAdult: Boolean = false,
    private val client: HttpClient,
    private val json: Json,
    private val cachedManifestJson: String = "",
    /** Per-catalog bound inside search, kept below the outer per-provider search timeout. */
    private val searchCatalogTimeoutMs: Long = SEARCH_CATALOG_TIMEOUT_MS,
) : SourceProvider {

    /** Transport URL attached to returned streams for provenance/diagnostics. */
    override val transportUrl: String get() = manifestUrl

    @Volatile
    private var manifest: StremioManifest? = null
    private val manifestMutex = Mutex()

    private suspend fun loadManifest(): StremioManifest {
        manifest?.let { return it }
        return manifestMutex.withLock {
            manifest?.let { return@withLock it }
            if (cachedManifestJson.isNotBlank()) {
                try {
                    return@withLock json.decodeFromString<StremioManifest>(cachedManifestJson).also {
                        manifest = it
                        Timber.d(
                            "Manifest cache addon=%s id=%s types=%s catalogs=%d idPrefixes=%s adult=%s",
                            name, this.id, it.types, it.catalogs.size, it.idPrefixes,
                            StremioCatalogMapper.isManifestAdult(it, isAdult),
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(
                        e,
                        "Manifest cache parse failed addon=%s id=%s; refreshing network url=%s",
                        name, this.id, manifestUrl,
                    )
                }
            }
            val url = manifestUrl.ifBlank {
                Timber.w("Manifest missing URL addon=%s id=%s", name, this.id)
                throw IOException("Missing manifest URL")
            }
            val resp = try {
                client.get(url) {
                    header("User-Agent", USER_AGENT)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Manifest network failed addon=%s id=%s url=%s status=0", name, this.id, url)
                throw e
            }
            if (!resp.status.isSuccess()) {
                Timber.w(
                    "Manifest HTTP failed addon=%s id=%s URL=%s HTTP=%d",
                    name, this.id, url, resp.status.value,
                )
                throw IOException("Manifest HTTP ${resp.status.value}")
            }
            val body = try {
                stripBom(resp.body<String>())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Manifest body read failed addon=%s id=%s URL=%s HTTP=%d", name, this.id, url, resp.status.value)
                throw e
            }
            val parsed = try {
                json.decodeFromString<StremioManifest>(body)
            } catch (e: Exception) {
                Timber.w(e, "Manifest JSON parse failed addon=%s id=%s URL=%s HTTP=%d", name, this.id, url, resp.status.value)
                throw e
            }
            manifest = parsed
            Timber.d(
                "Manifest loaded addon=%s id=%s URL=%s HTTP=%d types=%s catalogs=%d idPrefixes=%s adult=%s",
                name, this.id, url, resp.status.value, parsed.types, parsed.catalogs.size,
                parsed.idPrefixes, StremioCatalogMapper.isManifestAdult(parsed, isAdult),
            )
            parsed
        }
    }

    private fun baseUrl(): String {
        if (baseUrlStored.isNotBlank()) return baseUrlStored.trimEnd('/')
        val withoutFragment = manifestUrl.substringBefore('#')
        val queryIndex = withoutFragment.indexOf('?')
        val manifestPath = if (queryIndex >= 0) withoutFragment.substring(0, queryIndex) else withoutFragment
        val query = if (queryIndex >= 0) withoutFragment.substring(queryIndex) else ""
        val stripped = manifestPath.trimEnd('/')
            .removeSuffix("/manifest.json")
            .removeSuffix("manifest.json")
            .trimEnd('/')
        val basePath = stripped.ifBlank {
            manifestPath.substringBefore("/manifest.json").trimEnd('/')
        }
        return (basePath + query).trimEnd('/')
    }

    override suspend fun supportsResource(name: String, type: String?): Boolean {
        return try {
            val m = loadManifest()
            val supported = m.resources.any { r ->
                r.name.equals(name, ignoreCase = true) &&
                    (type == null || r.types.isEmpty() || MediaTypeNormalizer.resourceTypesMatch(r.types, type))
            }
            if (!supported) {
                Timber.d(
                    "Resource skipped addon=%s id=%s resource=%s type=%s reason=not-declared",
                    this.name, this.id, name, type,
                )
            }
            supported
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(
                e,
                "Resource check failed addon=%s id=%s resource=%s type=%s reason=%s",
                this.name, this.id, name, type, e.message,
            )
            false
        }
    }

    override suspend fun supportsId(type: String, id: String, resource: String?): Boolean {
        return try {
            val m = loadManifest()
            val resourceEntry = resource?.let { requested ->
                m.resources.firstOrNull { resourceInfo ->
                    resourceInfo.name.equals(requested, ignoreCase = true) &&
                        (resourceInfo.types.isEmpty() ||
                            MediaTypeNormalizer.resourceTypesMatch(resourceInfo.types, type))
                }
            }
            val resourcePrefixes = resourceEntry?.idPrefixes?.takeIf { it.isNotEmpty() }
            val prefixes = resourcePrefixes ?: m.idPrefixes
            val matched = StremioIdPrefixMatcher.matches(id, prefixes)
            if (!matched) {
                Timber.d(
                    "IdPrefix skipped addon=%s id=%s type=%s resource=%s prefixes=%s mediaId=%s",
                    name, this.id, type, resource, prefixes, id,
                )
            }
            matched
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(
                e,
                "IdPrefix check failed addon=%s id=%s type=%s resource=%s reason=%s",
                name, this.id, type, resource, e.message,
            )
            // Do not hide a provider solely because its manifest could not be checked.
            true
        }
    }

    override suspend fun getCatalogs(): List<Catalog> {
        val m = loadManifest()
        val catalogs = StremioCatalogMapper.toCatalogs(m, addonId = id, addonIsAdult = isAdult)
        Timber.d(
            "Catalogs addon=%s id=%s count=%d adult=%d types=%s catalogs=%s",
            name, this.id, catalogs.size, catalogs.count { it.isAdult }, m.types,
            catalogs.joinToString(",") { "${it.type}/${it.id}" },
        )
        return catalogs
    }

    override suspend fun getCatalogItems(catalog: Catalog, extras: Map<String, String>): List<MediaItem> {
        val parsed = requestCatalog(catalog, extras)
        val mapped = parsed.metas.mapNotNull { StremioMediaMapper.toMediaItem(it, id, name, catalog) }
        val dropped = parsed.metas.size - mapped.size
        Timber.d(
            "CatalogItems addon=%s id=%s catalog=%s type=%s extras=%s raw=%d mapped=%d dropped=%d adult=%d",
            name, this.id, catalog.id, catalog.type, extras, parsed.metas.size, mapped.size, dropped,
            mapped.count { it.isAdultContent },
        )
        return mapped
    }

    internal fun buildCatalogUrl(catalog: Catalog, extras: Map<String, String>): String =
        StremioUrlBuilder.catalogUrl(baseUrl(), catalog, extras)

    private suspend fun requestCatalog(catalog: Catalog, extras: Map<String, String>): StremioCatalogResponse {
        val url = buildCatalogUrl(catalog, extras)
        val resp = try {
            client.get(url) {
                header("User-Agent", USER_AGENT)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(
                e,
                "Catalog request failed addon=%s id=%s catalog=%s type=%s HTTP=0 url=%s metas=0 reason=%s",
                name, this.id, catalog.id, catalog.type, url, e.message,
            )
            throw e
        }
        val status = resp.status.value
        if (!resp.status.isSuccess()) {
            Timber.w(
                "Catalog HTTP failed addon=%s id=%s catalog=%s type=%s HTTP=%d url=%s metas=0",
                name, this.id, catalog.id, catalog.type, status, url,
            )
            throw IOException("Catalog HTTP $status")
        }
        val body = try {
            stripBom(resp.body<String>())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(
                e,
                "Catalog body read failed addon=%s id=%s catalog=%s type=%s HTTP=%d url=%s metas=0",
                name, this.id, catalog.id, catalog.type, status, url,
            )
            throw e
        }
        val parsed = try {
            json.decodeFromString<StremioCatalogResponse>(body)
        } catch (e: Exception) {
            Timber.w(
                e,
                "Catalog JSON parse failed addon=%s id=%s catalog=%s type=%s HTTP=%d url=%s metas=0",
                name, this.id, catalog.id, catalog.type, status, url,
            )
            throw e
        }
        Timber.d(
            "Catalog HTTP addon=%s id=%s catalog=%s type=%s HTTP=%d url=%s metas=%d",
            name, this.id, catalog.id, catalog.type, status, url, parsed.metas.size,
        )
        return parsed
    }

    override suspend fun getMeta(type: String, id: String): MediaMeta? {
        val url = StremioUrlBuilder.metaUrl(baseUrl(), type, id)
        return try {
            val resp = client.get(url) {
                header("User-Agent", USER_AGENT)
            }
            val status = resp.status.value
            if (!resp.status.isSuccess()) {
                Timber.d(
                    "Meta HTTP addon=%s id=%s type=%s mediaId=%s HTTP=%d url=%s",
                    name, this.id, type, id, status, url,
                )
                return null
            }
            val parsed = json.decodeFromString<StremioMetaResponse>(stripBom(resp.body<String>()))
            val mapped = parsed.meta?.let {
                StremioMediaMapper.toMediaMeta(it, requestedType = type, requestedId = id)
            }?.let { meta ->
                meta.copy(
                    // The requested type is the exact catalog/addon type used for this
                    // successful lookup; preserve it for subsequent stream/episode requests.
                    rawType = type.ifBlank { meta.rawType },
                    isAdult = meta.isAdult || isAdult || MediaTypeNormalizer.isAdultType(type),
                )
            }
            Timber.d(
                "Meta addon=%s id=%s type=%s mediaId=%s HTTP=%d url=%s found=%s rawType=%s",
                name, this.id, type, id, status, url, mapped != null, mapped?.rawType,
            )
            mapped
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(
                e,
                "Meta failed addon=%s id=%s type=%s mediaId=%s HTTP=0 url=%s reason=%s",
                name, this.id, type, id, url, e.message,
            )
            null
        }
    }

    override suspend fun getStreams(type: String, id: String): List<StreamLink> {
        val url = StremioUrlBuilder.streamUrl(baseUrl(), type, id)
        return try {
            val resp = client.get(url) {
                header("User-Agent", USER_AGENT)
            }
            val status = resp.status.value
            if (!resp.status.isSuccess()) {
                Timber.d(
                    "Streams HTTP addon=%s id=%s type=%s mediaId=%s HTTP=%d url=%s streams=0",
                    name, this.id, type, id, status, url,
                )
                return emptyList()
            }
            val parsed = json.decodeFromString<StremioStreamResponse>(stripBom(resp.body<String>()))
            val streams = parsed.streams.mapIndexed { index, stream ->
                stream.toStreamLink(index, this.id, name)
            }
            Timber.d(
                "Streams addon=%s id=%s type=%s mediaId=%s HTTP=%d url=%s streams=%d",
                name, this.id, type, id, status, url, streams.size,
            )
            streams
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(
                e,
                "Streams failed addon=%s id=%s type=%s mediaId=%s HTTP=0 url=%s reason=%s",
                name, this.id, type, id, url, e.message,
            )
            emptyList()
        }
    }

    override suspend fun getSubtitles(type: String, id: String, videoId: String?): List<Subtitle> {
        val pathId = videoId ?: id
        val url = StremioUrlBuilder.subtitlesUrl(baseUrl(), type, pathId)
        return try {
            val resp = client.get(url) {
                header("User-Agent", USER_AGENT)
            }
            val status = resp.status.value
            if (!resp.status.isSuccess()) {
                Timber.d(
                    "Subtitles HTTP addon=%s id=%s type=%s pathId=%s HTTP=%d url=%s subtitles=0",
                    name, this.id, type, pathId, status, url,
                )
                return emptyList()
            }
            val parsed = json.decodeFromString<StremioSubtitleResponse>(stripBom(resp.body<String>()))
            val subtitles = parsed.subtitles.mapNotNull { s ->
                val subUrl = s.url?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                Subtitle(
                    id = s.id ?: "",
                    lang = s.lang?.takeIf { it.isNotBlank() } ?: "und",
                    url = subUrl,
                    label = s.lang?.takeIf { it.isNotBlank() },
                )
            }
            Timber.d(
                "Subtitles addon=%s id=%s type=%s pathId=%s HTTP=%d url=%s subtitles=%d",
                name, this.id, type, pathId, status, url, subtitles.size,
            )
            subtitles
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(
                e,
                "Subtitles failed addon=%s id=%s type=%s pathId=%s HTTP=0 url=%s reason=%s",
                name, this.id, type, pathId, url, e.message,
            )
            emptyList()
        }
    }

    override suspend fun search(query: String, type: String?): List<MediaItem> {
        // Stremio search is via any catalog that declares a "search" extra (required or optional).
        val catalogs = try {
            getCatalogs()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(
                e,
                "Search skipped addon=%s id=%s query=\"%s\" type=%s reason=manifest-or-catalog-failed (%s)",
                name, this.id, query, type, e.message,
            )
            return emptyList()
        }
        val declaredSearch = catalogs.filter { catalog ->
            catalog.extra.any { it.name.equals("search", ignoreCase = true) }
        }
        // Prefer catalogs that explicitly declare the `search` extra (required or optional).
        // Only fall back to undeclared catalogs when an older addon exposes no search extra at
        // all, and then only those whose required extras can be satisfied with defaults.
        val searchCapable = if (declaredSearch.isNotEmpty()) {
            declaredSearch
        } else {
            catalogs.filter { catalog ->
                catalog.extra.none { extra ->
                    extra.isRequired &&
                        !extra.name.equals("search", ignoreCase = true) &&
                        !extra.name.equals("skip", ignoreCase = true) &&
                        extra.options.none { it.isNotBlank() }
                }
            }
        }
        val nonSearch = catalogs - searchCapable.toSet()
        if (nonSearch.isNotEmpty()) {
            Timber.d(
                "Search skipped catalogs addon=%s id=%s query=\"%s\" type=%s skipped=%s reason=no-search-extra",
                name, this.id, query, type, nonSearch.joinToString(",") { "${it.type}/${it.id}" },
            )
        }
        val typeRejected = searchCapable.filterNot { catalogMatchesType(it, type) }
        if (typeRejected.isNotEmpty()) {
            Timber.d(
                "Search skipped catalogs addon=%s id=%s query=\"%s\" type=%s skipped=%s reason=type-mismatch",
                name, this.id, query, type, typeRejected.joinToString(",") { "${it.type}/${it.id}" },
            )
        }
        val typeMatched = searchCapable.filter { catalogMatchesType(it, type) }
        if (typeMatched.isEmpty()) {
            Timber.d(
                "Search skipped addon=%s id=%s query=\"%s\" type=%s reason=no-searchable-catalog",
                name, this.id, query, type,
            )
            return emptyList()
        }
        val prepared = typeMatched.mapNotNull { catalog ->
            val extras = buildSearchExtras(catalog, query)
            if (extras == null) {
                Timber.d(
                    "Search skipped catalog addon=%s id=%s catalog=%s type=%s query=\"%s\" reason=required-extra-unsatisfied",
                    name, this.id, catalog.id, catalog.type, query,
                )
                null
            } else {
                catalog to extras
            }
        }
        if (prepared.isEmpty()) {
            Timber.d(
                "Search skipped addon=%s id=%s query=\"%s\" type=%s reason=no-satisfiable-catalog",
                name, this.id, query, type,
            )
            return emptyList()
        }
        // Search every matching catalog concurrently instead of waiting for each request in turn.
        // Each catalog is bounded individually: one slow/hung catalog must not cancel the outer
        // provider search and discard results already returned by the other adult catalogs.
        val results = coroutineScope {
            prepared.map { (catalog, extras) ->
                async {
                    val url = buildCatalogUrl(catalog, extras)
                    Timber.d(
                        "Search request addon=%s id=%s catalog=%s type=%s query=\"%s\" extraKeys=%s url=%s",
                        name, this@StremioSourceProvider.id, catalog.id, catalog.type, query,
                        extras.keys, url,
                    )
                    try {
                        withTimeoutOrNull(searchCatalogTimeoutMs) {
                            getCatalogItems(catalog, extras)
                        } ?: run {
                            Timber.w(
                                "Search catalog timeout addon=%s id=%s catalog=%s type=%s query=\"%s\" timeoutMs=%d url=%s",
                                this@StremioSourceProvider.name, this@StremioSourceProvider.id,
                                catalog.id, catalog.type, query, searchCatalogTimeoutMs, url,
                            )
                            emptyList()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.w(
                            e,
                            "Search catalog failed addon=%s id=%s catalog=%s type=%s query=\"%s\" url=%s reason=%s",
                            this@StremioSourceProvider.name, this@StremioSourceProvider.id, catalog.id, catalog.type, query, url, e.message,
                        )
                        emptyList()
                    }
                }
            }.awaitAll().flatten()
        }
        Timber.d(
            "Search done addon=%s id=%s query=\"%s\" type=%s catalogs=%d raw=%d adult=%d",
            name, this.id, query, type, prepared.size, results.size, results.count { it.isAdultContent },
        )
        return results
    }

    /**
     * Builds the Stremio path extras for a catalog search. Always sends `search=<query>` and
     * fills any other *required* extra with a deterministic default (`skip=0` or the first
     * declared option, e.g. `genre=All`). Optional extras are omitted.
     */
    internal fun buildSearchExtras(catalog: Catalog, query: String): Map<String, String>? {
        val extras = linkedMapOf("search" to query)
        catalog.extra.forEach { extra ->
            val extraName = extra.name.trim()
            if (extraName.isEmpty() || extraName.equals("search", ignoreCase = true)) return@forEach
            if (!extra.isRequired) return@forEach
            val value = when {
                extraName.equals("skip", ignoreCase = true) -> "0"
                else -> extra.options.firstOrNull { it.isNotBlank() }
            }
            if (value == null) return null
            extras[extraName] = value
        }
        return extras
    }

    private fun catalogMatchesType(catalog: Catalog, requestedType: String?): Boolean =
        MediaTypeNormalizer.catalogMatchesType(
            catalogType = catalog.type,
            requestedType = requestedType,
            catalogName = catalog.name,
            catalogId = catalog.id,
            genres = catalog.genres,
            addonId = id,
            addonName = name,
            isAdult = catalog.isAdult,
        )

    override suspend fun healthCheck(): Boolean {
        return try {
            loadManifest()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Health check failed addon=%s id=%s url=%s reason=%s", name, this.id, manifestUrl, e.message)
            false
        }
    }

    private fun StremioStream.toStreamLink(
        index: Int,
        providerId: String,
        providerName: String,
    ): StreamLink {
        val sourceType = if (!infoHash.isNullOrBlank()) SourceType.TORRENT else SourceType.DIRECT
        val hints = behaviorHints?.proxyHeaders?.request ?: emptyMap()
        val text = listOfNotNull(name, title, description).joinToString(" ")
        val streamUrl = url?.takeIf { it.isNotBlank() }
        return StreamLink(
            id = "$providerId:$index:${infoHash ?: streamUrl ?: name.orEmpty()}",
            name = name?.takeIf { it.isNotBlank() } ?: "Stream",
            title = title,
            url = streamUrl,
            infoHash = infoHash,
            fileIdx = fileIdx,
            behaviorHints = behaviorHints?.let {
                BehaviorHints(
                    notWebReady = it.notWebReady,
                    bingeGroup = it.bingeGroup,
                    proxyHeaders = hints.takeIf { map -> map.isNotEmpty() },
                )
            },
            quality = extractQuality(text),
            codec = extractCodec(text),
            audio = extractAudio(text),
            source = extractSource(text),
            language = extractLanguage(text),
            sizeBytes = extractSize(text),
            seeders = extractSeeders(text),
            providerId = providerId,
            providerName = providerName,
            providerPriority = priority,
            transportUrl = manifestUrl,
            headers = hints,
            subtitles = subtitles?.mapNotNull { s ->
                val subUrl = s.url ?: return@mapNotNull null
                Subtitle(id = s.id ?: "", lang = s.lang ?: "", url = subUrl, label = s.lang)
            } ?: emptyList(),
            sourceType = sourceType,
        )
    }

    private fun stripBom(text: String): String =
        if (text.startsWith("\uFEFF")) text.substring(1) else text

    private fun containsToken(text: String, tokens: List<String>): Boolean {
        return tokens.any { token ->
            TOKEN_REGEXES[token]?.containsMatchIn(text) == true
        }
    }

    private fun extractQuality(text: String): String? {
        return when {
            containsToken(text, QUALITY_4K) -> "4K"
            containsToken(text, QUALITY_1080P) -> "1080p"
            containsToken(text, QUALITY_720P) -> "720p"
            containsToken(text, QUALITY_480P) -> "480p"
            containsToken(text, QUALITY_360P) -> "360p"
            else -> null
        }
    }

    private fun extractCodec(text: String): String? {
        return when {
            containsToken(text, CODEC_HEVC) -> "HEVC"
            containsToken(text, CODEC_AV1) -> "AV1"
            containsToken(text, CODEC_H264) -> "x264"
            else -> null
        }
    }

    private fun extractAudio(text: String): String? {
        return when {
            containsToken(text, AUDIO_ATMOS) -> "Atmos"
            containsToken(text, AUDIO_TRUEHD) -> "TrueHD"
            containsToken(text, AUDIO_DTS) -> "DTS"
            containsToken(text, AUDIO_51) -> "5.1"
            containsToken(text, AUDIO_AAC) -> "AAC"
            else -> null
        }
    }

    private fun extractSource(text: String): String? {
        return when {
            containsToken(text, SOURCE_REMUX) -> "REMUX"
            containsToken(text, SOURCE_BLURAY) -> "BluRay"
            containsToken(text, SOURCE_WEB_DL) -> "WEB-DL"
            containsToken(text, SOURCE_WEBRIP) -> "WEBRip"
            containsToken(text, SOURCE_HDTV) -> "HDTV"
            containsToken(text, SOURCE_DVDRIP) -> "DVDRip"
            else -> null
        }
    }

    private fun extractLanguage(text: String): String? {
        val lower = text.lowercase(Locale.ROOT)
        for (pattern in LANGUAGE_PATTERNS) {
            if (pattern.regexes.any { it.containsMatchIn(lower) }) return pattern.code
        }
        return null
    }

    private fun extractSize(text: String): Long? {
        val m = SIZE_REGEX.find(text) ?: return null
        val value = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val unit = m.groupValues[2].uppercase(Locale.ROOT)
        val multiplier = when (unit) {
            "TB", "TIB" -> 1024.0 * 1024 * 1024 * 1024
            "GB", "GIB" -> 1024.0 * 1024 * 1024
            "MB", "MIB" -> 1024.0 * 1024
            "KB", "KIB" -> 1024.0
            else -> return null
        }
        return (value * multiplier).toLong().takeIf { it > 0 }
    }

    private fun extractSeeders(text: String): Int? {
        SEEDER_REGEXES.forEach { regex ->
            regex.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        }
        return null
    }

    private data class LanguagePattern(val code: String, val regexes: List<Regex>)

    companion object {
        private const val USER_AGENT = "EverythingMedia/1.0 (Android)"
        private const val SEARCH_CATALOG_TIMEOUT_MS = 4_000L
        private val SIZE_REGEX = Regex(
            "(\\d+(?:[.,]\\d+)?)\\s*(TB|TIB|GB|GIB|MB|MIB|KB|KIB)",
            RegexOption.IGNORE_CASE,
        )
        private val SEEDER_REGEXES = listOf(
            Regex("[👤👥🌱]\\s*(\\d+)"),
            Regex("(\\d+)\\s*(?:seeders?|seeds?|seed)\\b", RegexOption.IGNORE_CASE),
            Regex("\\bS:(\\d+)", RegexOption.IGNORE_CASE),
        )

        private val QUALITY_4K = listOf("2160p", "4k", "uhd")
        private val QUALITY_1080P = listOf("1080p", "fhd")
        private val QUALITY_720P = listOf("720p", "hd")
        private val QUALITY_480P = listOf("480p")
        private val QUALITY_360P = listOf("360p", "sd")
        private val CODEC_HEVC = listOf("hevc", "x265", "h265")
        private val CODEC_AV1 = listOf("av1")
        private val CODEC_H264 = listOf("x264", "h264", "avc")
        private val AUDIO_ATMOS = listOf("atmos")
        private val AUDIO_TRUEHD = listOf("truehd")
        private val AUDIO_DTS = listOf("dts")
        private val AUDIO_51 = listOf("dd5.1", "ddp5.1", "ac3", "5.1")
        private val AUDIO_AAC = listOf("aac")
        private val SOURCE_REMUX = listOf("remux")
        private val SOURCE_BLURAY = listOf("bluray", "blu-ray", "bdrip", "brrip")
        private val SOURCE_WEB_DL = listOf("web-dl", "webdl")
        private val SOURCE_WEBRIP = listOf("webrip")
        private val SOURCE_HDTV = listOf("hdtv")
        private val SOURCE_DVDRIP = listOf("dvdrip")

        /** Precompiled token matchers shared by every stream parsed by this addon. */
        private val TOKEN_REGEXES: Map<String, Regex> = buildMap {
            val tokens = QUALITY_4K + QUALITY_1080P + QUALITY_720P + QUALITY_480P + QUALITY_360P +
                CODEC_HEVC + CODEC_AV1 + CODEC_H264 +
                AUDIO_ATMOS + AUDIO_TRUEHD + AUDIO_DTS + AUDIO_51 + AUDIO_AAC +
                SOURCE_REMUX + SOURCE_BLURAY + SOURCE_WEB_DL + SOURCE_WEBRIP + SOURCE_HDTV + SOURCE_DVDRIP
            tokens.distinct().forEach { token ->
                put(token, Regex("(?i)(?<![a-z0-9])${Regex.escape(token)}(?![a-z0-9])"))
            }
        }

        private val LANGUAGE_PATTERNS: List<LanguagePattern> = listOf(
            "fr-sub" to listOf("vostfr"),
            "multi" to listOf("multi"),
            "it" to listOf("italian", "ita"),
            "en" to listOf("english", "eng"),
            "es" to listOf("spanish", "spa", "castellano"),
            "fr" to listOf("french", "fra"),
            "de" to listOf("german", "ger", "deu", "deutsch"),
            "pt" to listOf("portuguese", "por"),
            "ru" to listOf("russian", "rus"),
            "ja" to listOf("japanese", "jpn"),
            "ko" to listOf("korean", "kor"),
            "ar" to listOf("arabic", "ara"),
        ).map { (code, tokens) ->
            LanguagePattern(
                code = code,
                regexes = tokens.map { token ->
                    Regex("(?<![a-z])${Regex.escape(token)}(?![a-z])")
                },
            )
        }

        fun fromAddon(addon: com.everythingmedia.app.data.local.db.AddonEntity, client: HttpClient, json: Json): StremioSourceProvider {
            val manifestAdult = if (addon.manifestJson.isNotBlank()) {
                try {
                    StremioCatalogMapper.isManifestAdult(
                        json.decodeFromString<StremioManifest>(addon.manifestJson)
                    )
                } catch (e: Exception) {
                    Timber.w(
                        e,
                        "Addon manifest adult check failed addon=%s id=%s url=%s reason=%s",
                        addon.name, addon.id, addon.manifestUrl, e.message,
                    )
                    false
                }
            } else {
                false
            }
            return StremioSourceProvider(
                id = addon.id,
                name = addon.name,
                manifestUrl = addon.manifestUrl,
                baseUrlStored = addon.baseUrl,
                priority = addon.priority,
                isEnabled = addon.isEnabled,
                isAdult = addon.isAdult || manifestAdult,
                client = client,
                json = json,
                cachedManifestJson = addon.manifestJson,
            )
        }
    }
}
