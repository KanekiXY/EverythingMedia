package com.everythingmedia.app.source.stremio

import com.everythingmedia.app.BuildConfig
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
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import javax.inject.Inject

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
) : SourceProvider {

    @Volatile
    private var manifest: StremioManifest? = null
    private val manifestMutex = Mutex()

    private suspend fun loadManifest(): StremioManifest {
        manifest?.let { return it }
        return manifestMutex.withLock {
            manifest?.let { return@withLock it }
            val url = manifestUrl.ifBlank { throw IOException("Missing manifest URL") }
            val resp = client.get(url) {
                header("User-Agent", USER_AGENT)
            }
            if (!resp.status.isSuccess()) {
                throw IOException("Manifest HTTP ${resp.status.value}")
            }
            val body = stripBom(resp.body<String>())
            val parsed = json.decodeFromString<StremioManifest>(body)
            manifest = parsed
            parsed
        }
    }

    private fun baseUrl(): String {
        if (baseUrlStored.isNotBlank()) return baseUrlStored.trimEnd('/')
        val stripped = manifestUrl.trimEnd('/').removeSuffix("/manifest.json").removeSuffix("manifest.json").trimEnd('/')
        return stripped.ifBlank { manifestUrl.substringBefore("/manifest.json").trimEnd('/') }
    }

    override suspend fun supportsResource(name: String, type: String?): Boolean {
        return try {
            val m = loadManifest()
            m.resources.any { r ->
                r.name.equals(name, ignoreCase = true) &&
                    (type == null || r.types.isEmpty() || r.types.any { it.equals(type, ignoreCase = true) })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun getCatalogs(): List<Catalog> {
        val m = loadManifest()
        return m.catalogs.map { c ->
            val declared = c.extra.map { it.name.lowercase() }.toSet()
            val legacyExtras = (c.extraSupported + c.extraRequired)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
                .filterNot { it.lowercase() in declared }
                .map { extraName ->
                    StremioCatalogExtra(
                        name = extraName,
                        isRequired = c.extraRequired.any { it.equals(extraName, ignoreCase = true) },
                    )
                }
            val extras = c.extra + legacyExtras
            Catalog(
                id = c.id,
                name = c.name?.takeIf { it.isNotBlank() } ?: c.id,
                type = c.type,
                extra = extras.distinctBy { it.name.lowercase() }.map {
                    CatalogExtra(it.name, it.isRequired, it.options ?: emptyList())
                },
                addonId = id,
            )
        }
    }

    override suspend fun getCatalogItems(catalog: Catalog, extras: Map<String, String>): List<MediaItem> {
        val parsed = requestCatalog(catalog, extras)
        return parsed.metas.mapNotNull { it.toMediaItem(id, name, catalog.type) }
    }

    private fun buildCatalogUrl(catalog: Catalog, extras: Map<String, String>): String {
        val base = baseUrl()
        val extraPath = if (extras.isEmpty()) {
            ""
        } else {
            "/" + extras.toSortedMap().entries.joinToString("&") { (key, value) ->
                "${encodePathSegment(key)}=${encodePathSegment(value)}"
            }
        }
        return "$base/catalog/${encodePathSegment(catalog.type)}/${encodePathSegment(catalog.id)}$extraPath.json"
    }

    private fun encodePathSegment(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name())
            .replace("+", "%20")
            // Colons are valid path/query characters and are ubiquitous in Stremio ids ("tt123:1:2").
            .replace("%3A", ":")

    private suspend fun requestCatalog(catalog: Catalog, extras: Map<String, String>): StremioCatalogResponse {
        val url = buildCatalogUrl(catalog, extras)
        val resp = try {
            client.get(url) {
                header("User-Agent", USER_AGENT)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (BuildConfig.DEBUG) {
                Timber.d("Catalog addon=%s catalog=%s HTTP 0 url=%s metas=0", id, catalog.id, url)
            }
            throw e
        }
        val status = resp.status.value
        if (!resp.status.isSuccess()) {
            if (BuildConfig.DEBUG) {
                Timber.d("Catalog addon=%s catalog=%s HTTP %d url=%s metas=0", id, catalog.id, status, url)
            }
            throw IOException("Catalog HTTP $status")
        }
        val body = try {
            stripBom(resp.body<String>())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (BuildConfig.DEBUG) {
                Timber.d("Catalog addon=%s catalog=%s HTTP %d url=%s metas=0", id, catalog.id, status, url)
            }
            throw e
        }
        val parsed = try {
            json.decodeFromString<StremioCatalogResponse>(body)
        } catch (e: Exception) {
            if (BuildConfig.DEBUG) {
                Timber.d("Catalog addon=%s catalog=%s HTTP %d url=%s metas=0 (parse error)", id, catalog.id, status, url)
            }
            throw e
        }
        if (BuildConfig.DEBUG) {
            Timber.d("Catalog addon=%s catalog=%s HTTP %d url=%s metas=%d", id, catalog.id, status, url, parsed.metas.size)
        }
        return parsed
    }

    override suspend fun getMeta(type: String, id: String): MediaMeta? {
        val url = "${baseUrl()}/meta/${encodePathSegment(type)}/${encodePathSegment(id)}.json"
        return try {
            val resp = client.get(url) {
                header("User-Agent", USER_AGENT)
            }
            if (!resp.status.isSuccess()) return null
            val parsed = json.decodeFromString<StremioMetaResponse>(stripBom(resp.body<String>()))
            parsed.meta?.toMediaMeta()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun getStreams(type: String, id: String): List<StreamLink> {
        val url = "${baseUrl()}/stream/${encodePathSegment(type)}/${encodePathSegment(id)}.json"
        return try {
            val resp = client.get(url) {
                header("User-Agent", USER_AGENT)
            }
            if (!resp.status.isSuccess()) return emptyList()
            val parsed = json.decodeFromString<StremioStreamResponse>(stripBom(resp.body<String>()))
            parsed.streams.mapIndexed { index, stream -> stream.toStreamLink(index, id, name) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun getSubtitles(type: String, id: String, videoId: String?): List<Subtitle> {
        val pathId = videoId ?: id
        val url = "${baseUrl()}/subtitles/${encodePathSegment(type)}/${encodePathSegment(pathId)}.json"
        return try {
            val resp = client.get(url) {
                header("User-Agent", USER_AGENT)
            }
            if (!resp.status.isSuccess()) return emptyList()
            val parsed = json.decodeFromString<StremioSubtitleResponse>(stripBom(resp.body<String>()))
            parsed.subtitles.mapNotNull { s ->
                val subUrl = s.url ?: return@mapNotNull null
                Subtitle(id = s.id ?: "", lang = s.lang ?: "", url = subUrl, label = s.lang)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    override suspend fun search(query: String, type: String?): List<MediaItem> {
        // Stremio search is via any catalog that declares a "search" extra.
        val catalogs = try {
            getCatalogs()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (BuildConfig.DEBUG) {
                Timber.d(e, "Search addon=%s manifest/catalogs failed", id)
            }
            return emptyList()
        }
        val searchable = catalogs.filter { catalog ->
            catalogMatchesType(catalog.type, type) &&
                catalog.extra.any { it.name.equals("search", ignoreCase = true) }
        }
        if (BuildConfig.DEBUG && searchable.isEmpty()) {
            Timber.d("Search addon=%s no catalog with search extra for type=%s", id, type)
        }
        if (searchable.isEmpty()) return emptyList()
        // Search every matching catalog concurrently instead of waiting for each request in turn.
        return coroutineScope {
            searchable.map { catalog ->
                async {
                    val extras = mapOf("search" to query)
                    try {
                        getCatalogItems(catalog, extras)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (BuildConfig.DEBUG) {
                            Timber.d(e, "Search addon=%s catalog=%s url=%s failed", id, catalog.id, buildCatalogUrl(catalog, extras))
                        }
                        emptyList()
                    }
                }
            }.awaitAll().flatten()
        }
    }

    private fun catalogMatchesType(catalogType: String, requestedType: String?): Boolean {
        if (requestedType.isNullOrBlank()) return true
        val catalog = catalogType.lowercase()
        val requested = requestedType.lowercase()
        if (catalog == requested) return true
        return requested in ADULT_TYPE_ALIASES && catalog in ADULT_TYPE_ALIASES
    }

    override suspend fun healthCheck(): Boolean {
        return try {
            loadManifest()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private fun StremioMetaItem.toMediaItem(
        providerId: String,
        providerName: String,
        fallbackType: String? = null,
    ): MediaItem? {
        val itemId = id?.takeIf { it.isNotBlank() } ?: return null
        val itemName = name?.takeIf { it.isNotBlank() } ?: return null
        val mediaType = stremioTypeToMediaType(type ?: fallbackType)
        return MediaItem(
            id = itemId,
            type = mediaType,
            name = itemName,
            poster = poster,
            background = background,
            logo = logo,
            description = description,
            year = parseYear(year, releaseInfo, released),
            rating = imdbRating?.toDoubleOrNull(),
            providerId = providerId,
            providerName = providerName,
        )
    }

    private fun StremioMeta.toMediaMeta(): MediaMeta? {
        val metaId = id?.takeIf { it.isNotBlank() } ?: return null
        val metaName = name?.takeIf { it.isNotBlank() } ?: return null
        val mediaType = stremioTypeToMediaType(type)
        return MediaMeta(
            id = metaId,
            type = mediaType,
            name = metaName,
            poster = poster,
            background = background,
            description = description,
            year = parseYear(year, releaseInfo, released),
            runtime = runtime,
            genres = genres ?: emptyList(),
            rating = imdbRating?.toDoubleOrNull(),
            videos = videos?.mapNotNull { v ->
                val vid = v.id?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val vtitle = v.title?.takeIf { it.isNotBlank() } ?: "Episode"
                val parsedSeasonEpisode = parseSeasonEpisode(vid)
                Episode(
                    id = vid,
                    title = vtitle,
                    season = v.season ?: parsedSeasonEpisode?.first,
                    episode = v.episode ?: parsedSeasonEpisode?.second,
                    overview = v.overview,
                    thumbnail = v.thumbnail,
                    released = v.released,
                    runtime = v.runtime,
                    introStartMs = v.introStartMs,
                    introEndMs = v.introEndMs,
                    outroStartMs = v.outroStartMs,
                )
            } ?: emptyList(),
            cast = cast ?: emptyList(),
            director = director ?: emptyList(),
        )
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

    private fun parseYear(vararg candidates: String?): Int? {
        candidates.forEach { raw ->
            val match = raw?.let { YEAR_REGEX.find(it) } ?: return@forEach
            return match.value.toIntOrNull()
        }
        return null
    }

    private fun parseSeasonEpisode(videoId: String): Pair<Int, Int>? {
        val match = SEASON_EPISODE_REGEX.find(videoId) ?: return null
        val season = match.groupValues[1].toIntOrNull() ?: return null
        val episode = match.groupValues[2].toIntOrNull() ?: return null
        return season to episode
    }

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

    private fun stremioTypeToMediaType(type: String?): MediaType = when (type?.lowercase()) {
        "movie" -> MediaType.MOVIE
        "series" -> MediaType.SERIES
        "anime" -> MediaType.ANIME
        "adult", "xxx", "nsfw", "porn" -> MediaType.ADULT
        "tv", "channel" -> MediaType.TV
        else -> MediaType.OTHER
    }

    private data class LanguagePattern(val code: String, val regexes: List<Regex>)

    companion object {
        private const val USER_AGENT = "EverythingMedia/1.0 (Android)"
        private val ADULT_TYPE_ALIASES = setOf("adult", "xxx", "nsfw", "porn")

        private val YEAR_REGEX = Regex("(?:19|20)\\d{2}")
        private val SEASON_EPISODE_REGEX = Regex(":(\\d+):(\\d+)$")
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

        fun fromAddon(addon: com.everythingmedia.app.data.local.db.AddonEntity, client: HttpClient, json: Json): StremioSourceProvider =
            StremioSourceProvider(
                id = addon.id,
                name = addon.name,
                manifestUrl = addon.manifestUrl,
                baseUrlStored = addon.baseUrl,
                priority = addon.priority,
                isEnabled = addon.isEnabled,
                isAdult = addon.isAdult,
                client = client,
                json = json,
            )
    }
}
