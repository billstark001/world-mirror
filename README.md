# World Mirror

**Version:** 0.6.2 · **Minecraft:** 1.21.11, 26.1.2, 26.2, 26.3, 26.4, 26.4.1 · **Loader:** Fabric

A client-side Fabric mod that mirrors the world you are playing on a multiplayer server — or even a singleplayer world — into a standard local save. As you explore, the mod captures client-visible chunk terrain, block entities, best-effort entity snapshots, and opened container contents. Choose the `Saves Folder` output mode to make the mirror appear directly in Minecraft's singleplayer world list.

---

## Features

| Feature                                | Description                                                                                                                                                                                                                                                                                                                                                              |
| -------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| **Persistent download session**        | Press **U** to start or stop a download session. Chunks received from the server are recorded automatically while the session is active.                                                                                                                                                                                                                                 |
| **Stable and adaptive pipelines**      | Hardened periodic sync remains the default. An opt-in adaptive mode reacts to coalesced chunk changes with bounded durability latency. Both use main-thread capture budgets and low-memory, one-region-at-a-time background writes.                                                                                                                                      |
| **Timestamp- and source-aware writes** | SQLite records successful per-chunk write times and source priorities. Older snapshots and updates outranked by a third-party source are skipped.                                                                                                                                                                                                                        |
| **Multi-dimension support**            | Overworld, Nether, End, and custom dimensions are exported using the save layout required by the selected Minecraft version.                                                                                                                                                                                                                                             |
| **Entity capture**                     | Vanilla-serialized, client-visible non-player entities and passenger trees are merged into per-dimension entity region files. Versioned partial/complete observations reconcile UUID moves and safe despawns without erasing last-known data from unloaded chunks.                                                                                                       |
| **Container tracking**                 | The mod intercepts inventory packets when you open a chest, barrel, hopper, furnace, or any other container and saves the item stacks. They are merged into the block entity NBT on export. Double chests are handled correctly (each half is saved to its own position).                                                                                                |
| **Block entity data**                  | Signs (text), beacons (effects), banners (patterns), player heads (owner), lecterns (stored book), and all other block entities whose data the server sends to the client are persisted through Minecraft's chunk serialization path.                                                                                                                                    |
| **World–mirror mapping**               | Each mirror save records one upstream world. World Mirror scans both save roots and keeps the graph, default download targets, and endpoint rules in `config/worldmirror/world-graph.json`.                                                                                                                                                                              |
| **Per-world settings**                 | World Location and conflict strategy can be overridden per world. Time, weather, and difficulty can also be copied manually from the current source world.                                                                                                                                                                                                               |
| **Conflict resolution**                | Three built-in strategies for chunks that already exist on disk: _Overwrite_ (default), _Ignore_ (keep local), and _Manual_ (save the server chunk to `conflict_chunks/` in MCA format for later review).                                                                                                                                                                |
| **Built-in Chunk Map**                 | Full-screen draggable and zoomable map of recorded chunks. Shared spatial buckets keep large views responsive. Base colors show freshness/source; markers highlight failed or partial exports and unresolved conflicts. Hover for full export details.                                                                                                                   |
| **In-world Chunk Overlay**             | Toggleable in-world chunk boxes make coverage easy to follow while exploring. Choose Session colors (yellow for queued captures, green for this session, blue for historical chunks and replay imports) or Map colors matching the built-in and Xaero maps. Adjustable render distance and fixed Y height (default 96) help find missed areas and confirm full coverage. |
| **Xaero's World Map Overlay**          | Optionally render the same status layer on Xaero's fullscreen map through Xaero World Map Bridge. Xaero's World Map and the bridge are both required for this integration.                                                                                                                                                                                               |
| **Export Nearby Region**               | Snapshot loaded terrain and visible non-player entities within a configurable radius (1–50 chunks) into a fresh singleplayer save, starting at your current position and dimension.                                                                                                                                                                                      |
| **Native status UI**                   | Press **I** to open the native Minecraft status screen. It retains download/export status, mirror information, per-world settings, safe mirror relocation, and conflict actions without a LibGui dependency.                                                                                                                                                             |
| **Diagnostics**                        | Storage failures and export outcomes are recorded in `latest.log`. Automatic and manual export failures produce merged chat/toast notices, with current health on the status screen. Optional performance logging adds pipeline, heap, and slow-region telemetry.                                                                                                        |
| **Cloth Config settings**              | Global settings are available from the status screen. Installing Mod Menu also exposes the same screen from the title-screen mod list.                                                                                                                                                                                                                                   |
| **Internationalisation**               | UI strings are translated into English (`en_us`), Simplified Chinese (`zh_cn`), Traditional Chinese (`zh_tw`), and Japanese (`ja_jp`).                                                                                                                                                                                                                                   |

---

## Keybindings

| Key   | Action                                                       |
| ----- | ------------------------------------------------------------ |
| **U** | Toggle download session on / off                             |
| **V** | Export cached data to disk immediately                       |
| **J** | Clear all cached chunks, entities, and containers            |
| **I** | Open the in-game status screen                               |
| **M** | Open the chunk map directly                                  |
| **K** | Toggle the in-world chunk overlay for the current world type |

All keybindings are rebindable in _Options → Controls → World Mirror_. Existing installations keep their saved bindings. Use the same menu to change an older binding that conflicts with a vanilla shortcut.

---

## In-Game Status Screen (I key)

![Status screen](assets/in-game-screen.png)

The status screen shows:

- **Source info** — type (singleplayer / server), source ID, local mirror folder name
- **Statistics** — total chunks cached across all dimensions and the age of the latest saved terrain capture
- **Live status** — download active/inactive, export running/idle
- **Action buttons** — Start/Stop Download, Export Now, Clear Data, **Export Nearby Region**
- **Conflicts tab** — count of stored conflict chunks, with _Overwrite All_ and _Discard All_ buttons, plus **Open Chunk Map** to review conflicts per-chunk
- **Per-world settings** — source save-location preferences and mirror conflict-strategy overrides stored in `world-graph.json`, plus manual time, weather, and difficulty sync actions; moving an existing mirror requires confirmation and is blocked while downloading or exporting
- **Integration status** — output path and Xaero World Map Bridge availability
- **Global Settings** — shortcut to the Cloth Config-generated settings screen

**Export Now** checks the target in the background. You can keep the status screen open through the export, including in singleplayer. If the target needs an upgrade or repair, World Mirror asks before writing.

**Export Nearby Region** lets you choose the new world's upstream or export an independent snapshot.

![Export Nearby Region configured to create an independent snapshot](assets/export-nearby-region.png)

---

## Built-in Chunk Map (M key)

![Built-in chunk map](assets/builtin-map.png)

Drag to pan, use the mouse wheel to zoom, and hover a cell to inspect its chunk coordinates, update age, and update source. The map reads an asynchronously refreshed, viewport-indexed status snapshot. The built-in map and Xaero layer use the same viewport-based aggregation, with a 6,000-cell budget for the built-in map and a configurable budget for Xaero. Bucket size stays stable while panning at a fixed zoom, and partial buckets use only coordinates inside the viewport. Both maps merge same-state runs and boundaries and reuse geometry until its inputs change. Clicking a conflicted chunk opens the **Overwrite / Discard / Cancel** dialog.

---

## Configuration

![World Mirror settings screen](assets/config-screen.png)

Click **Global Settings** on the in-game Settings tab or open the World Mirror configuration from Mod Menu. The title-screen gear in **World Mirror Routes** also opens global settings. The routing editor shows each mirror's upstream and lets you configure server addresses, stable IDs, and default mirrors. [World routing guide](docs/world-routing.md)

| Setting                                             | Values                                      | Default                    |
| --------------------------------------------------- | ------------------------------------------- | -------------------------- |
| World Location                                      | `Downloaded Worlds Folder` / `Saves Folder` | `Downloaded Worlds Folder` |
| New mirror time                                     | `Follow Current World` / `Morning`          | `Follow Current World`     |
| New mirror weather                                  | `Follow Current World` / `Clear`            | `Follow Current World`     |
| New mirror difficulty                               | `Follow Current World` / `Peaceful`         | `Follow Current World`     |
| Sync interval / adaptive maximum durability latency | 5–600 s                                     | 30 s                       |
| Download pipeline                                   | `Periodic` / `Adaptive`                     | `Periodic`                 |
| Conflict strategy                                   | `Overwrite` / `Ignore` / `Manual`           | `Overwrite`                |
| Maximum cached chunks                               | 0–12800; 0 disables the limit               | 0                          |
| Maximum cache distance                              | 0–64 chunks; 0 disables the limit           | 32                         |
| Maximum cache age                                   | 0–14400 s; 0 disables the limit             | 1800 s                     |
| Invalidate cache after export                       | `true` / `false`                            | `true`                     |
| Main-thread capture budget                          | 250–5000 µs/tick                            | 1500 µs/tick               |
| Adaptive dirty high watermark                       | 32–8192 chunks                              | 512 chunks                 |
| Adaptive high-watermark export cooldown             | 1–60 s                                      | 10 s                       |
| Maximum pending capture hints                       | 512–32768                                   | 8192                       |
| Performance diagnostic logging                      | `true` / `false`                            | `false`                    |
| Slow-region diagnostic threshold                    | 50–10000 ms                                 | 500 ms                     |
| Sparse-map cell threshold                           | 1–16 px                                     | 1 px                       |
| Chunk-map background                                | `Black` / `Transparent`                     | `Black`                    |
| Xaero overlay enabled                               | `true` / `false`                            | `true`                     |
| Xaero overlay refresh                               | 1–60 s                                      | 10 s                       |
| Xaero overlay max cells                             | 1000–50000                                  | 6000                       |
| In-world chunk overlay (source worlds)              | `true` / `false`                            | `false`                    |
| In-world chunk overlay (mirror worlds)              | `true` / `false`                            | `false`                    |
| Show in-world overlay while F1 hides the GUI        | `true` / `false`                            | `false`                    |
| In-world overlay distance                           | 8–16384 chunks, direct input                | 128 chunks                 |
| In-world overlay height                             | -64–319                                     | 96                         |
| In-world overlay colors                             | `Session` / `Map`                           | `Session`                  |
| Show same-status grid lines                         | `true` / `false`                            | `true`                     |
| In-world overlay opacity                            | 0–100% of original                          | 60%                        |
| On join / dimension change / server-world change    | `Start` / `Stop` / `Keep`                   | `Stop` / `Keep` / `Stop`   |
| Capture nearby before export                        | `true` / `false`                            | `true`                     |
| Capture nearby on stop                              | `true` / `false`                            | `false`                    |
| Export cached chunks on stop                        | `true` / `false`                            | `false`                    |

Configuration is persisted in `<.minecraft>/config/worldmirror.json`.

Cache age, distance, and count settings evict only data already saved successfully. Unsaved terrain stays available for retry and may exceed these retention limits while export or storage is failing. Clearing the cache with **J** explicitly discards live capture data. Queued or running exports retain their frozen snapshots and can still finish or retry.

### Optional Xaero integration

The Xaero overlay is an optional integration: World Mirror runs normally without Xaero's World Map or the bridge. To enable it, install a matching Minecraft-version build of [Xaero World Map Bridge](https://github.com/billstark001/xaero-world-map-bridge/releases) alongside [Xaero's World Map](https://modrinth.com/mod/xaeros-world-map). Use bridge 0.2.1 or newer for every supported Minecraft version; bridge 0.1.0 has an Xaero version upper bound. For Minecraft 26.3, use its 26.3 bridge artifact with a 26.3 build of Xaero's World Map 1.46.2 or newer. World Mirror's Chunk Map settings control whether and how often its layer is rendered. The bridge's own Mod Menu page controls exact mixin injection and the safe tail fallback; World Mirror only supplies the chunk-status layer through the bridge API.

The built-in map and Xaero overlay use the same live colours. Yellow means a chunk without a saved record is waiting for capture; yellow-green means a saved record already exists but a new capture is pending. Bright lime means a new in-memory capture is waiting to be saved, and light green means that an older saved record already exists while the new capture waits to be saved. After terrain and its index commit, chunks return to the green-to-blue capture-age gradient. Orange identifies sources other than `world_mirror` and `replay_import`, including registered third-party sources; it does not mean only an unknown source. Purple marks unresolved conflicts. A pending light update can also temporarily appear as waiting for capture.

Only the built-in chunk map adds export warning markers and conflict hints:

| Marker          | Export state                                   |
| --------------- | ---------------------------------------------- |
| Red cross       | All required writes failed                     |
| Red/green split | Partially saved, with unfinished work retained |
| Purple border   | Unresolved conflict                            |

Queued, writing, and successful exports have no corner glyphs. Hover a chunk for its full export state, separate terrain/entity results, and metadata status. These warnings preserve the base colors; a red accent remains during a retry until its previous failure is resolved, and purple conflict borders can coexist with failures. Cells smaller than eight GUI pixels use simple dots: red for failure, light red for partial failure, and purple for conflicts. Coarse buckets retain unresolved failures; zoom in to inspect individual chunks. Frozen work remains available after its live cache is cleared. Xaero and the in-world overlays keep their coverage colors and boundaries without export or conflict corner glyphs.

Export observations last for the current client process. Existing database rows prove historical terrain coverage, not entity completion, so reopening the client reports historical terrain without inferring entity completion. Map refreshes remain asynchronous. Stable views refresh changed live data at most every 0.5, 1, or 5 seconds as their chunk extent grows. Verified terrain exports and index repairs trigger a saved-status refresh for the affected world and source. Status readers use immutable region pages; an export updates only the changed pages. Observed chunk metadata still grows with the number of chunks seen during this client run, without retaining NBT.

Automatic and manual export failures produce merged chat and top-right toast notifications. Repeated notices for one source are limited to once per 30 seconds; escalation and recovery can arrive sooner, with at least two seconds between deliveries. The status screen keeps the current counts and failure stage visible. Partial failures log at WARN; blocked exports and index/metadata failures log at ERROR. Unfinished work remains available for retry.

![World Mirror overlay on Xaero's World Map](assets/xaero-map-overlay.png)

### In-world chunk overlay

Based on the original contribution by [@cev-api](https://github.com/cev-api) in [PR #14](https://github.com/billstark001/world-mirror/pull/14).

Both screenshots show the overlay from the same viewpoint in Minecraft 26.3, at 62% opacity with a 24-chunk radius. The first has the same-status interior grid enabled and the second has it disabled.

![In-world chunk overlay with interior grid](assets/world-overlay-0.5.0-inner-grid-on.png)

![In-world chunk overlay without interior grid](assets/world-overlay-0.5.0-inner-grid-off.png)

Enable **In-World Chunk Overlay** in the Chunk Map settings to draw one-block-high status boxes around the player. It makes coverage easy to read while you explore: gaps stand out immediately, so you can retrace missed areas instead of trying to remember which parts of the world you have already covered. Use it to systematically fill in the map and confirm that a route or region has full coverage before stopping a download session.

The boxes keep a consistent fill opacity from above and below. Water and clouds behind a box no longer paint over it. Solid terrain still hides boxes behind it.

The default **Session** colors show capture-session coverage:

- **Yellow** — capture or a pending light update is queued.
- **Green** — the chunk has been captured during the current download session.
- **Blue** — historical captured coverage, including older in-memory captures, or a replay import.

Session base colors describe coverage, including unsaved data. The independent export markers above distinguish write progress and results in both color modes.

Choose **Map** colors to use the capture-age gradient, source colors, and live capture/write queue colors described above for the built-in and Xaero maps.

Both world types have separate overlay switches, disabled by default. Press **K** while playing to toggle the switch for the current world type, or change either switch in the settings menu. The choices are saved across sessions. The overlay's render distance (8–16384 chunks, entered directly) and fixed Y height (default 96) are adjustable in the same settings group, so the boxes can be placed where they are easiest to see without obscuring gameplay. F1 hides the overlay with the rest of the GUI unless the separate F1 setting is enabled. Terrain above the selected Y height hides the overlay at that spot. At larger distances, adjacent chunks are grouped into larger tiles to keep the overlay responsive; use a shorter distance when checking individual chunks. The same-status grid switch shows boundaries within a single-colour area by default; turn it off to keep only the outer perimeter and changes in chunk status. At larger distances, grid lines follow the aggregated tiles. Opacity defaults to 60% of the original fill and outline strength and can be adjusted in the same settings group.

### World locations

Generated mirror names use one safe folder segment. A new output is reserved by mirror node ID before capture starts. The graph retains a configured default while its save is unavailable. Moving a mirror keeps its ID and uses the graph position to recover an interrupted move. If two folders carry the same ID, the last confirmed path keeps it. With no confirmed path, the order is `saves` first, then `downloaded_worlds`, with ties resolved by folder name. Other copies receive new IDs and keep their upstream edges.

The graph is rebuilt from the two save roots. Use **World Mirror Routes** to configure a server's default source and a world's default mirror. For a single connection, use **Choose Download Source** when prompted and **Choose mirror** in the Settings tab. The next start or one-shot export uses the saved defaults and conflict policy unless you selected a different target for that connection. [World routing guide](docs/world-routing.md)

![Worlds tab showing a local world and its two downstream mirrors](assets/world-relationship-graph.png)

Choose **World Seed** in a closed mirror's details to preview a seed change, removal, or border regeneration. [Mirror seed guide](docs/world-seeds.md)

| Mode                                 | Path                                                                         |
| ------------------------------------ | ---------------------------------------------------------------------------- |
| `Downloaded Worlds Folder` (default) | `<.minecraft>/downloaded_worlds/<mirror-name>/`                              |
| `Saves Folder`                       | `<.minecraft>/saves/<mirror-name>/` — immediately playable in the world list |

### Conflict strategies

| Strategy    | Behaviour                                                                                                                                                               |
| ----------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `Overwrite` | Incoming chunks that pass timestamp and source-priority checks replace the local copy                                                                                   |
| `Ignore`    | Local copy is kept; only new chunks are written                                                                                                                         |
| `Manual`    | Local copy is kept; the incoming server chunk is saved to `conflict_chunks/<dim>/r.X.Z.mca` for review. Use the Chunk Map or the Conflicts tab bulk buttons to resolve. |

Conflict storage uses the classic `region/`, `DIM-1/region/`, `DIM1/region/`, and `dimensions/<namespace>/<path>/region/` layout on every target. Oversized chunks may also have a matching `c.X.Z.mcc` file; keep it with its region file when copying pending conflicts. Overwrite reopens and verifies the applied chunks before removing their pending entries. A failed write or a newer incoming version remains pending for another review.

---

## Native saves and offline tools

World Mirror writes playable worlds with Minecraft’s native serializers and generation settings. A seed change affects vanilla world generation. It leaves third-party recording files and distant-terrain databases alone.

Use [World Mirror Toolkit](https://github.com/billstark001/world-mirror-toolkit) 0.1.4 for replay imports and offline recovery. Its `repair-replay` preview separates source-backed Nether repairs from optional estimates. Its `dh inspect`, `dh prepare` and `dh compare` commands diagnose stale distant terrain and compare an isolated rebuild. Preserve the original world before opening it in Minecraft as a resave can discard embedded replay data. Both tools share the [Format library](world-mirror-format/README.md) and follow the [module boundaries](CONTRIBUTING.md#module-responsibilities).

## Output Format

The exported world is a standard Minecraft save directory. These files are common to all supported targets:

```
downloaded_worlds/<mirror-name>/
├── level.dat                       ← Loadable world metadata
├── data/world_mirror.sqlite        ← Dirty-check and source-priority database
├── conflict_chunks/                ← Present when Manual conflicts are pending
├── resourcepacks/
└── worldmirror_meta.json           ← World Mirror metadata
```

Minecraft's dimension layout differs by target version:

| Target                               | Overworld                                 | Nether                                     | End                                     | Custom dimension                  |
| ------------------------------------ | ----------------------------------------- | ------------------------------------------ | --------------------------------------- | --------------------------------- |
| 1.21.11                              | `<world>/`                                | `<world>/DIM-1/`                           | `<world>/DIM1/`                         | `<world>/dimensions/<ns>/<path>/` |
| 26.1.2 / 26.2 / 26.3 / 26.4 / 26.4.1 | `<world>/dimensions/minecraft/overworld/` | `<world>/dimensions/minecraft/the_nether/` | `<world>/dimensions/minecraft/the_end/` | `<world>/dimensions/<ns>/<path>/` |

Each dimension directory contains the target version's `region/`, `entities/`, and `poi/` structure. World Mirror also creates the player-data and saved-data directories required by that version.

Minecraft 26.1.2, 26.2, 26.3, 26.4, and 26.4.1 also use `data/minecraft/world_clocks.dat`. World Mirror generates its payload through Minecraft's `PackedClockStates` codec and automatically repairs the exact extra `data.clocks` wrapper produced by World Mirror 0.4.0. Other clock payload shapes are left untouched.

World generation asset revision 4 is shared by all builds. Approve the backed-up refresh of older void mirrors before assigning a seed. Already seeded mirrors keep their native preset and generation batch.

World Mirror checks generator contents as well as metadata when opening a mirror or starting a download. A recognized obsolete generator can be backed up and repaired with explicit confirmation, even when its metadata already says it is current. Unreadable or unrecognized generator edits are preserved and require manual review; Minecraft's data-pack safe mode does not convert an obsolete inline generator. Repair retains captured chunks, player data, other dimensions, and valid customized generators. Repeating a completed repair does not create another backup.

`worldmirror_meta.json` fields:

| Field                       | Description                                                                                                                                                         |
| --------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `modVersion`                | Mod version that created / last updated the mirror                                                                                                                  |
| `format` / `metadataSchema` | Stable World Mirror marker and metadata-document schema                                                                                                             |
| `kind` / `role`             | A mirror or independent snapshot, with a role of download target or nearby export                                                                                   |
| `nodeId`                    | Stable save identity that survives a folder move                                                                                                                    |
| `parentNodeId`              | Direct upstream node for a mirror. An independent snapshot is a root.                                                                                               |
| `sourceId`                  | SQLite namespace for this save. Existing values are preserved during upgrade.                                                                                       |
| `lastSyncTime`              | Unix-millisecond capture timestamp of the newest successfully saved chunk. Existing values written by older versions as export completion times are left unchanged. |
| `generation`                | Generator mode and its worldgen, asset, and void-cleanup revisions                                                                                                  |

Per-chunk dirty-check metadata is stored in `data/world_mirror.sqlite`. During the graph upgrade, World Mirror backs up old metadata and a consistent index snapshot, then publishes metadata schema 3 and SQLite index version 1 together. It archives `mirrors.json` after publishing the graph. An open or otherwise unavailable save can be retried after it closes. Old local display names with uncertain ownership are retained as unresolved import records.

Configuration and metadata JSON are replaced using same-directory temporary files. A failed final metadata write leaves the export queued for retry. Compressed world-data files are staged and read back before replacement. The NBT writer rejects oversized strings and keys, and staged files are validated before they replace live files.

World-file mutations hold Minecraft's `session.lock` for the entire operation. Close the target mirror before exporting into it, applying conflicts, upgrading, or copying world settings. Conflict review uses the same chunk map online and offline. From the title screen, open **World Mirror Routes**, select a mirror, then choose **Open Chunk Map**; the original server need not be reachable. The saved-data view offers a dimension list, includes custom dimensions with pending captures, and starts near a pending chunk. The map keeps its selected save and dimension while another world is active. A save that is currently open remains read-only; exit it before deciding conflicts. The map explains unavailable actions and returns to the selected world details when closed.

Failed mirror exports retain only unfinished frozen revisions while the client is running, even after leaving the source world. The first retry waits 10 seconds, then the delay backs off exponentially to 15 minutes. A manual export wakes pending retries immediately. Terrain and entity updates preserve their own order within a mirror. An entity-only failure permits newer terrain to proceed, while a failed terrain revision must settle before later terrain writes to the same mirror. Other mirrors can proceed. Terrain is acknowledged after region verification and the SQLite commit. Entity acknowledgement requires separate UUID verification. Retried metadata saves retain the newest verified and indexed capture time.

A malformed file affects only work that depends on it. Optional saved-data repair failures leave the file untouched and allow independent terrain to save; damaged entity regions still block entity operations whose UUID uniqueness cannot be proved. Unavailable priority rules defer overwrites. Read failures are not treated as an empty database or a missing routing document. Invalid configuration is backed up before normalized settings are saved; an unknown conflict policy becomes Ignore.

Legacy zero-byte MCA placeholders are treated as empty when reading or writing terrain, entity, and conflict regions. Malformed nonempty regions still require validation before writes proceed.

NBT/JSON reads have finite budgets. Unchanged malformed NBT is not repeatedly decoded, and manual export retries validation. File failures outside chunk writes also produce coalesced local chat/toast notices.

Resource pressure preserves the download toggle and pending capture tasks. At 80% JVM heap use, a large unsaved backlog, or several retained retry bundles, capture runs with a smaller tick budget and defers optional entity refreshes and nearby export scans. Pressure also makes exports eligible every five seconds. Sustained 90% heap use with unsaved data, or 16,384 retained chunk revisions, pauses ordinary capture after two seconds; 97% heap use with unsaved data pauses it immediately. Packet hints, applied light updates, exports, and final capture before chunk unload continue during the pause. Shared live/frozen/in-flight terrain revisions and entity updates are counted once; these counts are scheduling signals, not byte budgets.

After heap use stays below 75%, retained revisions fall below 8,192, and fewer than four retry bundles remain for three seconds, full capture resumes automatically and rechecks loaded chunks. It can resume at a reduced budget after three seconds below 85% heap use with a low backlog, or after exports drain all retained data while heap use remains below 97%. A manual stop cancels automatic recovery. Light coalescing holds back only the affected chunk, so other terrain can still save. Status, chat, and toast messages distinguish reduced capture, resource pause, and recovery; state-change logs include heap, retained work, and queue counts. Resource pressure does not itself imply a file error or require repairing the output world.

Pending data and unload captures still use memory. A sustained storage failure can continue growing that data; no disk spool or crash-persistent capture queue exists.

Scheduling has one client-thread owner. The resource policy determines a mode, which becomes an explicit capture budget; the export scheduler selects queued work and periodic, adaptive, pressure, or retry requests. Ordinary capture uses recent capture cost to decide whether another chunk fits in the current tick. One synchronous capture can exceed the budget, and unload capture has its own timing. User capture intent is kept separate from those resource decisions. Elapsed-time deadlines use a monotonic clock, persisted capture times use wall time, and light windows use client ticks. The worker consumes frozen snapshots and returns completion receipts for the client thread to apply. Shutdown transfers the remaining queue to the worker for its final drain, without waiting for another client tick or interrupting an atomic write.

Unfinished mirror creation has a durable ownership reservation and resumes the same directory. Moving a world within the same filesystem holds native locks at both ends, validates both identities and the complete move plan, and journals the move. It rolls back if routing cannot be saved. The old empty root retains a reservation so moving back can reuse it. Interrupted file replacements recover under the native world lock before subsequent writes or opening through the mirror recovery flow; ambiguous or corrupt recovery evidence is retained for repair. Recovery never overwrites content that matches neither the original nor the planned replacement. Cleanup failures after a verified commit do not reverse it. These guarantees cover recoverable file operations, not simultaneous multi-file visibility or all hardware power-loss scenarios. Bulk conflict application uses bounded batches and removes incoming entries only after their copied data verifies. A damaged region location table is retained for repair rather than passed to a writer that could discard its invalid entries.

On client exit, the configured stop-time capture/export behavior runs first. The export worker finishes accepted writes and makes one final attempt at queued frozen work without interrupting region replacement. Failed revisions still block dependent updates in that final pass. The idle worker closes immediately; remaining failed snapshots are held only in memory and do not survive closing the client. Saves with a newer `metadataSchema` or another explicit `format` marker are left intact. The upgrader recognizes unversioned metadata with a known World Mirror signature.

---

## Entity Serialization

On the game thread, World Mirror uses Minecraft's vanilla entity serializer for each visible top-level non-player entity and its complete passenger tree. Versioned updates are kept independently from the terrain cache, then merged into per-dimension `entities/r.X.Z.mca` files with verified, recoverable region replacement, including external `.mcc` payloads. This covers common mobs, vehicles, paintings, item frames, armour stands, and dropped items on a best-effort basis.

Entity output is not a server-authoritative backup. Fields never sent to the client—such as AI internals and unopened villager trades—cannot be reconstructed. UUID indexing removes stale copies when an entity or passenger tree crosses chunk or region boundaries. Move-source removals affect only their original chunk, so a delayed cleanup cannot erase an entity already saved at its destination. A departing passenger is pruned from its old tree without discarding an otherwise unobserved vehicle. Complete observations can clear moved/despawned entities; partial observations only upsert what the client positively sees. Changes that revert while an older export is running retain a corrective revision. When a chunk unloads, its last known entities are preserved because a client-side mod cannot distinguish every unload from a server-side removal. Failed entity-region writes retain their exact revisions for retry, including a stop-time snapshot deferred behind an active export.

Older mirror entity trees missing a type ID can still be indexed and preserved when every node has a valid UUID. A fresh, valid observation replaces the old copy by UUID; World Mirror does not guess missing types or discard unindexable data. Newly captured entity trees still require valid type IDs and UUIDs.

When several capture sessions stop while an export is busy, each frozen world snapshot receives a separate export pass. Captures queued in the newly opened world do not delay an already frozen pass from the previous world.

---

## Block Entity Serialization

Block entities are serialized through Minecraft's chunk saving path (`getBlockEntityNbtForSaving` / `SerializableChunkData`):

- **Signs / Hanging signs** — front and back text, waxed and glow-ink flags
- **Beacons** — primary and secondary effect IDs
- **Banners** — all pattern layers
- **Player heads / Skulls** — owner profile
- **Lecterns** — stored book item
- **All other block entities** — any state the server sends to the client

Container inventories (chests, barrels, hoppers, furnaces, etc.) are handled separately by the `ContainerTracker`, which intercepts inventory packets when the player opens each container during the session. Previously captured non-empty container item data is preserved when later client block-entity snapshots are empty, and default GUI titles such as `container.chest` are not persisted as custom names. Literal names such as `Chest` and styled or extended translated names are retained. Inventory capture is tied to the opened client world and block-entity type, so a stale chest overlay is not applied to a furnace later placed at the same position. Ender-chest inventories belong to the player and are not saved into world blocks. An explicit block update can capture the removal of a chunk's final block. These confirmed empty captures replace saved terrain without restoring old block entities. Ordinary all-air observations remain excluded because they may be server placeholders. Queued block changes are completed before an explicit stop.

Initial and overflow-recovery scans resume from a cursor as queue space becomes available. A scan larger than the configured hint capacity does not repeatedly restart from the same corner. Authoritative changes in loaded chunks retain their capture intent under queue pressure and when coalesced with ordinary load hints.

---

## Capture Limits

World Mirror is client-side and cannot reconstruct data the server never sends. In particular:

- unopened container inventories, server-only entity fields, structure metadata, and server datapack definitions may be absent;
- entities in unloaded chunks retain their last client-known state until that chunk is observed loaded again;
- light-only, block, block-entity, biome, container, load, and unload changes are coalesced into bounded capture work; data the server never sends is still unavailable;
- uncaptured chunks remain void by default, or generate from an assigned mirror seed; the generated save's climate and dimension metadata can differ from the source world ([issue #5](https://github.com/billstark001/world-mirror/issues/5)).

Sources are identified through the world graph and the configured endpoint or stable ID policy. Multiple logical worlds behind one address need distinct bindings or an explicit source choice. Local save identities survive renaming and moving. See the [world routing guide](docs/world-routing.md).

---

## Installation

On Minecraft 26.4 and 26.4.1, use the same `+26.4-fabric.jar` file. Install Fabric API and optional integrations for your running Minecraft version. For all other versions, use the matching World Mirror file.

| Minecraft | Java        |
| --------- | ----------- |
| 1.21.11   | 21 or newer |
| 26.1.2    | 25 or newer |
| 26.2      | 25 or newer |
| 26.3      | 25 or newer |
| 26.4      | 25 or newer |
| 26.4.1    | 25 or newer |

1. Install [Fabric Loader](https://fabricmc.net/use/) 0.20.1 or newer.
2. Install the matching [Fabric API](https://modrinth.com/mod/fabric-api).
3. Put the World Mirror JAR for your Minecraft version in `mods/`.
4. _(Optional)_ Install [Mod Menu](https://modrinth.com/mod/modmenu) for a title-screen settings entry.
5. _(Optional)_ For the Xaero overlay, install a Minecraft-matched [Xaero's World Map](https://modrinth.com/mod/xaeros-world-map) and [Xaero World Map Bridge](https://github.com/billstark001/xaero-world-map-bridge/releases). Use bridge 0.2.1 or newer for the exact Minecraft version. For Minecraft 26.3, use a 26.3 build of Xaero 1.46.2 or newer. For Minecraft 26.4.1, use the dedicated 26.4.1 Bridge and Xaero 1.47.5 or newer.

Cloth Config and SQLite JDBC are bundled in the World Mirror JAR. LibGui is not used and does not need to be installed.

---

## Typical Usage

Continuous recording requires an active download session, started with **U** or a lifecycle setting. Manual **V** exports can also run without a session. The normal workflow is:

1. Join the source world and press **U once**. Confirm that the action bar says World Mirror is active.
2. Explore the areas you want to retain. Open each container whose inventory matters; unopened inventories are not sent to the client.
3. Leave the session active while exploring. Periodic writes changed chunks on the configured interval; pressing **V** is optional and requests an immediate final pass. Automatic periodic passes do not rescan a 17×17 area.
4. Press **U** to stop. If “Export cached chunks on stop” is disabled (the default), use **V before stopping** when you want a final pass immediately.
5. The default output is `<.minecraft>/downloaded_worlds/`, which Minecraft does not list as a singleplayer save. Select **Saves Folder** before downloading if it should appear directly in the world list.

Changing the download pipeline while a session is active is intentionally safe: the new choice applies the next time the session starts. Export requests remain serialized, and every offline writer acquires the target save's session lock.

### Collecting a performance log

If stutter returns, enable **Performance → Performance Diagnostic Logging**, reproduce it for at least 30 seconds, then attach `latest.log` and the World Mirror config. Lines marked `[perf]` first record the complete global and current-world configuration, then report the active pipeline, cache/dirty counts, capture queue age, coalesced and dropped hints, main-thread capture time, export duration, slow region files, failures, and heap usage. Disable the switch afterward; it is designed to be low-frequency but is not needed during normal play.

Use the `[perf]` counters `gcCollectors`, `gcCountDelta` and `gcTimeMsDelta` alongside `captureTickP99Us`, `wmTickP99Us`, `lastExportMs` and slow-region logs to separate garbage collection pauses from capture or disk work.

### Quick export (no session)

Press **V** at any time to trigger an immediate export, even when no download session is active. With the default lifecycle settings, the mod first queues a small loaded area around the player for capture.

### Starting fresh

Press **J** to clear the in-memory chunk, entity, and container caches. This does not delete or reset any mirror data already written to disk. Previously frozen exports remain queued and can still write or retry; clearing live caches does not cancel them.

---

## Building

Maintainers should read [CONTRIBUTING.md](CONTRIBUTING.md), especially the project-wide logging policy and file-failure recovery rules.

```bash
./gradlew buildAll
```

Gradle builds five Fabric JARs for six Minecraft runtimes. The 26.4.1 project runs the 26.4 binary against its own Minecraft and Fabric API versions. It does not produce another World Mirror JAR. The other targets each produce their own file in `versions/fabric-*/build/libs`.

Each runtime pins its own published Xaero World Map Bridge coordinate and SHA-256 in `gradle/targets.gradle`. Run `./gradlew verifyBridgeMatrix` when changing those pins. Compilation, tests and IDEA synchronization verify the original artifact from Modrinth Maven. Offline builds require the dependencies to be cached.

### Source and target layout

`gradle/targets.gradle` is the single matrix for Minecraft versions, dependencies, Java levels, preprocessor values, and upgrade-test fixtures. Settings generates the `versions/fabric-<minecraft>` projects; they need no checked-in build scripts or source copies. Root source is split into:

- `src/main/java` and `src/main/resources` hold shared models, storage, native save paths, and assets.
- `src/client/java` holds client behavior and Minecraft client API adapters. The map and its overlays live in `ui.map`.
- `src/fabric/java` and `src/fabric/resources` supply client entrypoints, mod metadata, and Mixin configuration.

Loom compiles `main` against common Minecraft classes and compiles the client and Fabric directories together against the client classpath. It packages both outputs in the same mod JAR.

- `src/test/java`: game-dependent regressions compiled and run on each target.

Manifold resolves `#if MC_VERSION` branches inside javac. The value is `major * 10000 + minor * 100 + patch`: 12111, 260102, 260200, 260300, 260400, and 260401 for the current runtimes. The 26.4.1 tests use 260401 while the mod under test is still compiled with 260400. The processor is a build dependency and is not bundled or required at runtime. Use the Manifold IDE plugin for directive-aware editing and delegate compilation to Gradle. Published source JARs contain the selected target's resolved branches, preserving debug line positions; the 1.21.11 sources are then remapped by Loom, just as before.

### Release and compatibility checks

`./gradlew releaseChecks` runs the target tests, verifies entrypoints, Mixins, runtime metadata, bundled dependencies and bytecode, and collects only distributable JARs in `build/distributions`. `writeTargetManifest` lists every binary and its supported `gameVersions` in `build/target-manifest.json`, even when a build is filtered. See [Releasing](docs/RELEASING.md) for the upload procedures.

The following commands check and stage only the 26.4 binary. Tests run on both 26.4 and 26.4.1, including migration of the 26.2 fixture.

```powershell
.\gradlew.bat releaseChecks "-PreleaseTargets=fabric-26.4"
.\scripts\build-modrinth.ps1 -ReleaseTargets fabric-26.4 -SkipBuild
```

Omit `-ReleaseTargets` to stage every file. Omit `-SkipBuild` to build and verify before copying into `build/modrinth`.

To exercise a single JAR on both runtimes, run the following client tests sequentially. Pass an absolute `-PworldMirrorSmokeJar=<path>` to each invocation to test an existing release file. Otherwise both tests use the output of the 26.4 JAR task. Add `-PxaeroIntegration=true` to include the pinned map and bridge. Tests run in new directories under `build/compatibility`.

```bash
./gradlew :versions:fabric-26.4:runClientGameTest
./gradlew :versions:fabric-26.4.1:runClientGameTest
```

Each test checks the actual Minecraft runtime and JAR origin, enters a temporary world, opens the status screen, exports nearby terrain, checks its SQLite index and reopens the save. Pass `-PworldMirrorTestEntity=true` to add a visible pig to the test world. Compare the SHA-256 printed by both runs before extending a published version.

The original 0.6.1 file can fail an export when there are no visible non-player entities on either version. Version 0.6.2 includes the fix. Test the original binary separately from a build that includes the fix.

### Development run configurations

Gradle generates a separate IntelliJ IDEA client run configuration for every supported Minecraft target. Each target uses its own `run/fabric-<minecraft>/` directory, module, Loom launch file, and Java runtime. Minecraft 1.21.11 uses Java 21; Minecraft 26.x uses Java 25.

The helper places the matching Xaero World Map JAR in that target's `run/fabric-<minecraft>/mods` directory and keeps other downloaded versions disabled. Select the target explicitly:

```powershell
.\scripts\Get-LatestXaerosWorldMap.ps1 -MinecraftVersion 26.3
```

The bridge is compile-only by default. Enable its matching, development-only runtime artifact with `-PxaeroIntegration=true`; install the matching World Map in the target's `mods` directory using the helper above. For example:

```powershell
.\gradlew.bat :versions:fabric-26.3:runClient -PxaeroIntegration=true
.\gradlew.bat syncIdeaRunConfigurations -PxaeroIntegration=true
```

For IDEA, also set `xaeroIntegration=true` in your local Gradle properties and reload Gradle so the module runtime classpath includes the bridge. Remove that local setting and reload Gradle to return to the default configuration. This does not bundle the bridge in the published mod or make Xaero mandatory for players.

For a World Mirror-only startup smoke test, use an empty, separate run directory:

```powershell
.\gradlew.bat :versions:fabric-26.3:runClient "-PworldMirrorRunDir=build/smoke/26.3"
```

Leave `xaeroIntegration` unset and keep that directory's `mods` folder empty. Repeat for all supported targets. This verifies actual absence of Xaero and the bridge, separately from integration testing. `worldMirrorRunDir` also applies to generated IDEA clients.

Reloading the Gradle project refreshes the configurations automatically. They can also be rebuilt from a terminal:

```powershell
.\gradlew.bat syncIdeaRunConfigurations
```

Before regeneration, this removes the old generated configurations, including entries belonging to deleted targets. When adding or removing a Minecraft target:

1. Update `gradle/targets.gradle`, including the numeric preprocessor version.
2. Adjust API branches, pin the matching published bridge artifact's SHA-256, and update the supported-version documentation.
3. Run `collectArtifacts` and the relevant client smoke checks.
4. Reload the Gradle project, or run `syncIdeaRunConfigurations`.

Settings, builds, distribution scripts, and release matrices derive their target list from the same manifest; no per-target build scripts or workflow lists need copying.

---

## Implementation Notes

Contributor-facing architecture, durability, logging, and file-recovery guidance lives in [CONTRIBUTING.md](CONTRIBUTING.md). Current saves use metadata schema 3, SQLite index version 1 and scoped capture receipts version 2. Open older mirrors in World Mirror to upgrade metadata and the index together. Keep their paired backup for rollback. The [persistence contract](DATABASE.md) covers storage versions, write durability, recovery and integration with external tools.

## License

MIT
