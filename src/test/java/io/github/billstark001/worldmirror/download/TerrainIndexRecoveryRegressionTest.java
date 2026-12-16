package io.github.billstark001.worldmirror.download;

import io.github.billstark001.worldmirror.conflict.OverwriteResolver;
import io.github.billstark001.worldmirror.core.ChunkListener;
import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import io.github.billstark001.worldmirror.io.AnvilReader;
import io.github.billstark001.worldmirror.io.ChunkCaptureReceipt;
import io.github.billstark001.worldmirror.io.ExportProgress;
import io.github.billstark001.worldmirror.io.McaWriteSupport;
import io.github.billstark001.worldmirror.io.MirrorTarget;
import io.github.billstark001.worldmirror.io.WorldSaveLayout;
import io.github.billstark001.worldmirror.io.WorldWriteLock;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.*;

/** Real MCA/index transactions around interrupted publication and unchanged native payloads. */
class TerrainIndexRecoveryRegressionTest {
    private static final String DIMENSION = "minecraft:overworld";
    private static final ChunkPos POS = new ChunkPos(0, 0);

    @BeforeAll
    static void bootstrap() {
        SeedConversionTest.bootstrap();
    }

    @Test
    void newerSavedReceiptRepairsOlderOrdinaryClaimBeforeStaleCaptureCanWrite(@TempDir Path world)
            throws Exception {
        var target = SeedConversionTest.mirror(world);
        assertTrue(export(target, terrain("minecraft:stone", 1_000), 100).successful());
        var oldClaim = row(target);
        assertEquals(100, oldClaim.updateTime());
        var saved = installWithoutPublishing(target, terrain("minecraft:gold_block", 2_000), 200);
        byte[] before = Files.readAllBytes(region(world));

        var result = export(target, terrain("minecraft:dirt", 3_000), 150);

        assertTrue(result.successful());
        assertTrue(result.result().recoveredIndex());
        assertEquals(200, result.result().recoveredCaptureTime());
        assertEquals(0, result.result().totalWritten());
        assertFalse(result.remaining().hasTerrain());
        assertArrayEquals(before, Files.readAllBytes(region(world)));
        assertEquals(saved, read(world));
        var repaired = row(target);
        assertEquals(200, repaired.updateTime());
        assertEquals(200L, repaired.baseTime());
        assertEquals(ChunkCaptureReceipt.payloadDigest(saved), repaired.payloadDigest());
        assertNull(repaired.completedAt(), "Recovery cannot reconstruct the original flush completion time");
        assertEquals(200, WorldMetadata.loadIfPresent(world).orElseThrow().lastSyncTime);
    }

    @Test
    void repairingUnindexedReceiptAndWritingNewerCaptureUsesRepairedClaimInSamePass(@TempDir Path world)
            throws Exception {
        var target = SeedConversionTest.mirror(world);
        installWithoutPublishing(target, terrain("minecraft:stone", 1_000), 100);
        assertNull(row(target));

        var result = export(target, terrain("minecraft:gold_block", 2_000), 200);

        assertTrue(result.successful(), "The second publication must compare against repaired row 100");
        assertTrue(result.indexCommitted());
        assertTrue(result.result().recoveredIndex());
        assertEquals(1, result.result().totalWritten());
        assertFalse(result.remaining().hasTerrain());
        var current = read(world);
        var receipt = ChunkCaptureReceipt.read(current, scope(target));
        assertEquals(200, receipt.time());
        var indexed = row(target);
        assertEquals(200, indexed.updateTime());
        assertEquals(ChunkCaptureReceipt.payloadDigest(current), indexed.payloadDigest());
        assertTrue(receipt.represents(indexed, indexed.payloadDigest()));
    }

    @Test
    void equivalentObservationsAdvanceBaselineWithoutInvalidatingOlderNativeReceipt(@TempDir Path world)
            throws Exception {
        var target = SeedConversionTest.mirror(world);
        var original = terrain("minecraft:stone", 1_000);
        assertTrue(export(target, original, 100).successful());
        var installed = read(world);
        var nativeReceipt = ChunkCaptureReceipt.read(installed, scope(target));
        var initialRow = row(target);
        assertNotNull(initialRow.completedAt());
        byte[] before = Files.readAllBytes(region(world));

        for (long time : new long[] {200, 300}) {
            var incoming = terrain("minecraft:stone", time * 10);
            var result = export(target, incoming, time);
            assertTrue(result.successful());
            assertFalse(result.result().recoveredIndex(),
                    "An intentionally retained native receipt is already represented");
            assertEquals(0, result.result().totalWritten());
            assertEquals(1, result.result().totalReused());
            assertArrayEquals(before, Files.readAllBytes(region(world)));
            var currentRow = row(target);
            assertEquals(time, currentRow.updateTime());
            assertEquals(time, currentRow.baseTime());
            assertEquals(ChunkCaptureReceipt.inputDigest(incoming), currentRow.baseDigest());
            assertEquals(initialRow.payloadDigest(), currentRow.payloadDigest());
            assertEquals(initialRow.completedAt(), currentRow.completedAt());
            assertEquals(100, ChunkCaptureReceipt.read(read(world), scope(target)).time());
            assertTrue(nativeReceipt.represents(currentRow, ChunkCaptureReceipt.payloadDigest(read(world))));
            assertFalse(ChunkCaptureReceipt.isUnsettled(read(world), scope(target), currentRow));
        }
    }

    @Test
    void unsealedManagedTerrainGetsANewProofAndActualCompletion(@TempDir Path world) throws Exception {
        var target = SeedConversionTest.mirror(world);
        assertTrue(export(target, terrain("minecraft:stone", 1_000), 100).successful());
        var initial = row(target);
        assertNotNull(initial.completedAt());
        // An external native resave can keep the same terrain while removing our attachment.
        var withoutProof = ChunkCaptureReceipt.withoutReceipt(read(world));
        try (var lease = WorldWriteLock.acquire(world)) {
            McaWriteSupport.writeChunks(region(world), Level.OVERWORLD, Map.of(POS, withoutProof));
        }
        String actualProof = ChunkCaptureReceipt.payloadDigest(read(world));
        assertNotEquals(initial.payloadDigest(), actualProof);
        assertEquals(initial, row(target), "The external resave did not publish an index change");
        long started = System.currentTimeMillis();
        var result = export(target, terrain("minecraft:stone", 2_000), 200);

        assertTrue(result.successful());
        assertEquals(1, result.result().totalWritten());
        assertEquals(0, result.result().totalReused());
        var current = row(target);
        assertNotEquals(actualProof, current.payloadDigest());
        assertNotNull(current.completedAt());
        assertTrue(current.completedAt() >= started, "Completion belongs to the new physical proof write");
        assertEquals(200, current.updateTime());
        var receipt = ChunkCaptureReceipt.read(read(world), scope(target));
        assertEquals(200, receipt.time());
        assertEquals(receipt.indexRecord(current.payloadDigest(), current.completedAt()), current);
    }

    @Test
    void nativeBodyResaveDoesNotBlockFreshOverwriteWithANewValidProof(@TempDir Path world) throws Exception {
        var target = SeedConversionTest.mirror(world);
        assertTrue(export(target, terrain("minecraft:stone", 1_000), 100).successful());
        var initial = row(target);
        var resaved = read(world);
        resaved.putLong("InhabitedTime", 50L);
        writeNative(world, resaved);
        assertThrows(
                IllegalArgumentException.class, () -> ChunkCaptureReceipt.read(read(world), scope(target)));
        assertEquals(initial, row(target));

        var incoming = ChunkCaptureReceipt.withoutReceipt(read(world));
        var result = export(target, incoming, 200);

        assertTrue(result.successful());
        assertFalse(result.result().recoveredIndex(), "A stale local proof cannot repair the index");
        assertEquals(0, result.result().recoveredCaptureTime());
        assertEquals(1, result.result().totalWritten());
        assertEquals(initial, result.result().written().get(Level.OVERWORLD).get(POS).previousIndex());
        var current = read(world);
        var receipt = ChunkCaptureReceipt.read(current, scope(target));
        var indexed = row(target);
        assertEquals(200, receipt.time());
        assertEquals(receipt.indexRecord(ChunkCaptureReceipt.payloadDigest(current), indexed.completedAt()),
                indexed);
        assertNull(indexed.editRevision(), "Ordinary native resaves do not invent player provenance");
        assertEquals(incoming, ChunkCaptureReceipt.withoutReceipt(current));
        assertEquals(50L, current.getLongOr("InhabitedTime", 0L));
    }

    @Test
    void foreignLocalReceiptCannotRepairIndexButFreshOverwriteCanReplaceIt(@TempDir Path world)
            throws Exception {
        var target = SeedConversionTest.mirror(world);
        assertTrue(export(target, terrain("minecraft:stone", 1_000), 100).successful());
        var initial = row(target);
        var metadata = WorldMetadata.loadIfPresent(world).orElseThrow();
        var foreignScope =
                new CaptureReceipt.Scope("mirror:foreign-copy", target.sourceId(), DIMENSION, 0, 0);
        var copied = terrain("minecraft:gold_block", 9_000);
        var foreign = new CaptureReceipt(foreignScope, "world_mirror", 900, null,
                new CaptureReceipt.Input(
                        metadata.parentNodeId, "world_mirror", 900, ChunkCaptureReceipt.inputDigest(copied)),
                null);
        ChunkCaptureReceipt.write(copied, foreign);
        writeNative(world, copied);
        assertEquals(foreign, ChunkCaptureReceipt.read(read(world), foreignScope));
        assertThrows(
                IllegalArgumentException.class, () -> ChunkCaptureReceipt.read(read(world), scope(target)));
        assertEquals(initial, row(target));

        var incoming = ChunkCaptureReceipt.withoutReceipt(copied);
        var result = export(target, incoming, 200);

        assertTrue(result.successful());
        assertFalse(result.result().recoveredIndex(), "Foreign mirror evidence has no recovery authority");
        assertEquals(0, result.result().recoveredCaptureTime());
        assertEquals(1, result.result().totalWritten());
        assertEquals(initial, result.result().written().get(Level.OVERWORLD).get(POS).previousIndex());
        var current = read(world);
        var receipt = ChunkCaptureReceipt.read(current, scope(target));
        var indexed = row(target);
        assertEquals(200, receipt.time());
        assertEquals(scope(target), receipt.scope());
        assertEquals(receipt.indexRecord(ChunkCaptureReceipt.payloadDigest(current), indexed.completedAt()),
                indexed);
        assertNull(indexed.editRevision());
        assertEquals(incoming, ChunkCaptureReceipt.withoutReceipt(current));
    }

    private static CompoundTag terrain(String block, long lastUpdate) {
        var terrain = SeedConversionTest.terrain(block, "minecraft:plains");
        terrain.putInt("xPos", 0);
        terrain.putInt("zPos", 0);
        terrain.putLong("LastUpdate", lastUpdate);
        terrain.put("block_ticks", new ListTag());
        terrain.put("fluid_ticks", new ListTag());
        return terrain;
    }

    private static CompoundTag installWithoutPublishing(MirrorTarget target, CompoundTag terrain, long time)
            throws Exception {
        var metadata = WorldMetadata.loadIfPresent(target.folder()).orElseThrow();
        var receipt = new CaptureReceipt(scope(target), "world_mirror", time, null,
                new CaptureReceipt.Input(metadata.parentNodeId, "world_mirror", time,
                        ChunkCaptureReceipt.inputDigest(terrain)),
                null);
        ChunkCaptureReceipt.write(terrain, receipt);
        try (var lease = WorldWriteLock.acquire(target.folder())) {
            McaWriteSupport.writeChunks(region(target.folder()), Level.OVERWORLD, Map.of(POS, terrain));
        }
        assertEquals(receipt, ChunkCaptureReceipt.read(read(target.folder()), scope(target)));
        return terrain;
    }

    private static MirrorExportTransaction.ExportOutcome export(
            MirrorTarget target, CompoundTag terrain, long time) {
        var capture = new ChunkListener.CapturedChunk(terrain, time, time, false);
        var snapshot = ChunkListener.snapshotOf(Map.of(Level.OVERWORLD, Map.of(POS, capture)));
        var metadata = WorldMetadata.loadIfPresent(target.folder()).orElseThrow();
        var session = ExportTestTargets.session(target.nodeId(), metadata.parentNodeId, target.sourceId());
        var work = new ExportWork.Frozen(new ExportWork.Context(ExportWork.Trigger.MANUAL, false, session),
                snapshot, Map.of(), Map.of(), 0, OptionalLong.empty());
        return MirrorExportTransaction.write(
                work, target::folder, new OverwriteResolver(), -1L, ExportProgress.NONE);
    }

    private static ChunkRecord row(MirrorTarget target) throws Exception {
        try (var db = ChunkDatabase.open(target.folder(), target.sourceId())) {
            return db.queryChunk(DIMENSION, POS);
        }
    }

    private static void writeNative(Path world, CompoundTag terrain) throws Exception {
        try (var lease = WorldWriteLock.acquire(world)) {
            McaWriteSupport.writeChunks(region(world), Level.OVERWORLD, Map.of(POS, terrain));
        }
    }

    private static CaptureReceipt.Scope scope(MirrorTarget target) {
        return ChunkCaptureReceipt.scope(
                WorldMetadata.loadIfPresent(target.folder()).orElseThrow(), DIMENSION, POS);
    }

    private static CompoundTag read(Path world) throws Exception {
        return AnvilReader.readChunk(region(world), POS);
    }

    private static Path region(Path world) {
        return WorldSaveLayout.regionDirectory(world, Level.OVERWORLD).resolve("r.0.0.mca");
    }
}
