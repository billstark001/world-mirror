package io.github.billstark001.worldmirror.download;

import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.conflict.OverwriteResolver;
import io.github.billstark001.worldmirror.core.ChunkListener;
import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import io.github.billstark001.worldmirror.format.SeedTerrainDigest;
import io.github.billstark001.worldmirror.io.AnvilReader;
import io.github.billstark001.worldmirror.io.ChunkCaptureReceipt;
import io.github.billstark001.worldmirror.io.ExportProgress;
import io.github.billstark001.worldmirror.io.MirrorTarget;
import io.github.billstark001.worldmirror.io.McaWriteSupport;
import io.github.billstark001.worldmirror.io.SeedChunkProvenance;
import io.github.billstark001.worldmirror.io.WorldSaveLayout;
import io.github.billstark001.worldmirror.io.WorldWriteLock;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class SeedTerrainReceiptsTest {
    private static final String DIMENSION = "minecraft:overworld";
    private static final String SOURCE = "server:seed-receipts";
    private static final ChunkPos POSITION = new ChunkPos(0, 0);

    @BeforeAll
    static void bootstrap() {
        SeedConversionTest.bootstrap();
    }

    @Test
    void seedAssignmentResealsExportsAndPreservesNewerEquivalentObservations(@TempDir Path world)
            throws Exception {
        assertTrue(export(world, captures(100L, 1)).successful());
        var reused = export(world, captures(200L, 1));
        assertTrue(reused.successful());
        assertEquals(0, reused.result().totalWritten());
        assertEquals(9, reused.result().totalReused());
        var beforeMetadata = WorldMetadata.loadIfPresent(world).orElseThrow();
        var beforeRows = rows(world, beforeMetadata.sourceId);
        Path region = WorldSaveLayout.regionDirectory(world, Level.OVERWORLD).resolve("r.0.0.mca");
        var oldReceipt = ChunkCaptureReceipt.read(AnvilReader.readChunk(region, POSITION),
                ChunkCaptureReceipt.scope(beforeMetadata, DIMENSION, POSITION));
        assertEquals(100L, oldReceipt.time());
        assertEquals(200L, beforeRows.get(POSITION).updateTime());
        var target = new MirrorTarget(world, beforeMetadata.nodeId, beforeMetadata.sourceId);
        var plan = SeedConversion.preview(target, SeedConversion.Request.set(25L, false));
        assertEquals(9, plan.preview().repairedBiomes());

        assertTrue(Files.isRegularFile(SeedConversion.apply(plan)));

        var metadata = WorldMetadata.loadIfPresent(world).orElseThrow();
        var afterRows = rows(world, metadata.sourceId);
        for (var entry : beforeRows.entrySet()) {
            var pos = entry.getKey();
            var chunk = AnvilReader.readChunk(region, pos);
            var receipt =
                    ChunkCaptureReceipt.read(chunk, ChunkCaptureReceipt.scope(metadata, DIMENSION, pos));
            String digest = ChunkCaptureReceipt.payloadDigest(chunk);
            assertEquals(100L, receipt.time(), "seed conversion is not a new upstream observation");
            assertEquals(100L, receipt.input().time());
            assertEquals(entry.getValue().baseOrigin(), receipt.input().origin());
            assertEquals(entry.getValue().baseSource(), receipt.input().source());
            // Input v1 includes LastUpdate when the native tag is lowercase. Reuse keeps
            // the original receipt while the index carries the later observation.
            assertEquals(ChunkCaptureReceipt.inputDigest(litChunk(pos, 100L, 1)), receipt.input().digest());
            assertEquals(
                    ChunkCaptureReceipt.inputDigest(litChunk(pos, 200L, 1)), entry.getValue().baseDigest());
            assertNull(receipt.approvedBefore());
            assertEquals(transformed(entry.getValue(), digest), afterRows.get(pos));
            assertTrue(receipt.represents(afterRows.get(pos), digest));
        }
        assertFalse(SeedTerrainLighting.hasSavedLight(AnvilReader.readChunk(region, POSITION)));
        assertTrue(SeedTerrainLighting.hasSavedLight(AnvilReader.readChunk(region, new ChunkPos(1, 1))));
        assertTrue(export(world, captures(300L, 2)).successful(),
                "the next native export must read the new proof");
    }

    @Test
    void transformedPlayerProofKeepsRevisionAndBaselineButClearsOldApproval(@TempDir Path temporary)
            throws Exception {
        Path world = temporary.resolve("world"), staged = temporary.resolve("staged");
        var installed = installCurrent(world, "player");
        var receipts = new SeedTerrainReceipts(installed.metadata(), world);
        var replacement =
                receipts.transform(Level.OVERWORLD, POSITION, installed.chunk().copy(), (pos, chunk) -> {
                    SeedTerrainLighting.invalidate(chunk);
                    return chunk;
                });
        assertTrue(receipts.stageIndex(staged));
        var receipt = ChunkCaptureReceipt.read(
                replacement, ChunkCaptureReceipt.scope(installed.metadata(), DIMENSION, POSITION));
        var updated = rows(staged, installed.metadata().sourceId).get(POSITION);
        assertNull(receipt.approvedBefore());
        assertEquals(installed.row().editRevision(), receipt.editRevision());
        assertEquals(installed.row().baseDigest(), receipt.input().digest());
        assertEquals(transformed(installed.row(), ChunkCaptureReceipt.payloadDigest(replacement)), updated);
        assertTrue(receipt.represents(updated, updated.payloadDigest()));
    }

    @Test
    void noOpRetainsTheExactReceiptAndDoesNotStageAnIndex(@TempDir Path temporary) throws Exception {
        Path world = temporary.resolve("world"), staged = temporary.resolve("staged");
        var installed = installCurrent(world, "world_mirror");
        var receipts = new SeedTerrainReceipts(installed.metadata(), world);
        var replacement = receipts.transform(
                Level.OVERWORLD, POSITION, installed.chunk().copy(), (pos, chunk) -> chunk);
        assertEquals(installed.chunk(), replacement);
        assertFalse(receipts.stageIndex(staged));
        assertFalse(Files.exists(staged.resolve(SeedIndexSnapshot.DATABASE)));
        assertEquals(installed.row(), rows(world, installed.metadata().sourceId).get(POSITION));
    }

    @Test
    void seedAssignmentUpdatesVerifiedRawIndexProofWithoutCreatingAReceipt(@TempDir Path world)
            throws Exception {
        var target = SeedConversionTest.mirror(world);
        var original = litChunk(POSITION, 42L, 1);
        var before = new ChunkRecord(0, 0, 42L, "world_mirror", null,
                ChunkCaptureReceipt.payloadDigest(original), 123L, null, null, null, null);
        Path region = WorldSaveLayout.regionDirectory(world, Level.OVERWORLD).resolve("r.0.0.mca");
        try (var lease = WorldWriteLock.acquire(world)) {
            McaWriteSupport.writeChunks(region, Level.OVERWORLD, Map.of(POSITION, original));
            try (var db = ChunkDatabase.open(world, target.sourceId())) {
                assertTrue(db.publishVerified(DIMENSION, Map.of(), Map.of(POSITION, before)).isEmpty());
            }
        }

        assertTrue(Files.isRegularFile(SeedConversion.apply(
                SeedConversion.preview(target, SeedConversion.Request.set(25L, false)))));

        var transformed = AnvilReader.readChunk(region, POSITION);
        var updated = rows(world, target.sourceId()).get(POSITION);
        assertFalse(ChunkCaptureReceipt.hasReceipt(transformed));
        assertFalse(SeedTerrainLighting.hasSavedLight(transformed));
        assertNotEquals(before.payloadDigest(), ChunkCaptureReceipt.payloadDigest(transformed));
        assertEquals(transformed(before, ChunkCaptureReceipt.payloadDigest(transformed)), updated);
        assertNull(updated.baseOrigin());
        assertNull(updated.completedAt());

        var drifted = transformed.copy();
        drifted.putLong("InhabitedTime", 1L);
        var called = new AtomicBoolean();
        var metadata = WorldMetadata.loadIfPresent(world).orElseThrow();
        var receipts = new SeedTerrainReceipts(metadata, world);
        assertThrows(IOException.class,
                () -> receipts.transform(Level.OVERWORLD, POSITION, drifted, (pos, chunk) -> {
                    called.set(true);
                    return chunk;
                }));
        assertFalse(called.get(), "A known mismatched raw proof cannot authorize the transform");
        assertEquals(updated, rows(world, target.sourceId()).get(POSITION));
    }

    @Test
    void aRealLegacyRewriteCreatesScopedProofWithoutInventingUpstreamEvidence(@TempDir Path temporary)
            throws Exception {
        Path world = temporary.resolve("world"), staged = temporary.resolve("staged");
        var target = SeedConversionTest.mirror(world);
        var metadata = WorldMetadata.loadIfPresent(world).orElseThrow();
        var chunk = litChunk(POSITION, 42L, 1);
        chunk.remove("xPos");
        chunk.remove("zPos");
        var legacy = new CompoundTag();
        legacy.putString("node", metadata.nodeId);
        legacy.putString("source", "world_mirror");
        legacy.putLong("time", 42L);
        legacy.putString("digest",
                io.github.billstark001.worldmirror.legacy.LegacyCaptureReceipt.payloadDigest(
                        io.github.billstark001.worldmirror.io.ChunkNbtFields.read(chunk)));
        var attachments = new CompoundTag();
        attachments.put(CaptureReceipt.ATTACHMENT, legacy);
        chunk.put(MirrorFormat.ATTACHMENTS, attachments);
        try (var db = ChunkDatabase.open(world, target.sourceId())) {
            assertTrue(ChunkIndexFixtures.write(db, DIMENSION, Map.of(POSITION, 42L), "world_mirror"));
        }
        var receipts = new SeedTerrainReceipts(metadata, world);
        var replacement = receipts.transform(Level.OVERWORLD, POSITION, chunk, (pos, previous) -> {
            SeedTerrainLighting.invalidate(previous);
            return previous;
        });

        assertTrue(receipts.stageIndex(staged));

        var receipt = ChunkCaptureReceipt.read(
                replacement, ChunkCaptureReceipt.scope(metadata, DIMENSION, POSITION));
        var row = rows(staged, metadata.sourceId).get(POSITION);
        assertEquals(42L, receipt.time());
        assertNull(receipt.input());
        assertNull(receipt.editRevision());
        assertNull(receipt.approvedBefore());
        assertEquals(receipt.indexRecord(ChunkCaptureReceipt.payloadDigest(replacement), null), row);
        assertNull(row.baseOrigin());
        assertNull(row.completedAt());
    }

    @Test
    void corruptAndFutureProofsCannotReachTheTerrainTransform(@TempDir Path temporary) throws Exception {
        var installed = installCurrent(temporary.resolve("world"), "world_mirror");
        for (boolean future : new boolean[] {false, true}) {
            var chunk = installed.chunk().copy();
            if (future)
                chunk.getCompoundOrEmpty(MirrorFormat.ATTACHMENTS)
                        .getCompoundOrEmpty(CaptureReceipt.ATTACHMENT)
                        .putInt("schema", 99);
            else
                chunk.putInt("marker", 99);
            var called = new AtomicBoolean();
            var receipts = new SeedTerrainReceipts(installed.metadata(), temporary.resolve("world"));
            assertThrows(IOException.class,
                    () -> receipts.transform(Level.OVERWORLD, POSITION, chunk, (pos, previous) -> {
                        called.set(true);
                        return previous;
                    }));
            assertFalse(called.get());
        }
    }

    private record Installed(WorldMetadata metadata, CompoundTag chunk, ChunkRecord row) {}

    private static Installed installCurrent(Path world, String source) throws Exception {
        SeedConversionTest.mirror(world);
        var metadata = WorldMetadata.loadIfPresent(world).orElseThrow();
        var chunk = litChunk(POSITION, 42L, 1);
        var receipt = new CaptureReceipt(ChunkCaptureReceipt.scope(metadata, DIMENSION, POSITION), source,
                42L, "player".equals(source) ? UUID.randomUUID().toString() : null,
                new CaptureReceipt.Input(
                        metadata.parentNodeId, "world_mirror", 20L, ChunkCaptureReceipt.inputDigest(chunk)),
                new CaptureReceipt.Approval(
                        ChunkIndexFixtures.row(0, 0, 10L, "replay_import"), "a".repeat(64)));
        ChunkCaptureReceipt.write(chunk, receipt);
        var row = receipt.indexRecord(ChunkCaptureReceipt.payloadDigest(chunk), 123L);
        try (var db = ChunkDatabase.open(world, metadata.sourceId)) {
            assertTrue(db.publishVerified(DIMENSION, Map.of(), Map.of(POSITION, row)).isEmpty());
        }
        return new Installed(metadata, chunk, row);
    }

    private static CompoundTag litChunk(ChunkPos pos, long time, int marker) {
        var chunk = SeedConversionTest.terrain("minecraft:stone", "worldmirror:mirror_overworld");
        chunk.putInt("xPos", SeedTerrainFiles.chunkX(pos));
        chunk.putInt("zPos", SeedTerrainFiles.chunkZ(pos));
        chunk.putInt("marker", marker);
        chunk.putLong("LastUpdate", time * 10L);
        chunk.put("block_ticks", new ListTag());
        chunk.put("fluid_ticks", new ListTag());
        chunk.putBoolean("isLightOn", true);
        var section = chunk.getListOrEmpty("sections").getCompoundOrEmpty(0);
        section.putByteArray("SkyLight", new byte[2048]);
        section.putByteArray("BlockLight", new byte[2048]);
        return chunk;
    }

    private static ExportWork.Frozen captures(long time, int marker) {
        Map<ChunkPos, ChunkListener.CapturedChunk> chunks = new HashMap<>();
        for (int x = 0; x < 3; x++) {
            for (int z = 0; z < 3; z++) {
                var pos = new ChunkPos(x, z);
                chunks.put(pos,
                        new ChunkListener.CapturedChunk(
                                litChunk(pos, time, marker), time, time + x * 3 + z, false));
            }
        }
        return new ExportWork.Frozen(
                new ExportWork.Context(ExportWork.Trigger.STOP, false, ExportTestTargets.session(SOURCE)),
                ChunkListener.snapshotOf(Map.of(Level.OVERWORLD, chunks)), Map.of(), Map.of(), 0L,
                OptionalLong.empty());
    }

    private static MirrorExportTransaction.ExportOutcome export(Path world, ExportWork.Frozen work) {
        return MirrorExportTransaction.write(work,
                ()
                        -> ExportTestTargets.reserve(world, work),
                new OverwriteResolver(), -1L, ExportProgress.NONE);
    }

    private static Map<ChunkPos, ChunkRecord> rows(Path world, String source) throws Exception {
        Map<ChunkPos, ChunkRecord> rows = new HashMap<>();
        for (var row : ChunkDatabase.queryAllReadOnly(world, source, DIMENSION))
            rows.put(new ChunkPos(row.x(), row.z()), row);
        return rows;
    }

    private static ChunkRecord transformed(ChunkRecord row, String digest) {
        return new ChunkRecord(row.x(), row.z(), row.updateTime(), row.updateSource(), row.editRevision(),
                digest, null, row.baseOrigin(), row.baseSource(), row.baseTime(), row.baseDigest());
    }
}
