package com.everythingmedia.app.domain.model

import androidx.compose.runtime.Immutable

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.serializer
import java.util.Locale

enum class MediaType { MOVIE, SERIES, ANIME, ADULT, TV, OTHER }

enum class SourceType { DIRECT, TORRENT, DEBRID }

@Immutable
@Serializable
data class MediaItem(
    val id: String,
    val type: MediaType,
    val name: String,
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val year: Int? = null,
    val runtime: String? = null,
    val genres: List<String> = emptyList(),
    /** All classifications this title matches (e.g. a series that is also anime). */
    val types: Set<MediaType> = setOf(type),
    /** True when the addon/catalog/item declares adult/NSFW content. */
    val isAdult: Boolean = false,
    val rating: Double? = null,
    val imdbId: String? = null,
    val providerId: String = "",
    val providerName: String = "",
    /**
     * Exact type declared by the source/catalog (e.g. `Porn`, `xxx`, `movie`). Never collapse
     * this to a UI enum when talking to Stremio endpoints.
     */
    val rawType: String = "",
) {
    val allTypes: Set<MediaType>
        get() = buildSet {
            addAll(types)
            add(type)
            if (isAdult || MediaTypeNormalizer.isAdultType(rawType)) add(MediaType.ADULT)
        }

    val isAdultContent: Boolean
        get() = isAdult || type == MediaType.ADULT || MediaType.ADULT in allTypes ||
            MediaTypeNormalizer.isAdultType(rawType)

    /** Exact addon-facing type used for detail/meta/stream requests. */
    val requestType: String
        get() = rawType.trim().ifBlank { type.name.lowercase(Locale.ROOT) }
}

@Immutable
data class MediaMeta(
    val id: String,
    val type: MediaType,
    val name: String,
    val poster: String? = null,
    val background: String? = null,
    val description: String? = null,
    val year: Int? = null,
    val runtime: String? = null,
    val genres: List<String> = emptyList(),
    val rating: Double? = null,
    val videos: List<Episode> = emptyList(),
    val cast: List<String> = emptyList(),
    val director: List<String> = emptyList(),
    val rawType: String = "",
    val isAdult: Boolean = false,
) {
    val isAdultContent: Boolean
        get() = isAdult || type == MediaType.ADULT ||
            MediaTypeNormalizer.isAdultType(rawType)

    /** Exact addon-facing type used for detail/meta/stream requests. */
    val requestType: String
        get() = rawType.trim().ifBlank { type.name.lowercase(Locale.ROOT) }
}

@Immutable
data class Episode(
    val id: String,
    val title: String,
    val season: Int? = null,
    val episode: Int? = null,
    val overview: String? = null,
    val thumbnail: String? = null,
    val released: String? = null,
    val runtime: String? = null,
    /** Optional intro/outro markers in milliseconds supplied by the metadata source. */
    val introStartMs: Long? = null,
    val introEndMs: Long? = null,
    val outroStartMs: Long? = null,
)

@Immutable
data class StreamLink(
    val id: String = "",
    val name: String = "",
    val title: String? = null,
    val url: String? = null,
    val infoHash: String? = null,
    val fileIdx: Int? = null,
    val behaviorHints: BehaviorHints? = null,
    val quality: String? = null,
    val codec: String? = null,
    val audio: String? = null,
    val source: String? = null,
    val language: String? = null,
    val sizeBytes: Long? = null,
    val seeders: Int? = null,
    val providerId: String = "",
    val providerName: String = "",
    /** Addon priority at fetch time; used for deterministic cross-addon ordering. */
    val providerPriority: Int = 0,
    /** Transport URL of the addon that returned this stream (manifest/debrid endpoint). */
    val transportUrl: String = "",
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<Subtitle> = emptyList(),
    val sourceType: SourceType = SourceType.DIRECT,
)

data class BehaviorHints(
    val notWebReady: Boolean = false,
    val bingeGroup: String? = null,
    val proxyHeaders: Map<String, String>? = null,
)

data class Subtitle(
    val id: String = "",
    val lang: String = "",
    val url: String = "",
    val label: String? = null,
)

data class Catalog(
    val id: String,
    val name: String,
    val type: String,
    val extra: List<CatalogExtra> = emptyList(),
    val addonId: String = "",
    val genres: List<String> = emptyList(),
    val isAdult: Boolean = false,
)

data class CatalogExtra(
    val name: String,
    val isRequired: Boolean = false,
    val options: List<String> = emptyList(),
)

data class AddonStatus(
    val label: String,
    val catalogCount: Int = 0,
    val hasStreams: Boolean = false,
    val hasMeta: Boolean = false,
    val error: String? = null,
)

@Immutable
data class CatalogRow(
    val title: String,
    val items: List<MediaItem>,
    val providerName: String = "",
    val catalog: Catalog? = null,
)

@Serializable
data class CachedCatalogRow(
    val addonId: String,
    val catalogId: String,
    val type: String,
    val title: String,
    val providerName: String = "",
    val catalogName: String = "",
    val catalogGenres: List<String> = emptyList(),
    val catalogIsAdult: Boolean = false,
    val items: List<MediaItem> = emptyList(),
    val updatedAt: Long = System.currentTimeMillis(),
)

// Stremio manifest
@Serializable
data class StremioManifest(
    val id: String = "",
    val version: String = "",
    val name: String = "",
    val description: String? = null,
    val logo: String? = null,
    val background: String? = null,
    val resources: List<StremioResource> = emptyList(),
    val types: List<String> = emptyList(),
    val catalogs: List<StremioCatalog> = emptyList(),
    val idPrefixes: List<String> = emptyList(),
    val behaviorHints: StremioBehaviorHints? = null,
)

@Serializable
data class StremioResourceSurrogate(
    val name: String = "",
    val types: List<String> = emptyList(),
    val idPrefixes: List<String>? = null,
)

@Serializable(with = StremioResourceSerializer::class)
data class StremioResource(
    val name: String = "",
    val types: List<String> = emptyList(),
    val idPrefixes: List<String>? = null,
)

object StremioResourceSerializer : KSerializer<StremioResource> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("StremioResource", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: StremioResource) {
        encoder.encodeSerializableValue(
            StremioResourceSurrogate.serializer(),
            StremioResourceSurrogate(value.name, value.types, value.idPrefixes),
        )
    }

    override fun deserialize(decoder: Decoder): StremioResource {
        val jsonDecoder = decoder as? JsonDecoder
            ?: return StremioResource(name = decoder.decodeString())
        val element = jsonDecoder.decodeJsonElement()
        return when (element) {
            is JsonPrimitive -> StremioResource(name = element.contentOrNull.orEmpty())
            is JsonObject -> {
                val surrogate = jsonDecoder.json.decodeFromJsonElement(
                    StremioResourceSurrogate.serializer(),
                    element,
                )
                StremioResource(
                    name = surrogate.name,
                    types = surrogate.types,
                    idPrefixes = surrogate.idPrefixes,
                )
            }
            else -> StremioResource(name = "")
        }
    }
}

@Serializable
data class StremioCatalog(
    val type: String = "movie",
    val id: String = "",
    val name: String? = null,
    val genres: List<String> = emptyList(),
    val extra: List<StremioCatalogExtra> = emptyList(),
    val extraSupported: List<String> = emptyList(),
    val extraRequired: List<String> = emptyList(),
    val behaviorHints: StremioBehaviorHints? = null,
)

@Serializable
data class StremioCatalogExtra(
    val name: String = "",
    val isRequired: Boolean = false,
    val options: List<String>? = null,
)

@Serializable
data class StremioBehaviorHints(
    val adult: Boolean = false,
    val p2p: Boolean = false,
    val configurable: Boolean = false,
    val configurationRequired: Boolean = false,
)

@Serializable
data class StremioMetaResponse(
    val meta: StremioMeta? = null,
)

@Serializable
data class StremioMeta(
    val id: String? = null,
    val type: String? = null,
    val name: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val year: String? = null,
    val releaseInfo: String? = null,
    val released: String? = null,
    val runtime: String? = null,
    val genres: List<String>? = null,
    val imdbRating: String? = null,
    val videos: List<StremioVideo>? = null,
    val cast: List<String>? = null,
    val director: List<String>? = null,
    val behaviorHints: StremioBehaviorHints? = null,
)

@Serializable
data class StremioVideo(
    val id: String? = null,
    val title: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val overview: String? = null,
    val thumbnail: String? = null,
    val released: String? = null,
    val runtime: String? = null,
    val introStartMs: Long? = null,
    val introEndMs: Long? = null,
    val outroStartMs: Long? = null,
)

@Serializable
data class StremioStreamResponse(
    val streams: List<StremioStream> = emptyList(),
)

@Serializable
data class StremioStream(
    val name: String? = null,
    val title: String? = null,
    val description: String? = null,
    val url: String? = null,
    val infoHash: String? = null,
    val fileIdx: Int? = null,
    val behaviorHints: StremioBehaviorHints2? = null,
    val subtitles: List<StremioSubtitle>? = null,
)

@Serializable
data class StremioBehaviorHints2(
    val notWebReady: Boolean = false,
    val bingeGroup: String? = null,
    val proxyHeaders: StremioProxyHeaders? = null,
)

/**
 * Stremio's proxyHeaders is normally `{ "request": { "Referer": "..." } }`.
 * Some older addons send a flat header map directly; the custom serializer accepts both shapes
 * so parsing one unconventional stream does not discard the entire stream list.
 */
@Serializable(with = StremioProxyHeadersSerializer::class)
data class StremioProxyHeaders(
    val request: Map<String, String> = emptyMap(),
    val response: Map<String, String>? = null,
)

@Serializable
data class StremioProxyHeadersSurrogate(
    val request: Map<String, String> = emptyMap(),
    val response: Map<String, String>? = null,
)

object StremioProxyHeadersSerializer : KSerializer<StremioProxyHeaders> {
    override val descriptor = kotlinx.serialization.descriptors.buildClassSerialDescriptor("StremioProxyHeaders")

    override fun serialize(encoder: Encoder, value: StremioProxyHeaders) {
        encoder.encodeSerializableValue(
            StremioProxyHeadersSurrogate.serializer(),
            StremioProxyHeadersSurrogate(value.request, value.response),
        )
    }

    override fun deserialize(decoder: Decoder): StremioProxyHeaders {
        val jsonDecoder = decoder as? JsonDecoder
            ?: throw SerializationException("StremioProxyHeaders requires JSON")
        val element = jsonDecoder.decodeJsonElement()
        if (element !is JsonObject) return StremioProxyHeaders()

        fun asStringMap(obj: JsonObject?): Map<String, String> {
            if (obj == null) return emptyMap()
            return obj.mapNotNull { (key, value) ->
                val primitive = value as? JsonPrimitive ?: return@mapNotNull null
                val content = primitive.contentOrNull ?: return@mapNotNull null
                key to content
            }.toMap()
        }

        val nestedRequest = element["request"]
        return if (nestedRequest is JsonObject) {
            StremioProxyHeaders(
                request = asStringMap(nestedRequest),
                response = asStringMap(element["response"] as? JsonObject).takeIf { it.isNotEmpty() },
            )
        } else {
            // Legacy flat map shape (headers directly on proxyHeaders).
            StremioProxyHeaders(request = asStringMap(element))
        }
    }
}

@Serializable
data class StremioSubtitle(
    val id: String? = null,
    val lang: String? = null,
    val url: String? = null,
)

@Serializable
data class StremioCatalogResponse(
    val metas: List<StremioMetaItem> = emptyList(),
)

@Serializable
data class StremioMetaItem(
    val id: String? = null,
    val type: String? = null,
    val name: String? = null,
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val year: String? = null,
    val releaseInfo: String? = null,
    val released: String? = null,
    val imdbRating: String? = null,
    val genres: List<String>? = null,
    val tags: List<String>? = null,
    val behaviorHints: StremioBehaviorHints? = null,
)

@Serializable
data class StremioSubtitleResponse(
    val subtitles: List<StremioSubtitle> = emptyList(),
)

// CloudStream repo
@Serializable
data class CloudStreamRepo(
    val name: String = "",
    val description: String? = null,
    val manifestVersion: Int? = null,
    val pluginLists: List<String> = emptyList(),
    val iconUrl: String? = null,
)

@Serializable
data class CloudStreamPluginList(
    val name: String? = null,
    val description: String? = null,
    val plugins: List<CloudStreamPluginMeta> = emptyList(),
)

@Serializable
data class CloudStreamPluginMeta(
    val name: String = "",
    val internalName: String? = null,
    val author: String? = null,
    val description: String? = null,
    val version: Int? = null,
    val apiVersion: Int? = null,
    val iconUrl: String? = null,
    val url: String? = null,
    val repositoryUrl: String? = null,
    val language: String? = null,
    val status: Int? = null,
    val adult: Boolean = false,
    val tvTypes: List<String> = emptyList(),
    val requiresResources: Boolean = false,
)
