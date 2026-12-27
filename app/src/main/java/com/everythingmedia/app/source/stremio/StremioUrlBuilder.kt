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
        val extraPath = if (extras.isEmpty()) {
            ""
        } else {
            "/" + extras.toSortedMap().entries.joinToString("&") { (key, value) ->
                "${encodePathSegment(key)}=${encodePathSegment(value)}"
            }
        }
        return endpointUrl(
            baseUrl,
            "/catalog/${encodePathSegment(type)}/${encodePathSegment(catalogId)}$extraPath.json",
        )
    }

    fun metaUrl(baseUrl: String, type: String, id: String): String =
        endpointUrl(baseUrl, "/meta/${encodePathSegment(type)}/${encodePathSegment(id)}.json")

    fun streamUrl(baseUrl: String, type: String, id: String): String =
        endpointUrl(baseUrl, "/stream/${encodePathSegment(type)}/${encodePathSegment(id)}.json")

    fun subtitlesUrl(baseUrl: String, type: String, id: String): String =
        endpointUrl(baseUrl, "/subtitles/${encodePathSegment(type)}/${encodePathSegment(id)}.json")

    /**
     * Stremio protocol: a query string supplied on the manifest link is preserved and appended
     * after `.json` on every resource request, while fragments are never sent. Splitting the
     * base here keeps query-config addons working instead of turning the query into part of
     * the resource path or dropping it.
     */
    private fun endpointUrl(baseUrl: String, path: String): String {
        val withoutFragment = baseUrl.substringBefore('#')
        val queryIndex = withoutFragment.indexOf('?')
        val rawPath = if (queryIndex >= 0) withoutFragment.substring(0, queryIndex) else withoutFragment
        val query = if (queryIndex >= 0) withoutFragment.substring(queryIndex) else ""
        val root = rawPath.trimEnd('/')
        return "$root$path$query"
    }

    fun encodePathSegment(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name())
            .replace("+", "%20")
            // Colons are valid path/query characters and are ubiquitous in Stremio ids.
            .replace("%3A", ":")
}
