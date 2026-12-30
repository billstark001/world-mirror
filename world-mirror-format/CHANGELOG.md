# World Mirror Format changelog

Releases are listed newest first by release date, after unreleased changes. Use Added, Changed, and Fixed categories where applicable. Keep the root `world-mirror-format` sections synchronized with this file. Document changes that belong to one consumer in that consumer's changelog.

## [0.2.1] — 2026-12-30

### Added

- Share generation metadata validation, packed palette index checks, biome remapping and capture-source classification between the mod and Toolkit. The container adapter supplies the sample count.

### Fixed

- Protect terrain with noise biomes from replacement based on an incomplete seed fingerprint. Existing digests, metadata, index and receipt versions stay unchanged.

## [0.2.0] — 2026-12-17

### Added

- Define metadata schema 3, SQLite schema 1, and schema-two receipts that bind mirror scope, upstream input, full previous-index rows, and terrain presence.
- Add nullable edit revision, payload proof, completion time, and accepted-input baseline fields to chunk rows. Publish verified native results with full-row compare-and-set, including verified claim removal.
- Add a canonical row BLOB codec and explicit rejection storage without enabling an automatic rejection policy.
- Share versioned input-content and complete-payload digest contracts with native and standalone consumers. Keep actual old index and receipt readers in the legacy package.

### Changed

- Make 0.2.0 an explicit Java API boundary: expand chunk records and observations, return structured assessments, and remove timestamp-only publication, boolean skip, and forwarding migration entry points. Consumers must update and recompile.
- Require DELETE journaling and FULL synchronous durability for writable indexes. Explicit legacy migration preserves committed WAL data while converting it into the main database.

### Fixed

- Reject incomplete schemas, malformed evidence combinations, stale publication expectations, and noncanonical previous-row encodings. Legacy read-only projections never run DDL or invent edit ownership.

## [0.1.4] — 2026-11-14

### Added

- Register `seed_generated` at priority 100 with timestamp zero. Expose seed-only index mutations, map-visible queries, and a shared terrain digest.
- Share typed world lineage traversal and the native graph lease with offline importers so they can verify upstream links and coordinate with the mod.

### Changed

- Move the unversioned chunk timestamp importer into the legacy package and preserve the published JVM entry point.
- Persist missing source registrations during writable initialization. Priority queries read registered rules from SQLite.

## [0.1.3] — 2026-11-13

### Added

- Share scoped source-priority lookup, overwrite decisions, and region read-back sequencing between live sync and offline imports.
- Expose region-bounded index reads and a batch priority snapshot for offline import planning.

### Changed

- Seed the `replay_import` source at priority 10 and preserve existing source rules. Record verified replacements of missing or physically empty chunks with their actual capture times.

## [0.1.2] — 2026-10-23

### Fixed

- Roll back checked and unchecked transaction failures without accidentally committing after a failed rollback; preserve connection-restoration errors.
- Ignore null keys in legacy timestamp input.

## [0.1.1] — 2026-09-27

### Changed

- Publish binary and source JARs as direct GitHub Release assets for public Gradle Ivy consumption.

## [0.1.0] — 2026-09-27

### Added

- Introduce the standalone Java 21+ metadata and chunk-index contract, available through composite builds and a binary/source release ZIP.
