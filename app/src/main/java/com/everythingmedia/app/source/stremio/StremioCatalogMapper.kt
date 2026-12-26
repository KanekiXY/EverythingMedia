package com.everythingmedia.app.source.stremio

import com.everythingmedia.app.domain.model.Catalog
import com.everythingmedia.app.domain.model.CatalogExtra
import com.everythingmedia.app.domain.model.MediaTypeNormalizer
import com.everythingmedia.app.domain.model.StremioBehaviorHints
import com.everythingmedia.app.domain.model.StremioCatalog
import com.everythingmedia.app.domain.model.StremioCatalogExtra
import com.everythingmedia.app.domain.model.StremioManifest

/**
 * Converts persisted/raw Stremio manifests into domain catalogs. Preserves custom catalog types,
 * `extra` (including required search extras and options), legacy `extraSupported`/`extraRequired`
 * fields, id prefixes and adult hints.
 */
object StremioCatalogMapper {
    fun isManifestAdult(manifest: StremioManifest, addonIsAdult: Boolean = false): Boolean {
        if (addonIsAdult || manifest.behaviorHints?.adult == true) return true
        if (MediaTypeNormalizer.hasAdultHint(manifest.id) ||
            MediaTypeNormalizer.hasAdultHint(manifest.name)
        ) return true
        if (manifest.types.any { MediaTypeNormalizer.isAdultType(it) }) return true
        return manifest.catalogs.any { catalog -> isCatalogAdult(catalog, manifestAdult = false) }
    }

    fun isCatalogAdult(catalog: StremioCatalog, manifestAdult: Boolean): Boolean =
        manifestAdult ||
            catalog.behaviorHints?.adult == true ||
            MediaTypeNormalizer.isAdultType(catalog.type) ||
            MediaTypeNormalizer.hasAdultHint(catalog.id) ||
            MediaTypeNormalizer.hasAdultHint(catalog.name)

    fun toCatalogs(
        manifest: StremioManifest,
        addonId: String,
        addonIsAdult: Boolean = false,
    ): List<Catalog> {
        val manifestAdult = isManifestAdult(manifest, addonIsAdult)
        return manifest.catalogs.map { catalog ->
            val declared = catalog.extra.map { it.name.trim().lowercase() }.toSet()
            val legacyExtras = (catalog.extraSupported + catalog.extraRequired)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
                .filterNot { it.lowercase() in declared }
                .map { extraName ->
                    StremioCatalogExtra(
                        name = extraName,
                        isRequired = catalog.extraRequired.any {
                            it.equals(extraName, ignoreCase = true)
                        },
                    )
                }
            val extras = (catalog.extra + legacyExtras)
                .distinctBy { it.name.trim().lowercase() }
                .map { extra ->
                    CatalogExtra(
                        name = extra.name.trim(),
                        isRequired = extra.isRequired ||
                            catalog.extraRequired.any {
                                it.equals(extra.name.trim(), ignoreCase = true)
                            },
                        options = extra.options.orEmpty(),
                    )
                }
            Catalog(
                id = catalog.id,
                name = catalog.name?.takeIf { it.isNotBlank() } ?: catalog.id,
                type = catalog.type,
                extra = extras,
                addonId = addonId,
                genres = catalog.genres,
                isAdult = isCatalogAdult(catalog, manifestAdult),
            )
        }
    }
}
