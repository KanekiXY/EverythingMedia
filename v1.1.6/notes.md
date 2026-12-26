# EverythingMedia v1.1.6 — Multi-addon stream resolution

Installing two or more streaming addons no longer breaks, overwrites, or degrades stream
selection.

## Fixed root causes
1. **Cross-addon streams dropped by URL-only dedup.** Streams were keyed by URL alone, so a
   second addon returning the same URL (with its own proxy headers/Debrid route) silently lost
   its stream. Dedup now uses a composite identity (`addonId + canonicalStreamKey`): identical
   content within one addon collapses (keeping the richer entry) while every addon's variant
   stays selectable with its own `behaviorHints`/headers.
2. **No source provenance.** Every `StreamLink` now carries immutable provenance — `addonId`,
   `addonName`, `addonPriority`, `transportUrl` — stamped by `SourceManager` before merging and
   passed through `PlayerPayload` into ExoPlayer (headers/proxy) and external player intents.
3. **Wrong addons queried.** Providers are now strictly matched against their declared
   `stream` resource `types` and `idPrefixes` (missing/null prefixes keep matching everything;
   declared prefixes act as an allow-list). The addon that supplied the catalog row stays
   exempt, and the pool falls back only when every candidate is excluded.
4. **Fragile parallel fetching.** Both the detail picker and the in-player quality picker now
   share one isolated fetcher: per-addon coroutines with per-addon timeouts, local error
   containment, and a request-token guard so a stale response from an earlier episode/media
   never overwrites the active picker. One slow, empty, or failing addon can no longer cancel
   or clear another addon's results.
5. **Unstable ordering.** Sorting has explicit tie-breakers (addon priority, addon name, stream
   title, stream id) so adding/removing an addon never scrambles picker state, scroll position,
   or Auto-play fallback.
6. **No addon grouping in the picker.** The stream picker now shows an "All addons" chip plus
   per-addon filter chips with count badges, and the in-player quality picker keeps one
   selectable variant per addon inside each quality bucket, badged with the addon name.
7. **Missing diagnostics.** Per-addon stream counts, timeouts, HTTP errors, and post-dedup
   counts are logged for every stream fetch in both the detail and player paths, plus the
   selected source's addon/transport URL at playback start.

## Tests
- 9 new unit tests (70 total): two addons with overlapping+distinct streams, same-addon
  duplicate collapsing, one addon timing out while the other succeeds, failing-addon isolation,
  per-stream header preservation, provenance stamping, strict id-prefix routing (with preferred
  exemption and fallback), null-prefix wildcard matching, deterministic tie-breakers, per-addon
  quality variants, and stale-request suppression.

## Manual verification (two streaming addons active)
1. Install two streaming addons (for example TPB 4K Porn + OnlyPorn, or any two addons with
   the same content).
2. Open a title both addons serve and open the stream picker: streams are grouped/badged by
   addon, the addon filter chips show per-addon counts, and the same URL from both addons
   appears twice with each addon's headers.
3. Play each variant: logcat shows `Player media source url=… addon=… transportUrl=…` and the
   correct per-addon headers reach the player; ExoPlayer re-inits when headers differ.
4. Kill/disable one addon (or use a slow one): the other addon's streams still appear
   immediately; logcat shows per-addon `raw/kept/timeout/error` counters and the final
   `dedup/timeouts/errors` summary.
5. In the player's episode/quality drawer, same-bucket variants from different addons are
   listed as separate rows; ordering stays stable when toggling an addon off/on.
