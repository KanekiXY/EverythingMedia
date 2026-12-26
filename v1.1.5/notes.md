# EverythingMedia v1.1.5 — Adult/NSFW pipeline fix

Adult/XXX addons (TPB 4K Porn, OnlyPorn, PornTube, custom addons) now install, search, and
play back reliably end to end.

## Fixed root causes
1. **Search never routed to adult catalogs.** Search only hit movie/series/anime catalogs and
   never parsed the `search` extra from manifests. Now every catalog declaring a `search` extra
   (required or optional) is queried with the exact Stremio URL shape
   (`/catalog/{type}/{catalogId}/search={query}.json`), with required extras filled
   (`skip=0`, first declared option). Legacy `extraSupported`/`extraRequired` are mapped too.
2. **Custom types/ids dropped or rewritten.** `Porn`/`xxx`/`nsfw` catalog types and custom id
   prefixes (`jstrm:`, `porndb:`, `https://…`) are preserved through manifest parsing, catalog
   mapping, search, dedup, detail, streams, downloads, and playback. Items without
   `imdb_id`/`tt` ids are no longer discarded. URL-style ids keep percent-encoded slashes
   (`https:%2F%2F…`) and literal colons.
3. **Inconsistent adult gating.** One persistent `adultContentEnabled` preference now gates
   Search results, Home catalogs, Continue Watching, Library, Watchlist, and Downloads — and
   toggling updates every screen immediately (no restart). An NSFW chip on Search and the
   existing Settings switch control it.
4. **Hardcoded `movie`/`series` handoff.** Detail/meta/stream/episode lookups now use the exact
   stored catalog type and id, prefer the addon that returned the catalog row, then addons whose
   id-prefix rules match the custom id.
5. **Silent failures.** Addon install, manifest fetch/parse, catalog/search/meta/stream/subtitle
   requests, provider lookups, and cache decode/persist now log addon name, URL, HTTP status,
   skipped addons/catalogs with reasons, and raw vs post-filter result counts (Timber).
6. **Missing metadata blocked playback.** Missing posters/descriptions/subtitles degrade
   gracefully, and a stream-only detail screen now opens when an addon implements `/stream`
   but not `/meta`.

## Data & storage
- Room schema v7 migration adds `rawType`/`isAdult` to library, watchlist, watch progress, and
  downloads (existing rows are preserved).
- `PlayerPayload` gains `rawType`/`isAdult` (backward compatible); downloads, watch progress,
  and episode/quality handoffs propagate them.

## Tests
- 12 new unit tests (61 total): adult manifest parsing (custom types, idPrefixes,
  `behaviorHints.adult`), exact search URLs/encoding and required extras, adult aggregation/
  dedup/filtering with `adultContentEnabled` on/off, provider access gating, and detail/stream
  lookup preserving exact custom type and id (MockWebServer).

## Sample verification
1. Install the TPB 4K Porn preset (or paste its manifest URL) in Addons.
2. Search for `test` and confirm TPB results appear (logcat shows
   `Search request addon=TPB 4K Porn … /catalog/Porn/xxx_tag/search=test.json`).
3. Open a result → streams load → playback works; Add to Library/Watchlist works; downloads
   keep adult metadata.
4. Toggle the NSFW switch in Settings (or the Search NSFW chip) off and on — results and Home
   rows update immediately.
