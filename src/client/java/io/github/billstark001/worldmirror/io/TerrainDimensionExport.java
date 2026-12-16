package io.github.billstark001.worldmirror.io;

import io.github.billstark001.worldmirror.conflict.ConflictContext;
import io.github.billstark001.worldmirror.conflict.ConflictResolver;
import io.github.billstark001.worldmirror.conflict.ConflictResolver.Decision;
import io.github.billstark001.worldmirror.core.ChunkListener;
import io.github.billstark001.worldmirror.download.ChunkDatabase;
import io.github.billstark001.worldmirror.download.SeedTerrainBiomes;
import io.github.billstark001.worldmirror.download.SeedTerrainBlending;
import io.github.billstark001.worldmirror.download.WorldMetadata;
import io.github.billstark001.worldmirror.format.ChunkIndexStore;
import io.github.billstark001.worldmirror.format.ChunkUpdate;
import io.github.billstark001.worldmirror.format.ChunkUpdatePolicy.Action;
import io.github.billstark001.worldmirror.format.ChunkUpdatePolicy.Destination;
import io.github.billstark001.worldmirror.format.ChunkUpdatePolicy.Assessment;
import io.github.billstark001.worldmirror.format.ChunkUpdatePolicy.Reason;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.format.ChunkUpdatePolicy.WritePolicy;
import io.github.billstark001.worldmirror.format.ChunkUpdatePolicy;
import io.github.billstark001.worldmirror.format.SeedTerrainDigest;
import io.github.billstark001.worldmirror.io.AnvilReader.RegionCoordinates;
import io.github.billstark001.worldmirror.io.ChunkExporter.WriteStamp;
import io.github.billstark001.worldmirror.merge.RegionMerge;
import io.github.billstark001.worldmirror.util.FileProof;
import io.github.billstark001.worldmirror.util.WMLogger;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// Writes and verifies one dimension under the exporter's world lease.
final class TerrainDimensionExport {
    record Result(Map<ChunkPos, WriteStamp> written, Map<ChunkPos, WriteStamp> settledWithoutWrite,
            Set<ChunkPos> unreadableChunks, boolean successful, long databaseLookupNs, long materializeNs,
            long chunkReadNs, long resolveMergeWriteNs, long flushNs, long verificationNs,
            long recoveredCaptureTime, boolean recoveredIndex, int pendingConflicts) {}

    record StagedChunk(WriteStamp stamp, byte[] digest) {}

    private static final class StagedRegion {
        final Map<ChunkPos, StagedChunk> chunks = new HashMap<>();
        final Map<ChunkPos, WriteStamp> reused = new HashMap<>();
        boolean failed, invalidHeader;
        final TerrainConflicts conflicts = new TerrainConflicts();
    }

    private static final class TerrainTimings {
        long databaseLookupNs;
        long materializeNs;
        long chunkReadNs;
        long resolveMergeWriteNs;
        long flushNs;
        long verificationNs;
        long recoveredCaptureTime;
        boolean recoveredIndex;
    }

    private final Path worldFolder, regionDir;
    private final ResourceKey<Level> dimension;
    private final String dimensionId;
    private final Map<ChunkPos, ChunkListener.CapturedChunk> captures;
    private final Map<ResourceKey<Level>, Map<BlockPos, CompoundTag>> containers;
    private final ConflictResolver resolver;
    private final ChunkDatabase db;
    private final ChunkListener.DirtySnapshot snapshot;
    private final WorldMetadata metadata;
    private final TerrainIndexRecovery recovery;
    private final boolean seeded, blend;

    private final Map<ChunkPos, WriteStamp> written = new HashMap<>();
    private final Map<ChunkPos, WriteStamp> settled = new HashMap<>();
    private final Map<ChunkPos, WriteStamp> savedConflicts = new HashMap<>();
    private final Set<ChunkPos> unreadable = new HashSet<>();
    private final TerrainTimings timings = new TerrainTimings();
    private final Map<RegionCoordinates, Set<ChunkPos>> occupancy = new HashMap<>();
    private Map<String, Integer> sourcePriorities;

    TerrainDimensionExport(Path worldFolder, Path regionDir, ResourceKey<Level> dimension,
            Map<ChunkPos, ChunkListener.CapturedChunk> captures,
            Map<ResourceKey<Level>, Map<BlockPos, CompoundTag>> containers, ConflictResolver resolver,
            ChunkDatabase db, ChunkListener.DirtySnapshot snapshot, WorldMetadata metadata) {
        this.worldFolder = worldFolder;
        this.regionDir = regionDir;
        this.dimension = dimension;
        dimensionId = dimension.identifier().toString();
        this.captures = captures;
        this.containers = containers;
        this.resolver = resolver;
        this.db = db;
        this.snapshot = snapshot;
        this.metadata = metadata;
        recovery = new TerrainIndexRecovery(db, metadata, dimensionId);
        seeded = metadata != null && metadata.generation.mode() == WorldMetadata.GenerationMode.SEEDED;
        blend = seeded && metadata.generation.blendTerrain() && dimension.equals(Level.OVERWORLD);
    }

    Result write(ExportProgress progress, long slowRegionThresholdMs) {
        Map<RegionCoordinates, List<Map.Entry<ChunkPos, ChunkListener.CapturedChunk>>> chunksByRegion =
                new HashMap<>();
        for (var entry : captures.entrySet()) {
            ChunkPos pos = entry.getKey();
            chunksByRegion
                    .computeIfAbsent(new RegionCoordinates(pos.getRegionX(), pos.getRegionZ()),
                            ignored -> new ArrayList<>())
                    .add(entry);
        }
        boolean successful = true;
        for (var entry : chunksByRegion.entrySet()) {
            progress.start(ExportProgress.Part.TERRAIN, dimension,
                    entry.getValue().stream().map(Map.Entry::getKey).toList());
            successful &= new RegionWrite(entry.getKey(), entry.getValue()).write(slowRegionThresholdMs);
        }
        settled.putAll(savedConflicts);
        return new Result(written, settled, Set.copyOf(unreadable), successful, timings.databaseLookupNs,
                timings.materializeNs, timings.chunkReadNs, timings.resolveMergeWriteNs, timings.flushNs,
                timings.verificationNs, timings.recoveredCaptureTime, timings.recoveredIndex,
                savedConflicts.size());
    }

    private final class RegionWrite {
        private final RegionCoordinates coordinates;
        private final List<Map.Entry<ChunkPos, ChunkListener.CapturedChunk>> entries;
        private final Path file;
        private final RegionStorageInfo storageInfo =
                new RegionStorageInfo("world_mirror", dimension, "chunk");
        private final StagedRegion staged = new StagedRegion();
        private final Map<ChunkPos, Assessment> assessments = new HashMap<>();
        private final Map<ChunkPos, ChunkRecord> claims = new HashMap<>();
        private RegionFile writer;

        RegionWrite(RegionCoordinates coordinates,
                List<Map.Entry<ChunkPos, ChunkListener.CapturedChunk>> entries) {
            this.coordinates = coordinates;
            this.entries = entries;
            file = regionDir.resolve("r." + coordinates.x() + "." + coordinates.z() + ".mca");
        }

        boolean write(long slowRegionThresholdMs) {
            synchronized (McaWriteSupport.lockFor(file)) {
                long started = System.nanoTime();
                try {
                    FileProof.requirePlainPath(worldFolder, file);
                    var verified = RegionMerge.writeVerified(this::stage, this::verify);
                    if (staged.invalidHeader)
                        return false;
                    if (!verified.regionUsable())
                        entries.forEach(entry -> unreadable.add(entry.getKey()));
                    unreadable.addAll(verified.unreadable());
                    unreadable.removeAll(verified.written().keySet());
                    boolean reuseVerified = verified.regionUsable() && verifyReuseAfterFailedWrites();
                    for (var entry : entries)
                        if (unreadable.contains(entry.getKey()))
                            settled.remove(entry.getKey());
                    verified.written().forEach(
                            (pos, chunk)
                                    -> written.put(pos, chunk.stamp().verified(System.currentTimeMillis())));
                    if (!verified.complete()) {
                        WMLogger.warn("Region durability verification failed file=" + file + " verified="
                                + verified.written().size() + " failed=" + verified.unreadable().size()
                                + "; failed chunks retained for retry");
                    }
                    return !staged.failed && verified.complete() && reuseVerified;
                } catch (Exception e) {
                    entries.forEach(entry -> settled.remove(entry.getKey()));
                    entries.forEach(entry -> written.remove(entry.getKey()));
                    WMLogger.warn(
                            "Region write failed file=" + file + " retainedChunks=" + entries.size(), e);
                    return false;
                } finally {
                    long elapsed = (System.nanoTime() - started) / 1_000_000L;
                    if (slowRegionThresholdMs >= 0 && elapsed >= slowRegionThresholdMs)
                        WMLogger.info("[perf] slowRegion kind=chunk dimension=" + dimensionId
                                + " file=" + file.getFileName() + " candidates=" + entries.size()
                                + " written=" + staged.chunks.size() + " elapsedMs=" + elapsed);
                }
            }
        }

        private void loadIndexClaims() throws SQLException {
            long started = System.nanoTime();
            for (var row : db.queryRegion(dimensionId, coordinates.x(), coordinates.z())) {
                var pos = new ChunkPos(row.x(), row.z());
                if (captures.containsKey(pos))
                    claims.put(pos, row);
            }
            for (var entry : entries) {
                var pos = entry.getKey();
                var row = claims.get(pos);
                if (row == null)
                    continue;
                if (sourcePriorities == null)
                    sourcePriorities = db.sourcePriorities(dimensionId);
                assessments.put(pos,
                        ChunkUpdatePolicy.assess(observation(pos, entry.getValue()), row, sourcePriorities));
            }
            timings.databaseLookupNs += System.nanoTime() - started;
        }

        private boolean verifyReuseAfterFailedWrites() throws IOException {
            // RegionMerge skips reopening if nothing was staged. A stream may still have
            // touched the header before failing, so validate it before indexing reused entries.
            if (writer != null && staged.chunks.isEmpty()) {
                var after = RegionFileIntegrity.inspect(file, coordinates.x(), coordinates.z());
                if (!after.usable()) {
                    entries.forEach(entry -> unreadable.add(entry.getKey()));
                    return false;
                }
                unreadable.addAll(after.invalidChunks());
            }
            staged.reused.forEach((pos, stamp) -> {
                if (!unreadable.contains(pos))
                    written.put(pos, stamp.verified(System.currentTimeMillis()));
            });
            return true;
        }

        private ChunkUpdate observation(ChunkPos pos, ChunkListener.CapturedChunk capture) {
            var coordinate =
                    new ChunkIndexStore.ChunkCoordinate(pos.getRegionX() * 32 + pos.getRegionLocalX(),
                            pos.getRegionZ() * 32 + pos.getRegionLocalZ());
            return new ChunkUpdate(
                    dimensionId, coordinate, capture.capturedAtMs(), "world_mirror", null, null);
        }

        private Map<ChunkPos, StagedChunk> stage() throws IOException {
            try (var region = AnvilReader.inspect(file, coordinates.x(), coordinates.z());
                    var auxiliary =
                            new ChunkAuxiliaryData(worldFolder, file, coordinates.x(), coordinates.z())) {
                if (!prepareToStage(region.inspection()))
                    return Map.of();
                for (var entry : entries) {
                    ChunkPos pos = entry.getKey();
                    try {
                        stageChunk(region, auxiliary, pos, entry.getValue());
                    } catch (Exception failure) {
                        staged.failed = true;
                        WMLogger.warnRateLimited("chunk-process-" + dimensionId, 30_000L,
                                "Chunk processing failed dimension=" + dimensionId + " chunk=" + pos
                                        + "; retained for retry",
                                failure);
                    }
                }
                flushConflicts();
            } finally {
                if (writer != null) {
                    long started = System.nanoTime();
                    try {
                        // Native close pads and forces the file. An extra flush would force it twice.
                        writer.close();
                    } finally {
                        timings.flushNs += System.nanoTime() - started;
                    }
                }
            }
            return staged.chunks;
        }

        private boolean prepareToStage(RegionFileIntegrity.Inspection inspection) throws IOException {
            if (!inspection.usable() || !inspection.invalidChunks().isEmpty()) {
                if (!inspection.usable())
                    entries.forEach(entry -> unreadable.add(entry.getKey()));
                unreadable.addAll(inspection.invalidChunks());
                WMLogger.warn("Region validation failed before write file=" + file + " reason="
                        + inspection.failure() + " invalidChunks=" + inspection.invalidChunks().size()
                        + "; retainedChunks=" + entries.size());
                staged.invalidHeader = true;
                return false;
            }
            if (blend)
                occupancy.put(coordinates, inspection.presentChunks());
            try {
                loadIndexClaims();
            } catch (SQLException failure) {
                throw new IOException("Cannot read the terrain index", failure);
            }
            return true;
        }

        private RegionMerge.Verification<ChunkPos> verify(Map<ChunkPos, StagedChunk> expected) {
            long started = System.nanoTime();
            try {
                return TerrainRegionVerification.verifyWrittenRegion(
                        file, coordinates.x(), coordinates.z(), expected);
            } finally {
                timings.verificationNs += System.nanoTime() - started;
            }
        }

        private void stageChunk(AnvilReader.Reader region, ChunkAuxiliaryData auxiliary, ChunkPos pos,
                ChunkListener.CapturedChunk captured) throws Exception {
            TerrainChunkNbt.requireCoordinates(captured.nbt(), pos);
            CompoundTag local = readChunk(region, pos);
            var claim = claims.get(pos);
            var recovered = recovery.reconcile(pos, local, claim);
            if (!java.util.Objects.equals(claim, recovered)) {
                claim = recovered;
                if (claim == null)
                    claims.remove(pos);
                else
                    claims.put(pos, claim);
                assessments.put(pos, db.assessUpdate(observation(pos, captured)));
            }
            timings.recoveredIndex = recovery.changed();
            timings.recoveredCaptureTime = recovery.captureTime();
            boolean generatedClaim = metadata != null && claim != null
                    && ChunkIndexStore.SEED_GENERATED.equals(claim.updateSource());
            boolean unindexed = metadata != null && claim == null;
            boolean seedCandidate = generatedClaim || unindexed;
            var generated = local == null ? null : SeedChunkProvenance.read(local);
            boolean replaceGenerated = seedCandidate && generated != null
                    && SeedChunkProvenance.isUnmodified(local, generated) && !auxiliary.hasData(pos);
            boolean protectedSeed = local != null && !replaceGenerated
                    && (generatedClaim || (seedCandidate && SeedChunkProvenance.hasMarker(local)));
            Action action = ChunkUpdatePolicy.decide(WritePolicy.LIVE_SYNC,
                    local == null ? Destination.MISSING : Destination.PRESENT,
                    assessments.getOrDefault(pos, new Assessment(Reason.UNINDEXED, null)));
            if (action == Action.PRESERVE) {
                settled.put(pos, WriteStamp.settled(captured));
                return;
            }
            if (action == Action.REPAIR_INDEX) {
                // Clear the stale claim in the coordinator before the next write can record its timestamp.
                staged.failed = true;
                unreadable.add(pos);
                WMLogger.warnRateLimited("missing-indexed-chunk-" + dimensionId, 30_000L,
                        "Durability index references unavailable MCA entry dimension=" + dimensionId
                                + " chunk=" + pos + "; retaining capture for repair after index cleanup");
                return;
            }
            boolean existsLocally = local != null && !replaceGenerated;
            var decision = resolver.decide(new ConflictContext(existsLocally, protectedSeed));
            if (decision == Decision.KEEP) {
                settled.put(pos, WriteStamp.settled(captured));
                return;
            }
            if (local != null
                    && local.getIntOr("DataVersion", 0)
                            > net.minecraft.SharedConstants.getCurrentVersion().dataVersion().version())
                throw new IOException("Refusing to replace terrain saved by a newer Minecraft version");
            materializeAndWrite(pos, captured, local, replaceGenerated, decision);
        }

        private CompoundTag readChunk(AnvilReader.Reader region, ChunkPos pos) throws IOException {
            long started = System.nanoTime();
            try {
                CompoundTag local = region.read(pos);
                if (local != null)
                    TerrainChunkNbt.requireCoordinates(local, pos);
                timings.chunkReadNs += System.nanoTime() - started;
                return local;
            } catch (IOException | RuntimeException failure) {
                unreadable.add(pos);
                throw failure;
            }
        }

        private void materializeAndWrite(ChunkPos pos, ChunkListener.CapturedChunk capture, CompoundTag local,
                boolean replaceGenerated, Decision decision) throws Exception {
            long started = System.nanoTime();
            var materialized = snapshot.materialize(dimension, pos, capture);
            timings.materializeNs += System.nanoTime() - started;
            CompoundTag chunk = materialized.nbt();
            String inputDigest = ChunkCaptureReceipt.inputDigest(chunk);
            CaptureReceipt receipt = metadata == null
                    ? null
                    : new CaptureReceipt(ChunkCaptureReceipt.scope(metadata, dimensionId, pos),
                              "world_mirror", capture.capturedAtMs(), null,
                              metadata.parentNodeId == null
                                      ? null
                                      : new CaptureReceipt.Input(metadata.parentNodeId, "world_mirror",
                                                capture.capturedAtMs(), inputDigest),
                              null);
            started = System.nanoTime();
            SeedChunkProvenance.strip(chunk);
            if (seeded)
                SeedTerrainBiomes.repairCapturedBiomes(chunk, dimension);
            BlockEntityNbtSupport.removeIncompatible(chunk, pos);
            BlockEntityNbtSupport.applyContainerOverlays(dimension, chunk, containers);
            if (decision == Decision.DEFER) {
                staged.conflicts.add(pos, materialized, receipt);
                if (staged.conflicts.needsFlush())
                    flushConflicts();
                timings.resolveMergeWriteNs += System.nanoTime() - started;
                return;
            }
            boolean existsLocally = local != null && !replaceGenerated;
            if (existsLocally && !materialized.authoritativeEmpty())
                BlockEntityNbtSupport.mergeChunkBlockEntities(chunk, local, pos, dimension, containers);
            if (blend && !chunk.contains(SeedTerrainDigest.BLENDING_DATA)
                    && (SeedTerrainBlending.ownsBlend(local, metadata.generation.seedEpoch())
                            || TerrainRegionVerification.bordersUnwritten(
                                    regionDir, pos, captures.keySet(), occupancy))
                    && SeedTerrainBlending.canDonateBlend(chunk))
                SeedTerrainBlending.markBlend(chunk, metadata.generation.seedEpoch());
            if (receipt != null)
                ChunkCaptureReceipt.write(chunk, receipt);
            if (existsLocally && (receipt == null || canReuseManagedReceipt(local, receipt))
                    && TerrainChunkNbt.equivalent(ChunkCaptureReceipt.withoutReceipt(local),
                            ChunkCaptureReceipt.withoutReceipt(chunk))) {
                staged.reused.put(pos, savedStamp(pos, materialized, local, receipt, false));
            } else {
                NbtWriteSupport.validateStrings(chunk);
                if (writer == null)
                    writer = new RegionFile(storageInfo, file, regionDir, false);
                var output = writer.getChunkDataOutputStream(pos);
                try {
                    byte[] digest = NbtWriteSupport.writeChunkAndDigest(chunk, output);
                    staged.chunks.put(pos,
                            new StagedChunk(savedStamp(pos, materialized, chunk, receipt, true), digest));
                } catch (IOException | RuntimeException failure) {
                    unreadable.add(pos);
                    throw failure;
                }
            }
            timings.resolveMergeWriteNs += System.nanoTime() - started;
        }

        private boolean canReuseManagedReceipt(CompoundTag local, CaptureReceipt incoming) {
            if (!ChunkCaptureReceipt.hasReceipt(local) || ChunkCaptureReceipt.hasLegacyReceipt(local))
                return false;
            try {
                var installed = ChunkCaptureReceipt.read(local, incoming.scope());
                return installed != null && installed.source().equals(incoming.source())
                        && java.util.Objects.equals(installed.editRevision(), incoming.editRevision());
            } catch (IllegalArgumentException unusableProof) {
                // Equal terrain still needs one physical write to install a valid managed proof.
                return false;
            }
        }

        private WriteStamp savedStamp(ChunkPos pos, ChunkListener.CapturedChunk capture, CompoundTag saved,
                CaptureReceipt receipt, boolean physicalWrite) {
            var prior = claims.get(pos);
            String proof = ChunkCaptureReceipt.payloadDigest(saved);
            var row = receipt == null
                    ? new ChunkRecord(pos.getRegionX() * 32 + pos.getRegionLocalX(),
                              pos.getRegionZ() * 32 + pos.getRegionLocalZ(), capture.capturedAtMs(),
                              "world_mirror", null, proof, null, null, null, null, null)
                    : receipt.indexRecord(proof, null);
            return new WriteStamp(capture.revision(), capture.capturedAtMs(), physicalWrite, prior, row);
        }

        private void flushConflicts() {
            int candidates = staged.conflicts.size();
            int verified = staged.conflicts.flush(
                    worldFolder, dimension, metadata == null ? null : metadata.nodeId, savedConflicts);
            staged.failed |= verified < candidates;
        }
    }
}
