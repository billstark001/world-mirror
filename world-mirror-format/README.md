# World Mirror Format 0.2.1

Java 21+ metadata, index, receipt, and terrain-digest contracts shared by World Mirror and its standalone Toolkit. Runtime code has no Minecraft, Fabric, JSON, or SQLite-driver dependency. The host supplies a JDBC connection and portable typed-NBT maps.

## Portable terrain contract

`PackedPalette` reads and writes non-spanning cells. `BiomePalette` validates a palette against an explicit cell count, compares samples and remaps the dimension’s `MirrorBiome` when the mirror pack is removed. A singleton has no data array. Unchanged palettes retain their representation, and merging duplicate IDs recomputes the index width. `ChunkIndexStore.isCaptureSource` identifies recorded observations for display and terrain protection.

The mod owns vanilla serialization, generator upgrades and save transactions. Toolkit owns offline file adapters, replay evidence and third-party cache diagnostics. Each host selects the appropriate container and sample count from the chunk’s native data version. See the [module boundaries](../CONTRIBUTING.md#module-responsibilities).

Version 0.2.1 preserves all storage versions. `SeedTerrainDigest.verifies` declines a schema-one baseline for a section with a noise biome container. The previously released digest bytes remain unchanged.

## Consumption and compatibility

```kotlin
repositories {
    ivy {
        url = uri("https://github.com/billstark001/world-mirror/releases/download")
        patternLayout {
            artifact("world-mirror-format-v[revision]/[artifact]-[revision](-[classifier]).[ext]")
        }
        metadataSources { artifact() }
        content { includeGroup("io.github.billstark001.worldmirror") }
    }
}
dependencies {
    implementation("io.github.billstark001.worldmirror:world-mirror-format:0.2.1")
}
```

Use the Ivy dependency after the corresponding release assets are published, or use a local composite build. `gradle releaseBundle` builds the JAR/source ZIP and SHA-256 checksum. Module tests use JUnit and SQLite as test dependencies only.

Consumers upgrading from 0.1.x must recompile for the 0.2 API. Use full `ChunkRecord` and `ChunkUpdate` values, the result of `assess` and `publishVerified` for current writes. Use the named legacy readers for actual old-format data.

The independent format versions are:

| Contract                     | Current version                      |
| ---------------------------- | ------------------------------------ |
| `worldmirror_meta.json`      | 3 (`MirrorFormat.METADATA_SCHEMA`)   |
| SQLite `PRAGMA user_version` | 1 (`ChunkIndexStore.SCHEMA_VERSION`) |
| Capture receipt              | 2 (`CaptureReceipt.SCHEMA_VERSION`)  |
| Incoming-content digest      | `v1:<64 lowercase hex digits>`       |
| Full-row comparison BLOB     | 1, encoded in its first byte         |

Metadata versions are checked by the host before it changes native terrain. The shared library cannot prevent a third-party writer that ignores that contract. Hosts must reject incomplete metadata/index pairs and recover pending file transactions before treating a save as writable.

## SQLite index

`chunks` retains its `(source, dimension, x, y)` primary key. The `y` column stores chunk Z. `source` is the physical index namespace, not the logical upstream world. `update_source` identifies the writer/acquisition category.

`ChunkRecord` maps these fields:

| Components / columns                                 | Meaning                                                                        |
| ---------------------------------------------------- | ------------------------------------------------------------------------------ |
| `x`, `z`, `updateTime`, `updateSource`               | Existing coordinates and indexed observation/order stamp                       |
| `editRevision` / `edit_revision`                     | Nullable canonical UUID string, valid only for a player row with payload proof |
| `payloadDigest` / `payload_digest`                   | Nullable full-payload SHA-256 proof, 64 lowercase hex digits                   |
| `completedAt` / `completed_at`                       | Nullable host-observed completion time, requiring payload proof                |
| `baseOrigin`, `baseSource`, `baseTime`, `baseDigest` | Accepted upstream observation; all four NULL, or all valid                     |

Unknown historical evidence stays NULL. A historical `player` row with no edit revision remains readable; migration does not invent ownership. Seed-generated rows have time zero and no new evidence fields. Other times must be nonnegative. An input digest includes its algorithm version; a complete payload proof is interpreted under receipt schema two.

`update_time` is not proof of a wall-clock completion event. Existing remote rows retain their capture timestamps. A future player producer may use a frozen save-order stamp; it must publish only after successful native write and flush. If the original completion time is lost across a crash, `completed_at` stays NULL rather than being replaced with the reopen time.

An upstream baseline is not the resulting installed terrain: container enrichment, seed-biome conversion, and blending can change the destination representation. Player saves preserve the accepted baseline. A rejected or pending input does not advance it. This library does not implement player tracking or activate conflict/rejection policies.

### Opening, migration, and durability

`ChunkIndexStore.initialize(connection)` creates an empty schema-one index or validates an existing current one, and restores missing default source registrations without changing configured rules. It refuses a populated schema-zero index. `LegacyChunkIndex.migrate(connection)` explicitly upgrades that layout, preserving rows and source rules and leaving the seven new columns NULL. Unknown schemas and malformed column types, primary keys, or nullability are rejected.

Writable configuration uses **`journal_mode=DELETE` and `synchronous=FULL`**, and checks SQLite's actual settings. A successful persistent commit is in the main database; no WAL checkpoint is required to copy the committed main file. Temporary rollback journals during a transaction are normal. In-memory SQLite cannot provide this file-backed durability contract and is not a writable index fixture.

Old indexes may have committed WAL content. Read them through SQLite; never copy only their main file or delete their WAL. Explicit migration asks SQLite to switch journal mode, which checkpoints committed WAL safely. A host coordinating metadata and index replacement should first make a consistent SQLite snapshot, migrate and validate its staged copy, close/checkpoint it, then publish metadata and index through the host's existing recoverable file transaction under the native save lock. No index initialization may be deferred until after publishing current metadata.

The `ChunkIndexStore` constructor can read a recognized schema-zero index without DDL, projecting the seven new components as NULL. Every mutation on that legacy reader is rejected. Current mutations validate the schema and the DELETE/FULL connection settings. The host serializes its JDBC connection and owns the native save lease. `JdbcTransaction` owns each SQL transaction and rolls back checked and unchecked failures; a failed rollback never re-enables auto-commit. Discard the connection after failed rollback or restoration.

### Verified publication

```java
Set<ChunkCoordinate> failed = store.publishVerified(dimension, expectedRows, savedRows);
```

The caller has already written, flushed, reopened, and verified the corresponding native payloads. The method compares **every component** of the previous row inside its transaction. Missing expected keys require row absence. Mismatching coordinates are returned without changing their rows. Matching rows are published together; a SQL error rolls back the whole batch. The method does not reapply timestamp/priority policy to explicit, already-reviewed publication. A new player row requires a revision UUID and payload proof. An unchanged historical player row with missing evidence can be retained only when it exactly matches the expected row.

A present saved key with a NULL value means that a verified native replacement has made the old claim obsolete and it should be removed after the same comparison. An omitted saved key requests nothing. This supports legacy receiptless candidates without falsely attributing them to a known source. Expected maps contain actual non-NULL rows; represent absence by omitting a key.

## Structured assessment and rejection storage

`ChunkUpdate(dimension, coordinate, captureTime, updateSource, logicalOrigin, inputDigest)` describes an incoming observation. A known origin requires a valid input digest. A digest without an origin may be carried, but cannot establish or match an upstream baseline.

`store.assessUpdate(update)` performs the row and scoped-priority reads. The pure `ChunkUpdatePolicy.assess(update, previous, priorities)` supports batches. Both return `Assessment(reason, previousIndex)` with `UNINDEXED`, `ELIGIBLE`, `STALE`, `UNCHANGED_INPUT`, `PRIORITY_BLOCKED`, `BASE_UNKNOWN`, or `UNKNOWN_SOURCE`. Known observations compare capture time only against a matching logical origin and acquisition source's `base_time`. The existing unscoped-input path retains its old timestamp comparison. Missing priority evidence does not grant overwrite permission. `decide` keeps existing caller write policies conservative; no configured conflict strategy is applied by the library.

`conflict_rejections` is the only new table. `ConflictRejection` and `recordRejection`/`isRejected` provide its dormant storage contract. Its unique key binds namespace, dimension, coordinates, the full previous-row BLOB, local terrain digest, and incoming origin/source/content digest. The BLOB always encodes presence explicitly, so no-index seed terrain never relies on SQL NULL uniqueness. A NULL local digest is stored as the reserved empty-string marker for absent terrain. All SQL key columns are NOT NULL. Recording rejection first compares the previous row and never creates a `chunks` row. The host must verify the local terrain and commit rejection before retiring a matching candidate. No normal update path consults this table automatically.

`ChunkRecordCodec` encodes the complete eleven-component row into a versioned BLOB, or a distinct absent-row marker. It rejects noncanonical, truncated, oversized, and unsupported encodings.

## Capture receipts and digest contract

`CaptureReceipt` has `Scope(node, namespace, dimension, x, z)`, outer source/time, optional player revision UUID, optional `Input(origin, source, time, digest)`, and optional `Approval(previousIndex, localDigest)`. `indexRecord(payloadDigest, completedAt)` is the canonical mapping to the index row.

`represents(row, actualPayloadDigest)` recognizes an already verified installed payload. It requires matching coordinates, writer, player revision, and actual payload proof. A newer equivalent nonplayer observation may advance its index time and baseline while retaining the older MCA receipt. Same-event rows and player receipts require the complete provenance produced by `indexRecord`; a player event time cannot advance independently of its frozen revision. This distinction prevents repeat export from mistaking an intentionally reused native payload for an interrupted index commit.

The typed-NBT receipt compound contains:

```text
schema: int = 2
node, namespace, dimension: string
x, z: int
source: string
time: long
player_revision?: UUID string
input?: { origin: string, source: string, time: long, digest: string }
approved_before?: {
  index_present: byte 0|1, index?: byte[] full-row BLOB,
  terrain_present: byte 0|1, terrain_digest?: string
}
digest: 64-digit lowercase hex string
```

Presence flags and optional evidence must agree. A present index cannot encode the absent-row marker. `CaptureReceipt.write` returns a sealed portable chunk without mutating its input. `read` verifies the full expected scope, native terrain coordinates, schema, fields, and payload proof. No receipt returns NULL; malformed, foreign, and unsupported receipts fail. `encode`/`decode` handle the receipt body; only `read` verifies it against the complete native terrain.

Portable maps preserve NBT numeric wrapper types and primitive arrays; receipt schema/coordinates are `Integer`, times are `Long`, and presence flags are `Byte`. Map order and region compression do not affect hashes.

`MirrorFormat.validateGeneration` checks the persisted generation fields together. Each host decides which revisions it can read and write.

`ChunkDigests.payloadDigest` hashes every payload field, including receipt scope, input, and approval evidence, excluding **only the receipt's own outer `digest` field**. `inputDigest` uses a separate versioned domain and removes destination capture/seed ownership markers, owned blending metadata, and Replay capture metadata. Input v1 omits `LastUpdate` for full chunks with empty block and fluid tick lists only when the released capital-`Status` field is present. A lowercase `status` alone retains `LastUpdate`. It retains block entities, unknown fields, and other meaningful terrain data. Unequal input hashes do not prove a complete server-side change history.

Old receipts have no schema field and are handled explicitly by `LegacyCaptureReceipt`. Their original node/source/time and complete-payload hash are checked without manufacturing scope, UUIDs, baselines, or approval data. `isLegacy` distinguishes that envelope; unknown schema versions stay errors in the current reader. `LegacyCaptureReceipt.payloadDigest` owns the released envelope-excluding proof algorithm; `SeedTerrainDigest.digest` remains the seed terrain fingerprint. Both use the same internal typed-NBT codec. Common envelope/path constants live in `MirrorFormat`, and the receipt key lives in `CaptureReceipt`; current code has no seed-prefixed receipt facade. Neither historical proof is a substitute for the schema-two payload proof.

## Other shared boundaries

`RegionMerge` sequences native region writes and read-back verification; it does not choose overwrite authority. `seed_generated` has priority 100, time zero, and is hidden from map-visible projections; a row alone does not prove unchanged seed terrain. `WorldLineage` follows typed upstream links supplied by the caller. `WorldGraphLease` coordinates graph mutation; hosts acquire it before the native save lock when both are needed.
