package com.everythingmedia.app.source.stremio

import com.everythingmedia.app.domain.model.Catalog
import java.net.URLEncoder

/**
 * Builds Stremio addon URLs with the exact endpoint shape addons expect:
 * `/catalog/{type}/{catalogId}/{key=value&...}.json`, `/meta/{type}/{id}.json`,
 * `/stream/{type}/{id}.json`, `/subtitles/{type}/{id}.json`.
 *
 * Path segments are percent-encoded with `%20` for spaces; colons stay literal because Stremio
 * ids (`tt123:1:2`, `jstrm:...`, `porndb:...`) and URLs (`https:%2F%2F...`) rely on it.
 */
object StremioUrlBuilder {
    fun catalogUrl(
        baseUrl: String,
        catalog: Catalog,
        extras: Map<String, String> = emptyMap(),
    ): String = catalogUrl(baseUrl, catalog.type, catalog.id, extras)

    fun catalogUrl(
        baseUrl: String,
        type: String,
        catalogId: String,
        extras: Map<String, String> = emptyMap(),
    ): String {
        val base = baseUrl.trimEnd('/')
        val extraPath = if (extras.isEmpty()) {
            ""
        } else {
            "/" + extras.toSortedMap().entries.joinToString("&") { (key, value) ->
                "${encodePathSegment(key)}=${encodePathSegment(value)}"
            }
        }
        return "$base/catalog/${encodePathSegment(type)}/${encodePathSegment(catalogId)}$extraPath.json"
    }

    fun metaUrl(baseUrl: String, type: String, id: String): String =
        "${baseUrl.trimEnd('/')}/meta/${encodePathSegment(type)}/${encodePathSegment(id)}.json"

    fun streamUrl(baseUrl: String, type: String, id: String): String =
        "${baseUrl.trimEnd('/')}/stream/${encodePathSegment(type)}/${encodePathSegment(id)}.json"

    fun subtitlesUrl(baseUrl: String, type: String, id: String): String =
        "${baseUrl.trimEnd('/')}/subtitles/${encodePathSegment(type)}/${encodePathSegment(id)}.json"

    fun encodePathSegment(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name())
            .replace("+", "%20")
            // Colons are valid path/query characters and are ubiquitous in Stremio ids.
            .replace("%3A", ":")
}
