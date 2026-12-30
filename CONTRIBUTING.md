# Contributing to World Mirror

## Module responsibilities

| Owner                | Responsibility                                                                                                                                                                 | Boundary                                                                                                                                                |
| -------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------- |
| World Mirror         | Online capture, native serializers, Minecraft codecs, generation settings and packs, seed transactions and managed save upgrades                                               | Use vanilla world mechanics and Fabric lifecycle hooks. Keep third-party recording formats, cache discovery and recovery out of capture and generation. |
| World Mirror Format  | Pure Java 21 algorithms and contracts shared by both hosts, including packed samples, owned biome IDs, capture sources, metadata, digests, receipts and verified index changes | Hosts supply typed values, sample counts and JDBC connections. Keep game classes, mod integrations and UI outside the library.                          |
| World Mirror Toolkit | Offline Anvil adapters, replay protocols and evidence, Distant Horizons inspection, isolated recovery copies                                                                   | CLI and GUI call the same services. Third-party inputs never become prerequisites for opening or seeding a mirror.                                      |

Both applications depend on Format and can run independently of each other. A durable source name such as `replay_import` identifies an indexed capture. It grants no authority to decode a recording in the mod. Keep optional map presentation isolated from world operations.

Before adding an algorithm to both hosts, extract its portable part into Format and test the contract there. Keep NBT conversion and Minecraft data-version selection with the reader or writer. Use one current API per operation and update its callers together. Retain a compatibility branch only for a documented released data shape or a supported game version. Place historical decoders in the owning legacy package and test both recognition and refusal. Avoid aliases, speculative readers and silent recovery from invalid input.

## Formatting

Install the pinned development tools with Node.js 22.17 or newer and `npm ci`. Run `npm run format` from the repository root to apply formatting, or `npm run format:check` to check it without writing files. CI runs the same check. The Gradle build does not require Node.js.

ClangFormat applies the same Java style to the mod, tests, build scripts, and `world-mirror-format`, including sources with Manifold directives. Prettier formats JSON, workflow YAML, and Markdown while preserving prose wrapping. Gradle and PowerShell files get whitespace cleanup. Changelogs are excluded to preserve the release scripts' heading and separator conventions. Generated output, bundled binaries, and Gradle Wrapper files are also outside the formatter's scope.

The root `.clang-format`, `.prettierrc.json`, and npm lockfile are the shared rules for editors and CI. Use the repository command before handing off a change; avoid applying an IDE formatter or import sorter across `#if` branches. When changing Java formatting rules, compile all supported targets and verify that Manifold projections preserve string literals, text blocks, and token order.

After `npm run format`, run `./gradlew lintJava`. Java files in the mod, Format, tests, and build scripts are limited to 500 physical lines (including comments, blank lines, and Manifold directives) and four levels of nested control flow. `if`, loops, `try`, `switch`, and `synchronized` each add a level. `else if` stays at the preceding `if`'s level, while each method, lambda, and class body starts at depth zero. For conditional source, the lint parses each distinct form the repository uses and reports the original source location. CI runs the format check before the build's Java lint.

Split files at responsibility boundaries. Keep one owner for each state and mutation boundary, preserve lock scopes and persistence order, and update callers to use the new owner directly. Split tests by the behaviour they cover and share their fixtures.

## Source layout and boundaries

Loom compiles `src/main/java` against common Minecraft classes. Put shared models, filesystem operations, and native save paths there. Keep code that uses Minecraft's client in `src/client/java`. The client source set also includes `src/fabric/java` and Fabric resources for entrypoints, mod metadata, and Mixin configuration. Common assets stay in `src/main/resources`. Both source sets are packaged together and tested against every target in `gradle/targets.gradle`.

Use Manifold `#if MC_VERSION` branches for differing Minecraft types, method names, data encodings, and save layouts. Keep those branches small and local to the API boundary; lifecycle, persistence, and UI policy stay shared. The numeric macro is `major * 10000 + minor * 100 + patch`. Compile through Gradle, including tests. Published source JARs resolve those branches before Loom remapping so older targets never publish partly remapped sources. The compiler processor is not a runtime mod.

Keep `manifold_version` at or above the compiler-library minimum reported by the installed Manifold IDEA plugin. The IDE plugin and compiler library use different version numbers: IDEA plugin 2026.2.6 requires compiler libraries 2026.1.16 or newer. Change the Gradle property and reload the Gradle project so main, test and lint processor paths stay aligned; do not copy the plugin's bundled snapshot JARs into the project or edit generated IDEA library entries.

The download package follows the same ownership rule:

- `DownloadManager` owns download commands and capture session lifecycle. `DownloadRoute` resolves and prepares targets, `DownloadCapture` handles incoming capture events, and `DownloadWorldChanges` routes source and dimension transitions. `DownloadPerformanceDiagnostics` owns the session's performance telemetry. `MirrorMove` coordinates moves with capture and export.
- `CapturePolicy` determines resource mode independently of the user's toggle; `CaptureBudget` supplies executable limits for a tick.
- `ExportScheduler` owns periodic/adaptive/pressure cadence, deferred work ordering, and retries on the client thread.
- `DownloadCaptureQueue` owns main-thread serialization and hint coalescing. `CaptureResources` owns the resource budget and `CaptureQueueDiagnostics` records bounded queue metrics.
- `CaptureSession` owns the connection and source generations, logical source ID, mirror target, and export settings. `ExportWork.Intent` describes live work for that session; `ExportWork.Frozen` carries its immutable terrain, entity, and container revisions. Only the current session receives live cache acknowledgements. Frozen retries preserve ordering independently for terrain and entities per destination mirror.
- `DownloadExportCoordinator` owns snapshot preparation, worker dispatch, and completion receipts. Normal and shutdown passes share `MirrorExportTransaction`, which verifies the frozen target under the save lock and returns terrain, entity, and metadata results.
- `WorldGraph` validates identity and parent edges. `WorldGraphInventory` coordinates scanning and reconciliation, `WorldInventoryFolders` reads and recovers saves, and `WorldInventoryClaims` reconciles competing claims. `WorldGraphService` owns the graph lease and publishes routing. `WorldGraphWorlds` handles world edits and `WorldGraphTargetPreparation` prepares capture destinations under that lease. `WorldConnectionRouting` manages live source observation through `WorldSourceResolver`. Disk metadata owns the edge and SQLite namespace. The graph config owns endpoint rules, address groups, stable ID bindings, saved defaults, and the last confirmed path used to resolve copies. See [world routing](docs/world-routing.md) for the protocol and storage boundaries.
- `ChunkExporter` holds the save lease across terrain export. `TerrainDimensionExport` handles per-region overwrite decisions, verified writes, and index receipts. `EntityTracker` owns game-thread vanilla serialization and observation boundaries; `EntitySnapshotStore` owns versioned partial/complete reconciliation; and `EntityRegionWriter` owns UUID-aware recoverable entity-region merging.

Avoid adding queue locks, region transactions, strategy-specific state, or path-claiming logic back to the manager. Prefer extending an existing owner over adding a one-method utility file, but do not merge unrelated state merely to reduce the file count.

The built-in chunk map has one review dialog and one persistent status cache for live and fixed saved-data views. Offline entry resolves the selected graph node to an existing `MirrorTarget` on a worker, then keeps its target and selected dimension independent of the active connection. The routing screen owns that load under its existing busy state; duplicate requests and navigation stay disabled until completion, and navigation or removal invalidates a late result. Native dimension listboxes reuse `WorldSelectionScreen`; the current save stays unavailable for decisions. Dialog generations invalidate late preview callbacks, and only the exact frozen review reaches the existing locked backend. Keep these invariants when adding map navigation; never replace the native lease with a UI availability check.

Captured world state is scoped to one source world. Join, server-world, and dimension transitions must not allow cached chunks, entities, containers, or lighting overlays to leak into another source. Background work receives immutable snapshots that remain valid after live caches are cleared. A terrain receipt requires a verified MCA payload under the native save lock and a SQLite index commit. Live export can reuse an equivalent saved payload and commit the newer capture timestamp without rewriting the region. Entity output requires post-write region and dimension-wide UUID verification. A deferred terrain conflict is acknowledged after verifying the pending payload in its conflict MCA. Failed conflict application must retain that pending payload.

Capture-cache mutations, including durable acknowledgements, belong to the game thread. Background exporters consume frozen snapshots and dispatch their exact revision receipts back to that thread; they must not remove live terrain, lighting, entity, or container state while capture callbacks are running. Container cleanup must also preserve newer overlays and overlays awaiting a pending chunk capture.

Entity dirtiness is independent from terrain-cache retention. Never prune entity updates because a terrain entry was evicted. A successfully reopened and UUID-verified entity-region replacement acknowledges only the exact captured revisions it represents. Stop-time exports deferred behind an active worker must carry immutable terrain, entity, and container snapshots so disconnect or a new source cannot change their meaning. Terrain and entity retries preserve their own order within a destination mirror. A final metadata failure retains the verified capture-time floor. On shutdown the frozen queue gets a finite final pass without interrupting an accepted region transaction or waiting for a game-thread acknowledgement.

Legacy saved-data repairs belong in the legacy package. Keep the native 26.x clock codec in `WorldClockData` and pass it to the repair. `WorldStructureApi` handles native save creation and generator access. Match the known World Mirror-owned malformed shape, preserve unrelated or extended payloads, replace the file atomically, and exercise the target Minecraft codec in a round-trip test.

## Map data and rendering ownership

The built-in map and the world and Xaero overlays share projection and cache code in `ui.map`. Screen navigation and shared dialog screens remain in `ui`; the map's local review widgets and selection state stay with `ChunkMapScreen` in `ui.map`.

The world relationship tree and the built-in chunk map share the pointer and coordinate transform in `ui.viewport`. Keep terrain projection and world graph layout with their respective views. `WorldMirrorTabbedScreen` owns the native tab bar and footer for the in-game status and routing screens.

`StatusSettingsTab` builds in-game settings and `StatusMirrorMetrics` fetches persistent status off the client thread. `WorldRouteDetails` and `ServerRouteEditor` supply routing actions, using the shared world pickers and `RoutingRow` model. `WorldRelationshipLabels` builds labels for the relationship view.

- `ChunkBounds` and `ChunkBucketLayout` own coordinate bounds and bucket sizing. Widen boundary arithmetic before adding one and keep clipped edge buckets exact.
- `ChunkRegionIndex` supports mutable game-thread metadata and immutable indices published after construction. `ChunkStatusSnapshot` and `LiveChunkStatusSnapshot` expose data; `ChunkBucketIndex` owns bounded, color-independent bucket summaries. `Publication` stages writer-owned changes and publishes immutable region pages; readers never wait for a bulk export or traverse a mutable page. Do not copy the full history when one region changes. Packed coordinate keys have collision-heavy boxed hashes; use Minecraft's existing fastutil maps and `copyCoordinates`, preserving defensive copies and read-only entries instead of freezing coordinate maps with `Map.copyOf`.
- A summary retains independent newest-record, session-coverage, conflict, export-state counts, and live priority facts. MAP's newest-record rule and SESSION's coverage priority must not discard each other's inputs. Equal timestamps use deterministic coordinate ties.
- `ChunkMapStyle` projects facts into display colors; `ChunkTileGeometry` builds shared runs, rectangles, and edges. World overlays add height and facing without expanding a finished 2-D map back into cells.
- `ExportStatusStore` observes exact terrain/entity receipts without granting any acknowledgement. Retain failures across retry and live-cache eviction, and never infer entity completion from SQLite terrain rows. `ExportStatusMarkers` supplies only failure, partial-failure, and conflict hints to the built-in chunk map. Normal export states belong in its hover details. Small cells use warning dots; Xaero and world overlays must not emit corner glyphs. Update source counts incrementally and allocate published health only for changed sources.
- `ChunkViewportCache` owns per-view live capture and context invalidation; `ChunkMapProjection` owns per-view derived map geometry. Complete-bucket caches are shared through source indices. Source changes and dimension resets invalidate relevant caches; color ageing must continue without rebuilding source snapshots. Live refresh intervals grow with viewport extent (0.5/1/5 seconds); region progress must not bypass this cadence for wide overlays.

Unit tests check display semantics, clipped and sparse views, cache bounds, and candidate work counts. These tests do not establish in-game GPU frame rates; use `docs/world-overlay-manual-test.md` for interactive rendering checks.

## Graph and metadata migration

Use `WorldSaveLayout` to resolve vanilla dimension and region paths, including the namespaced paths used by the conflict store. Use `FileProof` for scoped filesystem checks and file identity before opening transaction inputs. Where an operation mutates a save, hold its native lease through verification and publication.

Use vanilla widget handlers for standard mouse input. Custom handlers that inspect `MouseButtonEvent` can use `MouseInput.isPrimary`. Minecraft's `InputConstants` supplies the correct button codes for each supported runtime.

Graph reconciliation and relocation take the graph lock before any save lock. Hold the graph lock through publication so another client cannot recover an in-progress move or race a target reservation. Missing parents retain their edges. Cycles and unresolved duplicate IDs make the affected branches unavailable for writes.

Legacy World Mirror formats live in `io.github.billstark001.worldmirror.legacy`. Call the package directly from the graph scan, save migration, recovery, or stored-data reader that owns the operation. Keep format detection, decoding, and conversion together with the reader for that format. Current metadata and config writers use their own schemas. The Format library and mod call the timestamp importer directly from the legacy package; keep current writers on the current schema.

Treat a format without a version field as v0 unless it already defines a different default. Recognize v0 by its specific file or payload shape. Keep version numbers scoped to their format. Unversioned routing, old reservations, JSON chunk timestamps, and zero-byte MCA placeholders are v0. Mirror metadata accepts known v0 and v1 records through the upgrader, and old relocation journals retain their explicit v1. Historical backup filenames and existing worldgen revisions retain their original meanings. Each reader validates the evidence required by its format.

Preserve the SQLite namespace when rewriting a node ID. Back up legacy metadata and commit its timestamp import before publishing the new document. Test interrupted writes at the boundary that publishes the next durable state. Keep Minecraft-version adapters with their current consumers when they encode the native format for a supported target.

## Mirror worldgen revision policy

`SeedConversion` owns seed previews and application. `SeedConversionTarget` verifies offline target eligibility and `SeedConversionFiles` stages the file changes. `SeedTerrain` scans regions and checks chunk evidence. `SeedTerrainBiomes` and `SeedTerrainBlending` handle block-adjacent biome and blend data, and `ChunkAuxiliaryData` shares read-only entity and POI checks between seed conversion and live export.

`generation.assetRevision` in `worldmirror_meta.json` is one global, monotonically increasing integer for every supported Minecraft target. All artifacts in one mod release write the same value to mirror metadata and the embedded data-pack manifest. Increment it across all targets when the embedded worldgen assets or serialized worldgen settings change for any target. A target whose bytes did not change still adopts the new revision to keep migration ordering consistent.

`generation.dataVersion` records the Minecraft data version used to write those assets. `generation.revision` tracks semantic changes to the mirror's dimension layout. Preserve the meaning and monotonic ordering of both revisions across versions.

An older revision or data version requires an approved upgrade: back up the affected files, regenerate the data pack and worldgen settings with the target Minecraft codec, then advance both metadata markers after the write succeeds. A newer revision or data version is treated as future data and must not be overwritten. Test the revision transition and generated settings on every supported target; test the exact new codec on the target whose encoding changed.

Generator contents must also be checked when metadata is current. Cache only bounded classification results by file version; do not retain decoded world NBT. Perform entry checks off the client thread and re-read under the native world lease before an approved repair. Recognize released obsolete encodings conservatively, preserve valid customizations and unknown dimensions, and refuse unknown invalid generators or future data. Backup ZIPs and staged edits share the same verified source snapshot; verify the staged generator with the native codec before publishing it through `FileTransaction`.

The 26.3, 26.4 and 26.4.1 test tasks depend on `:versions:fabric-26.2:writeWorldgenFixture`. That task runs 26.2 APIs in their own JVM; each newer target's tests copy the generated fixture into temporary worlds and load migrated settings and the embedded data pack through that target's native `WorldLoader`. Keep current-metadata/old-generator, interrupted rollback, failed staging, unchanged-file cache reuse, and repeated-repair coverage alongside these cross-version tests.

## UI control policy

User-selectable enums are selection-only listboxes. Do not expose editable enum text or one-click value cycling. The closed control and every open-list row must use the same field-specific translation function; raw serialized enum names are permitted only in the JSON file, never as the normal UI label. Register new `ModConfig` enums through the shared enum GUI provider rather than adding field-by-field screen code.

An open list is a temporary overlay above surrounding controls. It must retain a visible current-value marker and close after any selection, on outside click, on Escape, and when focus leaves the control. Opening and closing without choosing must not change the pending value. Native-screen lists should be no wider or taller than their content requires and must not imitate a second full-width form row when a compact value-aligned popup suffices. Selection-only controls must not retain a hidden `EditBox` or render a text caret. Closed labels reserve room for their dropdown indicator and use font-width ellipsis truncation when needed; do not add a pre-render pass or cache per-character screen coordinates. The indicator direction derives from the popup's actual expanded state, never the row's selection or keyboard-focus flag. Keep value state, focus handling, layout, truncation, and expansion semantics in root source; target adapters should submit only API-specific draw calls when that is the sole upstream difference.

Changes to selection controls require updating and running `docs/enum-dropdown-manual-test.md` on every supported Minecraft target. Test translated closed/open labels, repeated open/close, selection of the already-current value, mouse and keyboard focus loss, outside click, Escape, scrolling where applicable, nested-section overlay order, save/cancel/default behavior, and serialized-name compatibility.

## Documentation and release policy

### Changelog order and prefixes

Keep mod and format-library release sections in one reverse-chronological timeline by release date. For releases on the same date, put the later release first. Mod sections use `## [<mod-version>]`; independent format-library sections use `## world-mirror-format [<format-version>]`. Put format-only changes under the format section, never as prefixed bullets under a mod section. Within a mod section, use an unprefixed entry when a change applies to every supported Minecraft build and `[fabric-<minecraft-version>]` when it affects only one target. Add changes to the current section in the order they happened within each category. Retain the applicable Added, Changed, and Fixed headings, including in historical releases. Keep entries concise: combine related fixes, describe observable behavior, and leave class names, test procedures, and implementation details in contributor documentation or commits. Retain important compatibility and migration requirements when condensing historical releases. Use `## world-mirror-format [Unreleased]` for pending library changes before assigning them a version. Keep the copy in `world-mirror-format/CHANGELOG.md` consistent with the root format section.

The format module is a standalone Java 21+ Gradle build inside this repository. The mod includes this build directly. Toolkit normally resolves the released Format JAR. For joint development, run Gradle from the Toolkit checkout with `--include-build ../world-mirror/world-mirror-format` to test the local source before publishing Format. `gradle -p world-mirror-format releaseBundle` produces the versioned binary/source bundle for a GitHub Release; publish the ZIP, its SHA-256 checksum, and direct binary/source JAR assets together. Keep its version independent of `mod_version`. Public Gradle consumers use the GitHub Release Ivy pattern documented in `world-mirror-format/README.md`. Tag format releases `world-mirror-format-v<version>` to run the independent format release workflow; tag mod releases `v<version>` to run the mod workflow.

Documentation changes are part of a feature or compatibility change, not a later release chore. Before merging, compare all user-visible behavior against `README.md`, the self-contained player description in `README_MODRINTH.md`, the current release section in `CHANGELOG.md`, and `DATABASE.md` when persistence semantics changed.

`README_MODRINTH.md` is written for players who may not know World Mirror's internals. Lead with the required action and observable result. In particular, always keep these points explicit:

- pressing **U** starts/stops capture, while **V** exports already captured data;
- the default `downloaded_worlds` directory is not shown in Minecraft's world list;
- containers must be opened and client-invisible server data cannot be recovered;
- every download must list its supported Minecraft versions and required Java version.

Avoid implementation terms such as revision acknowledgment, queue hysteresis, immutable NBT materialization, or durability indexes in the first-use instructions. Put technical detail in the repository README and link-oriented contributor docs instead.

Define each runtime in `gradle/targets.gradle`. A target with `artifactTarget` runs its tests against the owning project's distributable. Its main and client source sets have no mod sources, and it has no JAR or Maven publication of its own. Set this field only for a verified compatible binary. The runtime keeps its own Fabric API, Mod Menu, preprocessor value and bridge coordinates. Every supported version must satisfy the owning JAR's Fabric predicate. Keep both READMEs and the changelog current.

`writeTargetManifest` lists one entry per binary with the exact file path and all covered `gameVersions`. Use `releaseChecks` to test, validate and collect these files. A filter such as `-PreleaseTargets=fabric-26.4,fabric-26.3` selects binary IDs. The 26.4.1 runtime is tested whenever the 26.4 binary is selected. Never glob `versions/fabric-*/build/libs` for uploads.

Gradle resolves the explicit `xaeroBridge` version from Modrinth Maven project `zwHpHXOr` without transitive dependencies. Pin the original published JAR's `xaeroBridgeSha256` alongside its version. The `xaero_bridge_version` property specifies the minimum supported bridge. `verifyBridgeMatrix` checks the digest, mod ID, full published version and Xaero requirement. It uses Fabric Loader's own predicates to verify Minecraft compatibility, so multiple runtimes can share a bridge if the verified binary supports them. Keep the bridge compile-only. Do not add local fallbacks or bundle bridge classes.

Before a release, run all target tests, `buildAll`, and one client startup smoke test per target. Each target has its own `run/fabric-<minecraft>/mods` directory; enable only a matching Minecraft-version build of Xaero's World Map there. Use `-PxaeroIntegration=true` for integration testing; the default runtime excludes our compile-only bridge. To test genuine absence of Xaero, use `-PworldMirrorRunDir=build/smoke/<target>` with an empty `mods` directory and leave `xaeroIntegration` unset. Run the matching published map and bridge separately as an integration test. For IDEA, the integration property must also be present when reloading the Gradle model, not only when regenerating run configuration XML.

### Release automation

Mod releases use `.github/workflows/release.yml`. Set the base `mod_version` in `gradle.properties` and put the matching mod section first among the mod sections in `CHANGELOG.md`. Push `v<version>` for a stable build or append `-alpha`, `-beta`, or `-rc` for a prerelease. Each suffix accepts an optional number, such as `v0.6.0-beta2` or `v0.6.0-rc.1`. A prerelease uses the first mod section if it matches the full tag version or its base version. The tag supplies the full version in every JAR, its Fabric metadata, and the target manifest. The workflow builds all targets once and creates a GitHub Release.

Format releases use `.github/workflows/release-format.yml`. Update the module version in `world-mirror-format/build.gradle`, put the matching format section first among the format sections in the root changelog, then push `world-mirror-format-v<version>`. The same suffix and changelog rules apply. The workflow builds the ZIP and SHA-256 checksum with Java 21 and publishes them to a separate GitHub Release. Publish the format tag before a mod tag that consumes it.

See [Releasing](docs/RELEASING.md) for selecting new binaries, extending compatibility on an existing file, and retrying an interrupted release. Test the exact file on every listed runtime with the [packaged client tests](README.md#release-and-compatibility-checks) before extending a release. Keep the original tag and artifact bytes intact.

## Logging policy

World Mirror has one operational logging API: the shared `WMLogger`. Minecraft's version-specific player-message methods live separately in `WMPlayerMessages`. Do not add another logger, `System.out`, `System.err`, or `printStackTrace` in World Mirror code.

Choose the lowest level that still makes the event actionable:

| Level              | Use it for                                                                                              | Do not use it for                                                        |
| ------------------ | ------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------ |
| `debug`            | Normal state transitions, cache maintenance, coalescing, and detailed counts useful during development  | Per-tick success messages or expected failures                           |
| `info`             | A session or export milestone that explains what World Mirror did                                       | Packet-, chunk-, entity-, or container-level activity                    |
| `warn`             | A recoverable failure, lost operation, disabled integration, or durability risk requiring investigation | Expected lifecycle states such as a world being absent during disconnect |
| `warnRateLimited`  | A warning that can recur for packets, chunks, regions, codecs, or database lookups                      | Unique failures that should always be visible                            |
| `errorRateLimited` | A blocked export or failed index/metadata commit, including automatic exports                           | Successful or merely queued work                                         |

Use a stable, low-cardinality rate-limit key and normally a 30-second interval. The next emitted warning includes `suppressed=<count>`. Pass the `Throwable` to the overload whenever an exception exists; appending only `getMessage()` loses the stack and frequently loses the cause. Lower layers should either throw a contextual exception or log it, not both.

Messages start with a short event description and then add searchable `key=value` context, for example:

```java
WMLogger.warnRateLimited("chunk-process-" + dimension.identifier(), 30_000L,
        "Chunk processing failed dimension=" + dimension.identifier()
                + " chunk=" + chunkPos + "; retained for retry", error);
```

Do not log complete NBT, packet or inventory payloads, authentication/session data, player chat, or user-provided container names. Paths, dimensions, chunk positions, counts, durations, pipeline modes, and queue sizes are appropriate when they help identify the failed operation.

### Player messages

Logs and player messages are separate interfaces. `ExportNotifications` turns typed export health into translated chat and toast notices, including automatic failures. Coalesce per destination mirror, retain undelivered failures while no player exists, limit reminders to 30 seconds, allow escalation and recovery, and space global deliveries by two seconds. Only report recovery once all related work has settled. Other player messages use `WMPlayerMessages` at explicit command or lifecycle boundaries. Detailed exception data belongs in `latest.log`. Worker completion never waits for UI delivery. The notification tick uses event and deadline wakeups and forgets recovered mirrors.

### Performance diagnostics

Normal logs retain low-frequency session/export milestones and warnings. Expensive or periodic telemetry is gated by **Performance Diagnostic Logging** and uses the `[perf]` marker with stable `key=value` fields. New performance fields should describe a queue, stage duration, volume, memory/GC delta, or failure count and should preserve existing field names. Individual slow-stage records must also honor the configured threshold.

The periodic snapshot is session-scoped. Capture latency fields report bounded samples with average, p95, p99 and maximum values; capture-hint counters are grouped by reason; unload capture is measured separately; and GC deltas are reported per collector so concurrent and stop-the-world activity are not merged. `captureReasonLatency` entries use `reason:count/avg/p95/p99/max` in microseconds. Diagnostic slow-capture records are rate-limited by origin and bounded reason; do not emit a message whenever a short capture queue drains. Export timing includes post-flush region verification. Keep all of these fields bounded in memory and reset them when a new download session starts. Gameplay frame spacing and World Mirror's own tick-handler time are measured separately: capture timing alone cannot distinguish serialization cost from a GC pause that happened during the same call. Each diagnostic export reports its trigger and stage timings; periodic snapshots report worker duty time, capture budget overruns, suppressed automatic requests, and deferred explicit-request coalescing.

`[perf] chunkMap` reports the built-in map's zoom, bucket counts, fill count, and CPU time spent reading status and building and submitting geometry. `[perf] exportFreeze` measures entity, terrain, and remaining snapshot preparation on the client thread in microseconds. Worker export timings remain separate and use milliseconds.

Region files are not durable merely because `flush()` returned. Terrain writes must validate the Anvil location table, reopen and decode each staged entry, and only then advance the SQLite durability index. Entity writes must reopen affected chunks and verify affected UUIDs across the dimension before acknowledging revisions. Failed validation remains dirty for retry; stale World Mirror terrain durability rows for unreadable entries must be removed.

Before merging a logging change, search the complete source tree for direct console/logging calls, check that recurring failures are limited, verify that exceptions retain their cause, and build every supported target. Do not launch Minecraft as part of this check unless interactive validation is specifically required.

## File failures and recovery

Use `JsonSupport.readDocument` to distinguish missing, invalid and inaccessible JSON. Unavailable priority rules are not permission to overwrite: propagate the failed decision and retain the pending revision. Removing an unreadable World Mirror durability claim must preserve rows owned by player/other update sources.

`NbtReadSupport` bounds native NBT allocation and compressed input. `AnvilReader` reads containers without opening a repairing writer, including native compression IDs and external `.mcc` payloads. Entity merging and legacy cleanup use native NBT; there is no second NBT model or conversion/dependency compatibility layer. Reuse its validated location table and channel throughout a region scan. Streaming scans have per-chunk allocation limits; cumulative allocation is not retained heap. Policy-limit failures are not malformed-file cache entries. Cache failures against the version observed before reading, and only while that version remains unchanged. Native selective NBT visitors are not a substitute for bounded validation: skipped arrays do not charge the allocation quota, and field collectors can stop early. Use strict `NbtIo.writeUnnamedTag` for staging. In-place MCA output streams commit on close even after serialization fails, so they still need string preflight. Treat zero-byte MCA placeholders as empty. An allocated entry that vanilla cannot decode is an error. Reject damaged location tables before opening a writable region, retaining valid older durability claims for healthy neighbors. Bound retained conflict snapshots separately from streaming-read quotas; reuse one reader per batch and remove only unchanged, verified incoming entries after its target batch succeeds.

Keep failures at their real dependency boundary. Directory setup failure affects its dimension; optional saved-data maintenance cannot erase terrain receipts. Entity UUID uniqueness can legitimately depend on every entity region in a dimension, so an unreadable region must not be silently skipped.

Whole-file replacements use `FileTransaction`: stage and validate semantics once, verify backups while copying, publish a recovery journal, replace, verify exact file bytes, then mark committed. `FileTransactionJournal` binds decision records to their manifest and validates the whole restoration set before execution. Reuse these content proofs instead of decoding live MCA/NBT or JSON again. MCA and external payloads belong to one recovery set. Migration works in a staged world and commits its files together. This provides rollback/restart recovery under the native world lease, not simultaneous multi-file visibility or a hardware power-loss guarantee. `WorldRecovery` uses a marker to avoid scanning healthy worlds; uncertain journals/backups are retained and cannot authorize a guessed restoration. Terminal directories are retired before deletion, and cleanup failure cannot turn a known commit into a failed save. Discover pending region transactions once per native world lease, invalidating that discovery after an uncertain result. Routing uses immutable published views: preview/render queries never wait for disk writes, unchanged claims skip replacement, and stale writes are checked inside publication's lease using the change token captured there. Relocation validates both mirror IDs, counterpart journals and all entries before any move; it has no cross-filesystem copy-and-delete fallback.

Run long file operations through `OfflineTasks`; progress and UI callbacks cannot decide persistence success. `OperationFailures` reports non-chunk file problems through bounded, coalesced local chat/toasts. Keep those separate from chunk-state receipts. Frozen retries back off, unchanged malformed reads are negatively cached, and admission stops when the retained backlog/heap budget is exceeded. Never evict unacknowledged data to satisfy a cache limit. This queue remains memory-only.
