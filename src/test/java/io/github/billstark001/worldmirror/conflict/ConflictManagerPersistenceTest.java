package io.github.billstark001.worldmirror.conflict;

import io.github.billstark001.worldmirror.download.ChunkDatabase;
import io.github.billstark001.worldmirror.download.WorldGraph;
import io.github.billstark001.worldmirror.download.WorldMetadata;
import io.github.billstark001.worldmirror.io.WorldSaveLayout;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import io.github.billstark001.worldmirror.io.McaWriteSupport;
import io.github.billstark001.worldmirror.io.ChunkCaptureReceipt;
import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.download.ChunkIndexFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.Random;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ConflictManagerPersistenceTest extends ConflictTestFixture {
    @Test
    void streamsConflictChunksToVanillaRegionFiles(@TempDir Path world) throws Exception {
        ChunkPos pos = new ChunkPos(37, -12);
        Path directory = Files.createDirectories(ConflictManager.getConflictDir(world, Level.OVERWORLD));
        Files.createFile(directory.resolve("r.1.-1.mca"));
        CompoundTag chunk = new CompoundTag();
        chunk.putInt("DataVersion", SharedConstants.getCurrentVersion().dataVersion().version());
        chunk.putInt("xPos", pos.getMinBlockX() >> 4);
        chunk.putInt("zPos", pos.getMinBlockZ() >> 4);
        chunk.putString("Status", "minecraft:full");

        assertTrue(savePending(world, pos, chunk, Level.OVERWORLD));
        assertTrue(ConflictManager.hasConflict(world, pos, Level.OVERWORLD));
    }

    @Test
    void reportsPersistenceFailureInsteadOfSettlingTheConflict(@TempDir Path root) throws Exception {
        Path notDirectory = root.resolve("not-a-directory");
        Files.writeString(notDirectory, "occupied");

        assertFalse(savePending(notDirectory, new ChunkPos(0, 0), new CompoundTag(), Level.OVERWORLD));
    }

    @Test
    void readOnlyConflictQueriesDoNotExpandLegacyEmptyRegionFiles(@TempDir Path world) throws Exception {
        seedMetadata(world);
        Path directory = Files.createDirectories(ConflictManager.getConflictDir(world, Level.OVERWORLD));
        Path placeholder = Files.createFile(directory.resolve("r.0.0.mca"));

        assertFalse(ConflictManager.hasConflict(world, new ChunkPos(0, 0), Level.OVERWORLD));
        assertTrue(ConflictManager.listConflicts(world, Level.OVERWORLD).isEmpty());
        assertEquals(0, ConflictManager.countAllConflicts(world));

        assertEquals(0L, Files.size(placeholder));
        resolveAll(target(world), false);
        assertEquals(0L, Files.size(placeholder));
    }

    @Test
    void conflictQueriesCanReadWindowsReadOnlyRegionFiles(@TempDir Path world) throws Exception {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        ChunkPos pos = new ChunkPos(0, 0);
        assertTrue(savePending(world, pos, chunk(pos, 1), Level.OVERWORLD));
        Path region = ConflictManager.getConflictDir(world, Level.OVERWORLD).resolve("r.0.0.mca");
        Files.setAttribute(region, "dos:readonly", true);
        try {
            assertTrue(ConflictManager.hasConflict(world, pos, Level.OVERWORLD));
            assertEquals(Set.of(pos), ConflictManager.listConflicts(world, Level.OVERWORLD));
            assertEquals(1, ConflictManager.countAllConflicts(world));
        } finally {
            Files.setAttribute(region, "dos:readonly", false);
        }
    }

    @Test
    void bulkOverwriteRetainsConflictWhenWorldWriteFails(@TempDir Path world) throws Exception {
        ChunkPos pos = new ChunkPos(0, 0);
        CompoundTag chunk = new CompoundTag();
        chunk.putInt("DataVersion", SharedConstants.getCurrentVersion().dataVersion().version());
        chunk.putInt("xPos", 0);
        chunk.putInt("zPos", 0);
        chunk.putString("Status", "minecraft:full");
        assertTrue(savePending(world, pos, chunk, Level.OVERWORLD));

        Path blockedRegionFile = WorldSaveLayout.regionDirectory(world, Level.OVERWORLD).resolve("r.0.0.mca");
        Files.createDirectories(blockedRegionFile);

        org.junit.jupiter.api.Assertions.assertThrows(
                IOException.class, () -> resolveAll(target(world), true));

        assertTrue(ConflictManager.hasConflict(world, pos, Level.OVERWORLD));
    }

    @Test
    void publishingALegacyConflictCleansStaleBlockEntitiesAndRetiresTheOriginal(@TempDir Path world)
            throws Exception {
        var pos = new ChunkPos(0, 0);
        var stale = chunk(pos, 4);
        var chest = new CompoundTag();
        chest.putString("id", "minecraft:chest");
        chest.putInt("x", 1);
        chest.putInt("y", 63);
        chest.putInt("z", 1);
        var entries = new ListTag();
        entries.add(chest);
        stale.put("block_entities", entries);
        var blocks = new CompoundTag();
        var palette = new ListTag();
        palette.add(StringTag.valueOf("minecraft:stone"));
        blocks.put("palette", palette);
        var section = new CompoundTag();
        section.putByte("Y", (byte) 3);
        section.put("block_states", blocks);
        var sections = new ListTag();
        sections.add(section);
        stale.put("sections", sections);
        assertTrue(savePending(world, pos, stale, Level.OVERWORLD));

        assertTrue(resolveSingle(target(world), pos, Level.OVERWORLD, true));
        assertTrue(readWorldChunk(world, pos).getListOrEmpty("block_entities").isEmpty());
        assertFalse(ConflictManager.hasConflict(world, pos, Level.OVERWORLD));
    }

    @Test
    void captureReceiptPublishesIndexAndEquivalentPendingTerrainIsNotRewritten(@TempDir Path world)
            throws Exception {
        seedMetadata(world);
        var target = target(world);
        var pos = new ChunkPos(0, 0);
        var capture = receiptedChunk(target, pos, 7, 312L);
        var newerSameTerrain = receiptedChunk(target, pos, 7, 456L);
        assertTrue(
                ConflictManager.saveConflicts(world, Level.OVERWORLD, Map.of(pos, capture), target.nodeId()));
        Path pending = ConflictManager.getConflictDir(world, Level.OVERWORLD).resolve("r.0.0.mca");
        var evidence = Files.readAllBytes(pending);
        assertTrue(ConflictManager.saveConflicts(
                world, Level.OVERWORLD, Map.of(pos, newerSameTerrain), target.nodeId()));
        assertArrayEquals(evidence, Files.readAllBytes(pending));
        assertFalse(ConflictManager.saveConflict(world, pos, chunk(pos, 9), Level.OVERWORLD));
        assertArrayEquals(evidence, Files.readAllBytes(pending));

        assertTrue(resolveSingle(target, pos, Level.OVERWORLD, true));
        assertFalse(ConflictManager.hasConflict(world, pos, Level.OVERWORLD));
        assertEquals(ChunkCaptureReceipt.withoutReceipt(capture),
                ChunkCaptureReceipt.withoutReceipt(readWorldChunk(world, pos)));
        try (var db = ChunkDatabase.open(world, target.sourceId())) {
            assertEquals(312L, db.queryChunk("minecraft:overworld", pos).updateTime());
            assertEquals("world_mirror", db.queryChunk("minecraft:overworld", pos).updateSource());
        }
    }

    @Test
    void bulkReceiptApprovalUsesTheVersionsExplicitlyReviewed(@TempDir Path world) throws Exception {
        seedMetadata(world);
        var target = target(world);
        var protectedPos = new ChunkPos(0, 0);
        var neighbor = new ChunkPos(1, 0);
        var original = chunk(protectedPos, 1);
        var region = WorldSaveLayout.regionDirectory(world, Level.OVERWORLD).resolve("r.0.0.mca");
        McaWriteSupport.writeChunks(region, Level.OVERWORLD, Map.of(protectedPos, original));
        try (var db = ChunkDatabase.open(world, target.sourceId())) {
            assertTrue(ChunkIndexFixtures.write(
                    db, "minecraft:overworld", Map.of(protectedPos, 100L), "replay_import"));
        }
        var first = receiptedChunk(target, protectedPos, 2, 90L);
        var second = receiptedChunk(target, neighbor, 3, 200L);
        assertTrue(ConflictManager.saveConflicts(
                world, Level.OVERWORLD, Map.of(protectedPos, first, neighbor, second), target.nodeId()));

        assertTrue(resolveAll(target, true));
        assertFalse(ConflictManager.hasConflict(world, protectedPos, Level.OVERWORLD));
        assertFalse(ConflictManager.hasConflict(world, neighbor, Level.OVERWORLD));
        assertEquals(ChunkCaptureReceipt.withoutReceipt(first),
                ChunkCaptureReceipt.withoutReceipt(readWorldChunk(world, protectedPos)));
        assertEquals(ChunkCaptureReceipt.withoutReceipt(second),
                ChunkCaptureReceipt.withoutReceipt(readWorldChunk(world, neighbor)));
        try (var db = ChunkDatabase.open(world, target.sourceId())) {
            assertEquals(90L, db.queryChunk("minecraft:overworld", protectedPos).updateTime());
            assertEquals("world_mirror", db.queryChunk("minecraft:overworld", protectedPos).updateSource());
            assertEquals(200L, db.queryChunk("minecraft:overworld", neighbor).updateTime());
            assertEquals("world_mirror", db.queryChunk("minecraft:overworld", neighbor).updateSource());
        }
    }

    @Test
    void explicitlyReviewedReplacementDoesNotTrustAStaleNativeReceipt(@TempDir Path world) throws Exception {
        seedMetadata(world);
        var mirror = target(world);
        var pos = new ChunkPos(0, 0);
        var captured = receiptedChunk(mirror, pos, 2, 100L);
        assertTrue(ConflictManager.saveConflicts(
                world, Level.OVERWORLD, Map.of(pos, captured), mirror.nodeId()));
        var resaved = captured.copy();
        resaved.putLong("LastUpdate", 12_345L);
        Path region = WorldSaveLayout.regionDirectory(world, Level.OVERWORLD).resolve("r.0.0.mca");
        McaWriteSupport.writeChunks(region, Level.OVERWORLD, Map.of(pos, resaved));
        try (var db = ChunkDatabase.open(world, mirror.sourceId())) {
            assertTrue(
                    ChunkIndexFixtures.write(db, "minecraft:overworld", Map.of(pos, 100L), "world_mirror"));
        }
        var fileBefore = Files.readAllBytes(region);
        assertTrue(resolveSingle(mirror, pos, Level.OVERWORLD, true));
        assertFalse(java.util.Arrays.equals(fileBefore, Files.readAllBytes(region)));
        assertFalse(ConflictManager.hasConflict(world, pos, Level.OVERWORLD));
        assertEquals(100L, WorldMetadata.loadIfPresent(world).orElseThrow().lastSyncTime);
    }

    @Test
    void oneMalformedPendingReceiptDoesNotBlockTheRestOfItsRegion(@TempDir Path world) throws Exception {
        seedMetadata(world);
        var mirror = target(world);
        var rejected = new ChunkPos(0, 0);
        var good = new ChunkPos(1, 0);
        var corrupted = receiptedChunk(mirror, rejected, 1, 100L);
        corrupted.putLong("LastUpdate", 99L);
        var healthy = receiptedChunk(mirror, good, 2, 100L);
        assertEquals(Set.of(good),
                ConflictManager.stageConflicts(
                        world, Level.OVERWORLD, Map.of(rejected, corrupted, good, healthy), mirror.nodeId()));
        Path pending = ConflictManager.getConflictDir(world, Level.OVERWORLD).resolve("r.0.0.mca");
        McaWriteSupport.writeChunks(pending, Level.OVERWORLD, Map.of(rejected, corrupted));

        assertFalse(resolveAll(mirror, true));
        assertEquals(Set.of(rejected), ConflictManager.listConflicts(world, Level.OVERWORLD));
        assertEquals(ChunkCaptureReceipt.withoutReceipt(healthy),
                ChunkCaptureReceipt.withoutReceipt(readWorldChunk(world, good)));
    }

    @Test
    void oversizedConflictsCanBeListedAndResolvedWithoutLosingNeighbours(@TempDir Path world)
            throws Exception {
        ChunkPos largePos = new ChunkPos(0, 0);
        ChunkPos neighbour = new ChunkPos(1, 0);
        CompoundTag large = chunk(largePos, 1);
        byte[] payload = new byte[1_200_000];
        new Random(85L).nextBytes(payload);
        large.putByteArray("payload", payload);
        assertTrue(savePending(world, largePos, large, Level.OVERWORLD));
        assertTrue(savePending(world, neighbour, chunk(neighbour, 2), Level.OVERWORLD));
        assertTrue(ConflictManager.hasConflict(world, largePos, Level.OVERWORLD));
        assertEquals(Set.of(largePos, neighbour), ConflictManager.listConflicts(world, Level.OVERWORLD));
        assertEquals(2, ConflictManager.countAllConflicts(world));

        resolveSingle(target(world), largePos, Level.OVERWORLD, true);

        assertFalse(ConflictManager.hasConflict(world, largePos, Level.OVERWORLD));
        assertTrue(ConflictManager.hasConflict(world, neighbour, Level.OVERWORLD));
        assertEquals(large, readWorldChunk(world, largePos));
        assertFalse(
                Files.exists(ConflictManager.getConflictDir(world, Level.OVERWORLD).resolve("c.0.0.mcc")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void bulkResolutionHandlesEveryDimensionAndRemovesExternalPayloads(boolean overwrite, @TempDir Path world)
            throws Exception {
        var custom = ResourceKey.create(Registries.DIMENSION, Identifier.parse("example:nested/caves"));
        List<ResourceKey<Level>> dimensions = List.of(Level.OVERWORLD, Level.NETHER, Level.END, custom);
        ChunkPos pos = new ChunkPos(-33, 71);
        CompoundTag nbt = chunk(pos, 4);
        byte[] payload = new byte[1_100_000];
        new Random(93L).nextBytes(payload);
        nbt.putByteArray("payload", payload);
        for (var dimension : dimensions) {
            assertTrue(savePending(world, pos, nbt, dimension));
            assertEquals(Set.of(pos), ConflictManager.listConflicts(world, dimension));
        }
        assertEquals(4, ConflictManager.countAllConflicts(world));

        resolveAll(target(world), overwrite);

        assertEquals(0, ConflictManager.countAllConflicts(world));
        assertFalse(Files.exists(world.resolve(ConflictManager.CONFLICT_ROOT)));
        for (var dimension : dimensions) {
            Path directory = WorldSaveLayout.regionDirectory(world, dimension);
            if (overwrite)
                assertEquals(nbt, readWorldChunk(world, pos, dimension));
            else if (Files.exists(directory)) {
                try (var files = Files.list(directory)) {
                    assertEquals(0, files.count());
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void overwriteDoesNotHoldTheConflictLockWhileWaitingForTheWorldAndRetainsNewerConflicts(
            boolean bulk, @TempDir Path root) throws Exception {
        Path world = distinctLockWorld(root);
        ChunkPos pos = new ChunkPos(0, 0);
        Path worldRegion = WorldSaveLayout.regionDirectory(world, Level.OVERWORLD).resolve("r.0.0.mca");
        assertTrue(savePending(world, pos, chunk(pos, 1), Level.OVERWORLD));
        AtomicReference<Thread> resolvingThread = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Future<?> resolution;
            synchronized (McaWriteSupport.lockFor(worldRegion)) {
                resolution = executor.submit(() -> {
                    resolvingThread.set(Thread.currentThread());
                    started.countDown();
                    if (bulk)
                        org.junit.jupiter.api.Assertions.assertDoesNotThrow(
                                () -> resolveAll(target(world), true));
                    else
                        resolveSingle(target(world), pos, Level.OVERWORLD, true);
                });
                assertTrue(started.await(2, TimeUnit.SECONDS));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                while (resolvingThread.get().getState() != Thread.State.BLOCKED
                        && System.nanoTime() < deadline)
                    Thread.sleep(1L);
                assertEquals(Thread.State.BLOCKED, resolvingThread.get().getState());
                var saved = executor.submit(() -> savePending(world, pos, chunk(pos, 2), Level.OVERWORLD));
                assertTrue(saved.get(2, TimeUnit.SECONDS));
            }
            resolution.get(2, TimeUnit.SECONDS);
        }

        assertEquals(1, readWorldChunk(world, pos).getIntOr("marker", -1));
        assertTrue(ConflictManager.hasConflict(world, pos, Level.OVERWORLD));
        resolveSingle(target(world), pos, Level.OVERWORLD, true);
        assertEquals(2, readWorldChunk(world, pos).getIntOr("marker", -1));
        assertFalse(ConflictManager.hasConflict(world, pos, Level.OVERWORLD));
    }

    @Test
    void unknownTargetIdentityKeepsPendingConflicts(@TempDir Path world) throws Exception {
        ChunkPos pos = new ChunkPos(0, 0);
        assertTrue(savePending(world, pos, chunk(pos, 1), Level.OVERWORLD));
        var foreign = new io.github.billstark001.worldmirror.io.MirrorTarget(
                world, "mirror:other", "server:conflict-test");
        assertFalse(resolveSingle(foreign, pos, Level.OVERWORLD, true));
        assertTrue(ConflictManager.hasConflict(world, pos, Level.OVERWORLD));
        org.junit.jupiter.api.Assertions.assertThrows(IOException.class, () -> resolveAll(foreign, true));
    }

    @Test
    void invalidConflictEntriesAreUnavailableRatherThanEmpty(@TempDir Path world) throws Exception {
        Path directory = Files.createDirectories(ConflictManager.getConflictDir(world, Level.OVERWORLD));
        Files.createDirectory(directory.resolve("r.0.0.mca"));
        org.junit.jupiter.api.Assertions.assertThrows(
                IOException.class, () -> ConflictManager.countAllConflicts(world));
    }
}
