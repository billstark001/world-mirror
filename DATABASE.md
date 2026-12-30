# World Mirror database and receipts

World Mirror stores its SQLite index at `<mirror>/data/world_mirror.sqlite`. Metadata schema **3**, SQLite `PRAGMA user_version=1`, and capture receipt schema **2** form the current writable contract. The index namespace is `worldmirror_meta.json.sourceId`; it is independent of the graph node ID.

## Durable commits

Writable connections use `journal_mode=DELETE` and `synchronous=FULL`. A successful commit is contained in the main SQLite file. The rollback journal is temporary transaction/recovery state, not a second committed store. Do not copy a database while its transaction is active. Historical WAL databases must be opened through SQLite so committed WAL rows are preserved; migration checkpoints and retires that generation before replacing the main file.

Hold Minecraft's native `session.lock` throughout save mutation, verification and index publication. Acquire the graph lease first if both leases are required. Database readers cooperate with the index replacement lease. MCA and external `.mcc` payloads remain one recovery set.

## Tables

### `chunks`

Each row describes a verified terrain payload. It does not acknowledge entity files or represent a queued write. The primary key remains `(source, dimension, x, y)`; `y` means chunk Z.

| Column           | Type             | Meaning                                                                    |
| ---------------- | ---------------- | -------------------------------------------------------------------------- |
| `source`         | TEXT NOT NULL    | Physical SQLite namespace                                                  |
| `dimension`      | TEXT NOT NULL    | Dimension identifier                                                       |
| `x`, `y`         | INTEGER NOT NULL | Full signed 32-bit chunk coordinates                                       |
| `update_time`    | INTEGER NOT NULL | Source event time in Unix milliseconds, not save completion time           |
| `update_source`  | TEXT NOT NULL    | Writer/source category                                                     |
| `edit_revision`  | TEXT NULL        | Confirmed player edit UUID; reserved until player tracking is implemented  |
| `payload_digest` | TEXT NULL        | Most recently verified complete payload proof                              |
| `completed_at`   | INTEGER NULL     | Observed save completion time; recovery never substitutes the current time |
| `base_origin`    | TEXT NULL        | Logical world of the last installed input                                  |
| `base_source`    | TEXT NULL        | Acquisition method of that input                                           |
| `base_time`      | INTEGER NULL     | Capture time of that input                                                 |
| `base_digest`    | TEXT NULL        | Canonical raw input digest before destination transforms                   |

The four `base_*` values are all absent or all valid. Installing a known input replaces the baseline. Installing unknown-origin content clears it. Staging, ignoring or skipping an input does not advance it. Future player saves preserve the baseline. Existing legacy `player` rows with no revision remain protected; migration does not invent player edits.

`payload_digest` and input digests have different purposes. A payload proof covers the complete saved NBT and receipt authorization fields, excluding only the outer receipt's own digest. Input digests use the versioned `v1:<sha256>` canonical typed NBT encoding, with World Mirror's own provenance/receipt fields removed. Numeric tag types, primitive arrays and compound key ordering are defined by Format. A compressed Anvil slot fingerprint is only a local compare-and-swap check and cannot serve as the shared input digest.

### `update_sources`

Existing rules and their scopes are preserved. Lower numbers have higher priority. The columns remain `update_source TEXT PRIMARY KEY`, `priority INTEGER NOT NULL`, `apply_to_source TEXT NULL`, and `apply_to_dimension TEXT NULL`.

| Default source   | Priority |
| ---------------- | -------: |
| `player`         |        0 |
| `world_mirror`   |       10 |
| `replay_import`  |       10 |
| `game_events`    |       20 |
| `map_hp`         |       30 |
| `map_lp`         |       50 |
| `seed_generated` |      100 |

Seed-generated rows have timestamp zero and stay hidden from the map. Unknown or unreadable priority evidence does not authorize overwriting. This migration does not add player event hooks or enable automatic conflict decisions based on the new baseline fields.

### `conflict_rejections`

This table defines the storage/API contract for future persistent rejections. The current mod does not activate persistent ignore/deduplication behavior.

| Column                          | Type          | Meaning                                                                                      |
| ------------------------------- | ------------- | -------------------------------------------------------------------------------------------- |
| `source`, `dimension`, `x`, `y` | NOT NULL      | Existing namespace and coordinate scope                                                      |
| `previous_index`                | BLOB NOT NULL | Deterministic Format encoding of the full prior row, including an explicit absent-row marker |
| `local_digest`                  | TEXT NOT NULL | Local terrain proof at preview                                                               |
| `incoming_origin`               | TEXT NOT NULL | Logical input world                                                                          |
| `incoming_source`               | TEXT NOT NULL | Acquisition method                                                                           |
| `incoming_digest`               | TEXT NOT NULL | Canonical input digest                                                                       |

All columns participate in uniqueness. A missing local terrain uses a fixed empty-string SQL sentinel, distinct from every valid digest. Capture time is deliberately excluded. There is no foreign key to `chunks`: protected generated terrain can lack an index row. Unknown legacy input identity cannot produce a trustworthy persistent rejection.

## Capture receipt schema 2

The attachment key remains `fabric:attachments/worldmirror:capture_receipt` for saved-data compatibility. Native adaptation is owned by `ChunkCaptureReceipt`; portable encoding and validation live in Format.

```text
schema: 2
node, namespace, dimension, x, z
source, time, digest
player_revision?
input?: { origin, source, time, digest }
approved_before?: {
  index_present, index?
  terrain_present, terrain_digest?
}
```

Scope is checked against the actual mirror metadata, dimension and Anvil coordinates. Player receipts require a valid UUID revision; other sources forbid it. `input` is frozen before biome, inventory, block-entity and blending transforms. The outer proof covers scope, input and approval fields. `completed_at` is not part of the pre-write receipt.

`approved_before` is attached only after an explicit decision using the user's frozen preview. An installed receipt can then prove a verified write whose SQLite publication was interrupted. Recovery compares the complete old index row and current terrain; a third state requires another review. Candidate deletion is conditional on the verified incoming snapshot. Bulk reads retain the existing 32 MiB bound.

No-schema receipts retain their historical proof algorithm through `legacy.LegacyCaptureReceipt`. Unknown or malformed schemas are errors, never a reason to try the legacy decoder. Legacy receipts do not contain a raw-input baseline, so recovery leaves the baseline unknown.

## APIs and integration

Format **0.2.0** introduced the expanded `ChunkRecord`, `ChunkUpdate`, `CaptureReceipt`, `Assessment` and verified publication contracts. JVM clients compiled against 0.1.x must rebuild against 0.2.1. The current API has no compatibility constructors or aliases. Saved data remains readable through explicit legacy readers. Mod and Toolkit both use the shared record directly.

`publishVerified(dimension, expectedRows, savedRows)` compares every complete prior row, including NULL values; an absent expected row requires the current row to be absent. It returns coordinates that failed comparison. The caller must already have verified native terrain under the save lease. A batch is one SQLite transaction; callers acknowledge successful coordinates and retain the returned comparison failures. A present saved coordinate with a NULL row removes a verified obsolete claim. Legacy imports express unknown provenance and cannot authorize replacing player content.

Manual approvals use `preview(target, dimension, coordinates)` followed by `resolve(target, dimension, reviewed, overwrite)`. Results distinguish applied, kept local, changed since preview and retry. The UI submits the preview the user actually reviewed. A retry first reconciles installed receipts and the index, avoiding repeated terrain writes after an index failure.

Immediate and deferred captures share the same compatible block-entity preparation, using only their frozen container observations. A deferred candidate stores that complete prepared result; approval installs the frozen candidate rather than consulting later live inventory data. Existing stored candidates retain their frozen contents. Before replacing any candidates in a batch, staging checks every final payload against the same 32 MiB bound used by review.

The shared chunk map can select a saved target and dimension independently of a live source connection. Viewing a target grants no write authority: the currently opened save remains unavailable for approval, and previews and submissions still acquire its native save lease and revalidate the frozen evidence.

For ReplayMod imports use Toolkit **0.1.4** or later with metadata schema 3. Toolkit previews and replans under the native save lock, then verifies files before committing full index records. Its slot fingerprint remains separate from shared NBT digests. Older saves must first complete the mod's paired storage migration.

## Terrain evidence and offline recovery

Format 0.2.1 retains metadata 3, index 1, receipt 2, input digest v1 and the existing row codec. World generation asset revision 4 is independent of every storage version. An approved void asset refresh advances the target data version and global asset revision after staged verification. It does not start a new seed batch or advance a cleanup revision. A cleanup revision is interpreted only within its generation mode. A newer cleanup revision blocks both a managed refresh and a seed operation.

The v1 input hash keeps its released capital-`Status` rule for tickless LastUpdate and its exclusion of the historical replay envelope. Payload verification still includes all installed fields except the self-referential digest. A newer equivalent observation can therefore have a different input hash from the installed receipt. Schema-one seed terrain hashes do not cover `noise_biomes`. Both hosts decline to authorize replacement from such a baseline when that container is present.

Toolkit recovery works in a new copy with a reviewed fingerprint. It rechecks the selected replay observations and files, verifies the newly sealed payloads by reading them back and conditionally publishes matching index rows. It keeps the observation time and existing input evidence. Missing historical baselines stay unknown. Estimated sections are recorded separately in the repair report. Neither replay restoration nor distant-terrain inspection is a metadata migration.

## Migration and recovery

1. Acquire the native save and database replacement leases; recover existing file transactions.
2. Checkpoint a historical WAL and obtain a consistent SQLite snapshot, including committed WAL rows.
3. In staging, migrate index version 0 to 1, preserving rows, namespace and priority rules. New fields start as NULL; create the rejection table.
4. Stage metadata schema 3 and publish metadata plus the closed database through the same existing `FileTransaction`, retaining paired backups.
5. Verify both versions and required schema before allowing writes.

Schema 0/1 metadata continues through the existing legacy upgrader. Schema 2 is explicitly migratable, including seeded mirrors. Current metadata with a missing/old index is an error requiring recovery, not permission to create an empty database. Read-only legacy queries project absent new columns as NULL and never execute DDL. New saves create their index explicitly before publishing current metadata.

Migration does not scan or rewrite all MCA files or pending candidates, and does not infer edits or input baselines from old timestamps. A rollback restores the matching backup pair; changing a version number alone is not a downgrade procedure. File transactions provide restart recovery under the save lease, not simultaneous multi-file visibility or an extra hardware power-loss guarantee.

Seed biome, blending and lighting transforms reseal changed payloads and replace their matching complete index records in the same file transaction. They preserve accepted input observations and edit UUIDs, clear the obsolete install approval, and leave completion time unknown. Equivalence reuse keeps the actual saved receipt and payload proof while the authoritative index may advance the accepted observation; `CaptureReceipt.represents` validates that relationship.

The existing native seed index is reconciled after storage flush through the open native reader. Vanilla can leave the final sector unpadded until close, so a strict offline reader is used only after close. Incomplete writes remain uncertain until that independent closed-file check; successful reads cannot clear their uncertainty. Observations remain bound to the integrated-server session that created them.
