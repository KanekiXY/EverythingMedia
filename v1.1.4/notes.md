## EverythingMedia V1.1.4

### Adult & NSFW content
- Adult addons, catalogs, Home rows and search results now work end-to-end. The NSFW preference defaults to enabled and remains user-toggleable in Settings.
- Adult filtering is presentation-only when disabled; adult items are no longer silently dropped or deleted from cached catalogs.
- Full addon manifests (`types`, `catalogs`, `idPrefixes`, `behaviorHints.adult`) are persisted so cached Stremio providers keep their metadata.

### Home catalog management
- Added **Settings → Home Catalogs → Manage Catalogs**, grouped by addon with per-catalog toggles, type/adult badges, and **Reset to all**.
- Catalog visibility is persisted per `${addonId}:${type}:${catalogId}`; newly installed catalogs default to visible. Home filtering is reactive and preserves addon/catalog order.

### Anime / Series cross-type matching
- Normalized `tv`, `show`, `anime` aliases and genre/tag/manifest hints.
- Search/Home now match anime series under both Anime and Series (including Black Clover) unless a strict non-anime Series filter is requested.
- Deduplication merges same-source series/anime records while keeping all type hints and genres.

### Curated adult addon presets
- Added an Addons **Presets** tab with clearly labeled adult presets (TPB 4K Porn, OnlyPorn, Porn Tube), adult badges and opt-in one-tap installation.
- Shared install/validation/dedup path with custom addons; failures show a clear error and Retry, and retries preserve existing addon priority/installed time.

### Verification
- `./gradlew testDebugUnitTest --offline` — 49 tests passed.
- Signed release APK: `com.everythingmedia.app` versionCode `2`, versionName `1.1.4`.
