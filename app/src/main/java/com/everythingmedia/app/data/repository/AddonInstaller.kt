package com.everythingmedia.app.data.repository

import com.everythingmedia.app.data.local.db.AddonDao
import com.everythingmedia.app.data.local.db.AddonEntity
import com.everythingmedia.app.domain.model.AddonStatus
import com.everythingmedia.app.domain.model.MediaTypeNormalizer
import com.everythingmedia.app.domain.model.StremioManifest
import com.everythingmedia.app.source.stremio.StremioCatalogMapper
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class ManifestFetchResult(
    val manifest: StremioManifest?,
    val httpStatus: Int = 0,
    val contentEncoding: String? = null,
    val errorMessage: String? = null,
)

fun interface ManifestFetcher {
    suspend fun fetch(manifestUrl: String): ManifestFetchResult
}

data class AddonInstallResult(
    val addon: AddonEntity?,
    val manifest: StremioManifest? = null,
    val errorMessage: String? = null,
    val alreadyInstalled: Boolean = false,
) {
    val isSuccess: Boolean get() = errorMessage == null && manifest != null
}

object AddonUrls {
    fun normalize(rawUrl: String): Pair<String, String> {
        var clean = rawUrl.trim()
        if (clean.isEmpty()) throw IllegalArgumentException("Addon URL is empty")
        val parsed = clean.toHttpUrlOrNull() ?: throw IllegalArgumentException("Addon URL must be http(s)")
        if (parsed.host.isBlank()) throw IllegalArgumentException("Invalid addon URL")
        // Split path from query before any surgery: config URLs (e.g. Torrentio's
        // `?debridoptions=...`) keep their query on both the manifest URL and the derived base,
        // so two configs of the same addon stay distinct installs instead of silently merging
        // into one row (or producing a malformed URL).
        // Trim trailing slashes from the *path* only; `/manifest.json/` is the same manifest
        // URL as `/manifest.json` (and v1.1.7 normalized both to the same base).
        val normalizedPath = parsed.encodedPath.trimEnd('/')
        val manifestSuffix = "manifest.json"
        val basePath = when {
            normalizedPath.equals("manifest.json", ignoreCase = true) -> ""
            normalizedPath.equals("/$manifestSuffix", ignoreCase = true) -> ""
            normalizedPath.endsWith("/$manifestSuffix", ignoreCase = true) ->
                normalizedPath.substring(0, normalizedPath.length - "/$manifestSuffix".length)
            normalizedPath.endsWith(manifestSuffix, ignoreCase = true) ->
                normalizedPath.substring(0, normalizedPath.length - manifestSuffix.length)
            else -> normalizedPath
        }.trimEnd('/')
        val canonicalBaseUrl = parsed.newBuilder()
            .encodedPath(basePath.ifBlank { "/" })
            .fragment(null)
            .build()
            .toString()
        val canonicalBase = if (basePath.isBlank()) {
            val queryIndex = canonicalBaseUrl.indexOf('?')
            if (queryIndex >= 0) {
                canonicalBaseUrl.substring(0, queryIndex).trimEnd('/') + canonicalBaseUrl.substring(queryIndex)
            } else {
                canonicalBaseUrl.trimEnd('/')
            }
        } else {
            canonicalBaseUrl.trimEnd('/')
        }
        val canonicalManifest = parsed.newBuilder()
            .encodedPath(if (basePath.isBlank()) "/manifest.json" else "$basePath/manifest.json")
            .fragment(null)
            .build()
            .toString()
        return canonicalManifest to canonicalBase
    }

    fun baseOrNull(rawUrl: String): String? = try {
        normalize(rawUrl).second
    } catch (_: Exception) {
        null
    }
}

object AddonManifestInfo {
    fun isAdult(manifest: StremioManifest): Boolean =
        StremioCatalogMapper.isManifestAdult(manifest)

    fun isCatalogAdult(
        catalog: com.everythingmedia.app.domain.model.StremioCatalog,
        addonIsAdult: Boolean = false,
    ): Boolean = StremioCatalogMapper.isCatalogAdult(
        catalog = catalog,
        manifestAdult = addonIsAdult ||
            catalog.behaviorHints?.adult == true ||
            MediaTypeNormalizer.isAdultType(catalog.type),
    )

    fun statusFor(manifest: StremioManifest): AddonStatus {
        val resources = manifest.resources.map { it.name }.distinct()
        val count = manifest.catalogs.size
        val label = when {
            count > 0 -> "Connected \u00b7 $count catalogs"
            resources.contains("stream") -> "Stream provider only"
            else -> "Connected"
        }
        return AddonStatus(
            label = label,
            catalogCount = count,
            hasStreams = resources.contains("stream"),
            hasMeta = resources.contains("meta"),
        )
    }
}

/**
 * Shared install path for custom manifest URLs and curated presets. Validation, deduplication,
 * manifest persistence and error messages stay identical for both entry points.
 */
class AddonInstaller(
    private val addonDao: AddonDao,
    private val json: Json,
    private val fetcher: ManifestFetcher,
) {
    suspend fun install(rawUrl: String, adultOverride: Boolean = false): AddonInstallResult {
        val normalized = try {
            AddonUrls.normalize(rawUrl)
        } catch (e: Exception) {
            return AddonInstallResult(addon = null, errorMessage = e.message ?: "Invalid addon URL")
        }
        val (manifestUrl, baseUrl) = normalized
        val existing = addonDao.getById(baseUrl)
        val fetched = fetcher.fetch(manifestUrl)
        val manifest = fetched.manifest
        if (manifest != null) {
            val entity = AddonEntity(
                id = baseUrl,
                name = manifest.name.ifBlank { existing?.name?.ifBlank { "Addon" } ?: "Addon" },
                manifestUrl = manifestUrl,
                baseUrl = baseUrl,
                version = manifest.version,
                isEnabled = true,
                isAdult = adultOverride || AddonManifestInfo.isAdult(manifest),
                priority = existing?.priority ?: 0,
                type = existing?.type ?: "stremio",
                installedAt = existing?.installedAt ?: System.currentTimeMillis(),
                manifestJson = json.encodeToString(manifest),
            )
            addonDao.insert(entity)
            return AddonInstallResult(
                addon = entity,
                manifest = manifest,
                alreadyInstalled = existing != null,
            )
        }

        val message = fetched.errorMessage ?: "Could not load addon manifest"
        if (existing != null) {
            return AddonInstallResult(
                addon = existing,
                errorMessage = message,
                alreadyInstalled = true,
            )
        }
        val failedEntity = AddonEntity(
            id = baseUrl,
            name = baseUrl.toHttpUrlOrNull()?.host ?: "Addon",
            manifestUrl = manifestUrl,
            baseUrl = baseUrl,
            isEnabled = false,
            isAdult = adultOverride,
            priority = 0,
        )
        addonDao.insert(failedEntity)
        return AddonInstallResult(addon = failedEntity, errorMessage = message)
    }
}
