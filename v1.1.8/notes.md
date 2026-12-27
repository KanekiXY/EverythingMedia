# EverythingMedia v1.1.8 — Zero dropped providers + isolated search results + adult workflow fixes

## Adult content workflow fixes
- Adult configure URLs / base64 paths (`+`, `/`, `=`), plain manifests, and URLs ending in
  `/manifest.json/` normalize identically to v1.1.7 (no more double `/manifest.json`).
- Query strings on manifest URLs are preserved and appended after `.json` on every
  catalog/meta/stream/subtitles request, per the Stremio addon protocol, instead of being
  stripped from provider endpoints.
- Empty `{"meta":{}}` stubs from unrelated adult addons are ignored during concurrent meta
  lookup, so OnlyPorn/PornTube/TPB items keep the real catalog provider's title, poster,
  description, and provenance instead of showing a raw `porndb:` id.
- Search bounds each catalog request individually (4s) under the 6s provider timeout: one slow
  or hung adult catalog no longer discards results already returned by the other catalogs
  (e.g. TPB search times out one request but still returns the other catalogs' 54 results).
- Regression tests cover adult path-base64 normalizing, query-config endpoint URLs, empty meta
  stubs, and partial catalog search results.

## Search addon isolation fix (Torrentio vs SceneFTP)
- Search merging now keys on the composite `canonicalId + contentType + addonId`, with
  per-item provider provenance stamped before merge, so Torrentio results can never
  overwrite or hide SceneFTP results that share the same title/id.
- Catalog/search results from addons whose manifest declares catalog search are preserved
  even when a stream addon also responds, returns empty, or returns overlapping data.
- Provider snapshots are emitted in merge-lock order and the exact final aggregate is
  published to `SearchUiState`; raw item counts are logged per `addonId`/`manifestUrl`.
- Regression tests use fake Torrentio and SceneFTP responses for the same query and assert
  both appear in the final emitted list and `SearchUiState` (97 unit tests pass).

Builds on v1.1.7: the multi-provider stream pipeline can now *prove* no provider is ever
dropped, merged, or shadowed — including duplicate configs of the same addon family
(e.g. two Torrentio configs plus SceneFTP).

## Root causes fixed
1. **Silent mutual exclusion on duplicate instance ids.** `SourceManager.setProviders`
   dropped any provider whose id collided with another addon's (falling back to the addon
   *name* for blank ids), so one instance of a family could vanish without a trace.
   Providers are now never dropped; only literally identical duplicate instances are removed,
   with a loud warning logged for id collisions.
2. **Partitions keyed by id string only.** Two distinct provider instances sharing an id
   merged into one partition, letting scoped dedup collapse cross-instance streams and
   risking duplicate LazyColumn keys. `StreamResolution.fetchAll` now precomputes
   deterministic per-instance partition keys (`#2`, `#3` suffixes on collision) and re-stamps
   colliding instances' stream ids so every `streamUid`/row key stays unique.
3. **Collision-prone comma-joined provider-set signatures.** Session caches and cache
   generations in Detail/Player/Search joined provider ids with `,` — a single addon URL
   containing a comma (common in query strings) could collide with two addons' ids and serve
   stale results across provider sets. All signatures now use a length-prefixed,
   unambiguous encoding (`StreamResolution.setSignature`).
4. **Torrentio-style config URLs with query strings broke installs.** URLs like
   `…/manifest.json?debridoptions=rd` normalized into malformed manifest/base URLs, so
   query-based configs failed or silently merged into one row. `AddonUrls.normalize` now
   operates on the parsed URL and keeps the query on both the manifest URL and the addon id
   (distinct configs stay distinct installs); `StremioUrlBuilder` appends the query after
   `.json` on stream/catalog/meta/subtitles endpoints so it never lands mid-path.
5. **Diagnostics under-reported and never surfaced.** Per-addon `kept` counts reported raw
   sizes, and the picker had no per-provider breakdown. `FetchDiagnostics` now carries an
   ordered per-addon detail list, and the stream picker shows an expandable
   "Per-provider details" section (responded/empty/timed out/failed with reasons).
6. **Duplicate chip labels.** Two configs of the same family produced indistinguishable
   chips. Chips are now ordered by addon priority and disambiguated with the transport host.
7. **Arbitrary provider cap in the episode drawer.** The first 6 providers were queried and
   the rest skipped; the cap is removed so every eligible provider contributes episode
   metadata (first-wins + shared deadline still bound cost).

## Verification
- 97 unit tests pass, including 9 provider-isolation tests and 3 search-isolation tests: same-id instances partition
  without collision or drop, identical raw streams keep unique row keys, blank-id/same-name
  providers stay separate, collision-proof set signatures, per-addon diagnostics ordering,
  chip priority ordering and label disambiguation, and cross-provider duplicates never
  collapsing.
- Adult workflow coverage includes TPB/OnlyPorn/PornTube path-base64 and plain URL forms,
  trailing-slash manifest normalization, query-config endpoint URLs, empty meta stub rejection,
  and per-catalog search timeout resilience.
- Torrentio TB + SceneFTP on the same `tt` id, duplicate-variant configs, partial provider
  failures, and chip switching without losing streams are all covered.
