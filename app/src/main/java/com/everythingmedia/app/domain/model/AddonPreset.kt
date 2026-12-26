package com.everythingmedia.app.domain.model

import androidx.compose.runtime.Immutable

@Immutable
data class AddonPresetCatalog(
    val id: String,
    val name: String,
    val type: String,
    val isAdult: Boolean = false,
)

/**
 * Curated, user-selectable addon preset. Presets are never installed automatically; the user
 * explicitly taps install/enable in the Addon Manager.
 */
@Immutable
data class AddonPreset(
    val id: String,
    val name: String,
    val description: String,
    val transportUrl: String,
    val isAdult: Boolean = false,
    val supportedTypes: List<String> = emptyList(),
    val catalogs: List<AddonPresetCatalog> = emptyList(),
)

object AddonPresets {
    /** Curated adult/XXX manifest presets, clearly labelled and opt-in in the Presets UI. */
    val adult: List<AddonPreset> = listOf(
        AddonPreset(
            id = "com.stremio.tpbporn",
            name = "TPB 4K Porn",
            description = "4K, HD and VR adult torrents with debrid support and curated catalogs.",
            transportUrl = "https://tpb-adult-addon.click/manifest.json",
            isAdult = true,
            supportedTypes = listOf("Porn"),
            catalogs = listOf(
                AddonPresetCatalog("search", "Search", "Porn", isAdult = true),
                AddonPresetCatalog("xxx_recent", "XXX 4K - Recent", "Porn", isAdult = true),
                AddonPresetCatalog("xxx_top", "XXX 4K - Top", "Porn", isAdult = true),
                AddonPresetCatalog("curated_recent", "Curated 4K - Recent", "Porn", isAdult = true),
                AddonPresetCatalog("curated_top", "Curated 4K - Top", "Porn", isAdult = true),
                AddonPresetCatalog("stashdb_cat", "theStashDB", "Porn", isAdult = true),
                AddonPresetCatalog("tpdb_cat", "TPDB", "Porn", isAdult = true),
                AddonPresetCatalog("xxx_tag", "XXX - Tag", "Porn", isAdult = true),
            ),
        ),
        AddonPreset(
            id = "org.masterchief.onlyporn",
            name = "OnlyPorn",
            description = "Adult catalog and streams from Eporner, Xhamster, Porntrex, SpankBang and MissAV.",
            transportUrl = "https://07b88951aaab-jaxxx-v2.baby-beamup.club/manifest.json",
            isAdult = true,
            supportedTypes = listOf("movie"),
            catalogs = listOf(
                AddonPresetCatalog("eporner", "OnlyPorn: Eporner", "movie", isAdult = true),
                AddonPresetCatalog("xhamster.hd+", "OnlyPorn: Xhamster (HD+)", "movie", isAdult = true),
                AddonPresetCatalog("xhamster.4k", "OnlyPorn: Xhamster (4K)", "movie", isAdult = true),
                AddonPresetCatalog("porntrex.top-rated", "OnlyPorn: Porntrex (Top Rated)", "movie", isAdult = true),
                AddonPresetCatalog("spankbang", "OnlyPorn: SpankBang", "movie", isAdult = true),
                AddonPresetCatalog("missav", "OnlyPorn: MissAV", "movie", isAdult = true),
            ),
        ),
        AddonPreset(
            id = "pw.ers.porntube",
            name = "Porn Tube",
            description = "Premium adult torrents in 4K and VR with debrid and Usenet support.",
            transportUrl = "https://ptube.ers.pw/manifest.json",
            isAdult = true,
            supportedTypes = listOf("movie"),
            catalogs = listOf(
                AddonPresetCatalog("tpdb_catalog", "PornTube New", "movie", isAdult = true),
            ),
        ),
    )

    val all: List<AddonPreset> = adult
}
