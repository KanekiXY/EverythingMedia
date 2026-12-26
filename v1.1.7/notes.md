# EverythingMedia v1.1.7 — Zero-clash multi-provider streams

Any combination of stream providers (Torrentio TB, SceneFTP, and any N additional addons)
coexists: every compatible installed provider is queried for every media item and contributes
all of its streams, with clean per-provider filter chips and nothing silently hidden.

## Root causes fixed
1. **Shared HTTP response cache across addons.** All addon traffic shared one OkHttp disk
   cache, so a cached response from one addon could be replayed to a different addon with the
   same URL. Addon traffic (manifest fetch + Ktor addon requests) now uses a dedicated
   uncached client (`@AddonClient`); images/media keep the cached client.
2. **Same-provider variants with different headers collapsed.** Intra-provider dedup keyed on
   URL alone, so two entries differing only by proxy headers/Debrid auth route were merged.
   The canonical key now includes a signature of request headers and behavior hints; only
   truly identical duplicates collapse, and only within the same provider instance.
3. **No per-instance partitioning.** Aggregation merged everything into one map. Results are
   now partitioned per `providerInstanceId` (never addon name, host, infoHash, or media id),
   so duplicate configs of the same addon family can never collide; `SourceManager` also
   rejects duplicate instance ids.
4. **Silent "best stream" collapse in the player drawer.** The in-player quality picker
   collapsed a quality bucket to one row. It now lists one selectable row per unique stream,
   badged with quality + addon, so nothing is hidden.
5. **Stale session caches across provider sets.** The player's episode/quality caches could
   serve a merged list cached before another addon was installed. They are now keyed by a
   provider-set generation and invalidated whenever the installed provider set changes.
6. **No picker diagnostics.** A per-request summary (queried/responded/empty/timed-out/failed,
   raw/kept counts) is now visible in the stream picker, alongside per-provider chips with
   stream counts.

## Guarantees
- Eligibility is evaluated per addon from its own manifest (`stream` resource, `types`,
  `idPrefixes`); null/empty `idPrefixes` mean unrestricted, and routing never excludes a
  provider because of another addon's URL, domain, Debrid tag, or protocol.
- Parallel isolated per-provider fetches with per-provider timeouts; failures/times outs are
  contained and reported, never cancelling other addons.
- Every stream carries immutable provenance (`providerId`, `providerName`, `providerPriority`,
  `transportUrl`, headers, `behaviorHints`, `sourceType`) and a stable `streamUid`
  (`providerInstanceId + streamIndex/hash`) used for picker keys and playback handoff.
- Picker chips: `All` plus one chip per responding provider with counts (e.g.
  `Torrentio TB (12)`, `SceneFTP (5)`), quality filter, and sort modes — switching chips never
  mutates or loses the underlying stream list.

## Tests
- 76 unit tests total (6 new): Torrentio TB + SceneFTP for the same `tt` id, duplicate variant
  configs of one addon, same-URL different-headers variants, cached-Debrid vs direct/FTP
  coexistence, partial provider failures with diagnostics counters, and filter-chip switching
  without losing streams.

## Manual verification
1. Install Torrentio TB, SceneFTP, and a third addon.
2. Open a `tt…` title: the picker shows `N streams from 3 providers`, chips
   `Torrentio TB (x)`, `SceneFTP (y)`, …; logcat per-addon counters show every provider queried.
3. Same URL from two providers appears as two rows with each provider's badge/headers.
4. Play each variant (internal and external): logcat shows the selected addon and transport URL.
5. Temporarily break one addon (or let it time out): other providers' streams stay; the picker
   footer shows `1 timed out`/`1 failed` without dropping any stream.
6. Toggle provider chips back and forth: counts and selection stay stable; adding/removing an
   addon never reorders or misroutes existing selections.
