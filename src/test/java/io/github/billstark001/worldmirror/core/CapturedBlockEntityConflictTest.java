package io.github.billstark001.worldmirror.core;

import io.github.billstark001.worldmirror.conflict.ConflictManager;
import io.github.billstark001.worldmirror.conflict.ConflictResolver;
import io.github.billstark001.worldmirror.conflict.ManualResolver;
import io.github.billstark001.worldmirror.conflict.OverwriteResolver;
import io.github.billstark001.worldmirror.download.ChunkDatabase;
import io.github.billstark001.worldmirror.download.WorldGraph;
import io.github.billstark001.worldmirror.download.WorldMetadata;
import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.io.AnvilReader;
import io.github.billstark001.worldmirror.io.ChunkCaptureReceipt;
import io.github.billstark001.worldmirror.io.ChunkExporter;
import io.github.billstark001.worldmirror.io.ExportProgress;
import io.github.billstark001.worldmirror.io.McaWriteSupport;
import io.github.billstark001.worldmirror.io.MirrorTarget;
import io.github.billstark001.worldmirror.io.MirrorWorldgenAssets;
import io.github.billstark001.worldmirror.io.WorldSaveLayout;
import io.github.billstark001.worldmirror.io.WorldSettingsSnapshot;
import io.github.billstark001.worldmirror.io.WorldStructureCreator;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Capture knowledge must survive conflict staging without consulting a later live cache. */
class CapturedBlockEntityConflictTest {
    private static final String DIMENSION = "minecraft:overworld";
    private static ChunkPos pos;
    private static BlockPos chestPos;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        pos = new ChunkPos(0, 0);
        chestPos = new BlockPos(1, 64, 2);
    }

    @AfterEach
    void clearLiveObservations() {
        ContainerTracker.clear();
        ChunkListener.clear();
    }

    @Test
    void automaticAndApprovedWritesInstallTheSameCompatibleBlockEntities(@TempDir Path root)
            throws Exception {
        var old = chest();
        old.putString("CustomName", "persistent name");
        old.put("Items", items(7));
        var incoming = terrain("minecraft:chest", chest());
        var automatic = prepare(root.resolve("automatic"), terrain("minecraft:chest", old));
        var manual = prepare(root.resolve("manual"), terrain("minecraft:chest", old));

        assertEquals(1, export(automatic, incoming, Map.of(), new OverwriteResolver(), false).totalWritten());
        assertEquals(1, export(manual, incoming, Map.of(), new ManualResolver(), false).pendingConflicts());
        var direct = read(automatic);
        var pending = pending(manual);
        assertEquals(direct.get("block_entities"), pending.get("block_entities"));
        assertEquals(items(7), entity(pending).get("Items"));
        assertEquals("persistent name", entity(pending).getStringOr("CustomName", ""));
        assertEquals(ChunkCaptureReceipt.inputDigest(incoming), receipt(manual, pending).input().digest());

        approve(manual);
        assertEquals(direct.get("block_entities"), read(manual).get("block_entities"));
        assertFalse(ConflictManager.hasConflict(manual.folder(), pos, Level.OVERWORLD));
    }

    @Test
    void observedEmptyInventorySurvivesStagingReopenAndUnrelatedLiveInventory(@TempDir Path world)
            throws Exception {
        var old = chest();
        old.put("Items", items(7));
        var target = prepare(world, terrain("minecraft:chest", old));
        var incoming = terrain("minecraft:chest", chest());
        ContainerTracker.rememberOverlay(Level.OVERWORLD, chestPos, observedInventory(new ListTag()));
        var frozen = ContainerTracker.snapshotSavedData();
        ContainerTracker.rememberOverlay(Level.OVERWORLD, chestPos, observedInventory(items(12)));

        assertEquals(1, export(target, incoming, frozen, new ManualResolver(), false).pendingConflicts());
        assertTrue(entity(pending(target)).getListOrEmpty("Items").isEmpty());
        ContainerTracker.clear();
        ContainerTracker.rememberOverlay(Level.OVERWORLD, chestPos, observedInventory(items(20)));
        approve(target);

        assertTrue(entity(read(target)).getListOrEmpty("Items").isEmpty());
        assertEquals(items(20), ContainerTracker.getContainerData(Level.OVERWORLD, chestPos).get("Items"));
    }

    @Test
    void observedEmptyInventoryDoesNotRestoreAnOldLootTable(@TempDir Path world) throws Exception {
        var old = chest();
        old.putString("LootTable", "minecraft:chests/simple_dungeon");
        old.putLong("LootTableSeed", 17L);
        var target = prepare(world, terrain("minecraft:chest", old));
        var observations = Map.of(Level.OVERWORLD, Map.of(chestPos, observedInventory(new ListTag())));

        assertEquals(1,
                export(target, terrain("minecraft:chest", chest()), observations, new ManualResolver(), false)
                        .pendingConflicts());
        approve(target);

        var saved = entity(read(target));
        assertTrue(saved.contains("Items"));
        assertTrue(saved.getListOrEmpty("Items").isEmpty());
        assertFalse(saved.contains("LootTable"));
        assertFalse(saved.contains("LootTableSeed"));
    }

    @Test
    void differentBlocksAndBlockEntityTypesDoNotInheritOldChestFields(@TempDir Path root) throws Exception {
        for (var replacement : new String[] {"minecraft:oak_sign", "minecraft:trapped_chest"}) {
            var old = chest();
            old.put("Items", items(7));
            old.putString("CustomName", "old ordinary chest");
            var target = prepare(root.resolve(replacement.substring(replacement.indexOf(':') + 1)),
                    terrain("minecraft:chest", old));
            var record = chest();
            record.putString("id",
                    replacement.equals("minecraft:oak_sign") ? "minecraft:sign" : "minecraft:trapped_chest")
            ;

            assertEquals(1,
                    export(target, terrain(replacement, record), Map.of(), new ManualResolver(), false)
                            .pendingConflicts());
            approve(target);
            var saved = entity(read(target));
            assertFalse(saved.contains("Items"));
            assertFalse(saved.contains("CustomName"));
        }
    }

    @Test
    void authoritativeEmptyCandidateCannotRestoreAnOlderBlockEntity(@TempDir Path world) throws Exception {
        var old = chest();
        old.put("Items", items(7));
        var target = prepare(world, terrain("minecraft:chest", old));

        assertEquals(1,
                export(target, terrain("minecraft:air"), Map.of(), new ManualResolver(), true)
                        .pendingConflicts());
        assertTrue(pending(target).getListOrEmpty("block_entities").isEmpty());
        approve(target);
        assertTrue(read(target).getListOrEmpty("block_entities").isEmpty());
    }

    @Test
    void interruptedPreparedInstallationRecoversWithoutRewritingOrRepeatingTheMerge(@TempDir Path world)
            throws Exception {
        var old = chest();
        old.put("Items", items(7));
        var target = prepare(world, terrain("minecraft:chest", old));
        export(target, terrain("minecraft:chest", chest()), Map.of(), new ManualResolver(), false);
        var reviewed = ConflictManager.preview(target, Level.OVERWORLD, Set.of(pos)).get(pos);
        var installed = pending(target);
        var pendingReceipt = receipt(target, installed);
        var approval = new CaptureReceipt.Approval(reviewed.previousIndex(), reviewed.targetDigest());
        ChunkCaptureReceipt.write(installed,
                new CaptureReceipt(pendingReceipt.scope(), pendingReceipt.source(), pendingReceipt.time(),
                        pendingReceipt.editRevision(), pendingReceipt.input(), approval));
        McaWriteSupport.writeChunks(region(target), Level.OVERWORLD, Map.of(pos, installed));
        byte[] unchanged = Files.readAllBytes(region(target));
        ContainerTracker.rememberOverlay(Level.OVERWORLD, chestPos, observedInventory(items(20)));

        approve(target);

        assertArrayEquals(unchanged, Files.readAllBytes(region(target)));
        assertEquals(items(7), entity(read(target)).get("Items"));
        try (var db = ChunkDatabase.open(target.folder(), target.sourceId())) {
            var row = db.queryChunk(DIMENSION, pos);
            assertNull(row.completedAt());
            assertEquals(ChunkCaptureReceipt.payloadDigest(installed), row.payloadDigest());
        }
    }

    @Test
    void receiptlessLegacyCandidateKeepsItsStoredContentWithoutInventingOldObservationKnowledge(
            @TempDir Path world) throws Exception {
        var old = chest();
        old.put("Items", items(7));
        old.putString("CustomName", "local-only name");
        var target = prepare(world, terrain("minecraft:chest", old));
        var legacy = terrain("minecraft:chest", chest());
        assertTrue(ConflictManager.saveConflict(world, pos, legacy, Level.OVERWORLD));

        approve(target);

        assertEquals(legacy, read(target));
        assertFalse(entity(read(target)).contains("Items"));
        assertFalse(entity(read(target)).contains("CustomName"));
    }

    @Test
    void preparedPayloadBeyondTheExistingReviewBudgetCannotSettleOrReplaceAnOlderCandidate(
            @TempDir Path world) throws Exception {
        var old = chest();
        old.putByteArray("persistent_payload", new byte[32 * 1024 * 1024]);
        var target = prepare(world, terrain("minecraft:chest", old));
        var earlier = terrain("minecraft:chest", chest());
        earlier.putString("marker", "previous candidate");
        assertTrue(ConflictManager.saveConflict(world, pos, earlier, Level.OVERWORLD));
        Path candidate = ConflictManager.getConflictDir(world, Level.OVERWORLD).resolve("r.0.0.mca");
        byte[] pendingBefore = Files.readAllBytes(candidate);
        byte[] terrainBefore = Files.readAllBytes(region(target));
        var capture = new ChunkListener.CapturedChunk(terrain("minecraft:chest", chest()), 100L, 1L, false);
        var snapshot = ChunkListener.snapshotOf(Map.of(Level.OVERWORLD, Map.of(pos, capture)));

        try (var db = ChunkDatabase.open(world, target.sourceId())) {
            var result = ChunkExporter.exportChunks(
                    world, snapshot, Map.of(), Map.of(), new ManualResolver(), db, -1L, ExportProgress.NONE);
            assertFalse(result.chunkWritesSuccessful());
            assertTrue(result.settledRevisions().getOrDefault(Level.OVERWORLD, Map.of()).isEmpty());
            assertTrue(result.writtenRevisions().getOrDefault(Level.OVERWORLD, Map.of()).isEmpty());
            assertNull(db.queryChunk(DIMENSION, pos));
        }
        assertArrayEquals(pendingBefore, Files.readAllBytes(candidate));
        assertArrayEquals(terrainBefore, Files.readAllBytes(region(target)));
    }

    private static MirrorTarget prepare(Path world, CompoundTag local) throws Exception {
        assertTrue(WorldStructureCreator.createVoidWorld(
                world, "block entity preparation", WorldSettingsSnapshot.defaults()));
        var metadata = WorldMetadata.create("mirror:block-entities", WorldGraph.Kind.MIRROR,
                "remote:block-entities", WorldGraph.Role.SYNC, "server:block-entities");
        metadata.markWorldgenCurrent(SharedConstants.getCurrentVersion().dataVersion().version(),
                MirrorWorldgenAssets.ASSET_REVISION);
        ChunkDatabase.initialize(world, metadata.sourceId);
        assertTrue(metadata.save(world));
        var target = new MirrorTarget(world, metadata.nodeId, metadata.sourceId);
        McaWriteSupport.writeChunks(region(target), Level.OVERWORLD, Map.of(pos, local));
        return target;
    }

    private static ChunkExporter.ExportResult export(MirrorTarget target, CompoundTag incoming,
            Map<net.minecraft.resources.ResourceKey<Level>, Map<BlockPos, CompoundTag>> observations,
            ConflictResolver resolver, boolean authoritativeEmpty) throws Exception {
        var capture = new ChunkListener.CapturedChunk(incoming, 100L, 1L, authoritativeEmpty);
        var snapshot = ChunkListener.snapshotOf(Map.of(Level.OVERWORLD, Map.of(pos, capture)));
        try (var db = ChunkDatabase.open(target.folder(), target.sourceId())) {
            var result = ChunkExporter.exportChunks(target.folder(), snapshot, Map.of(), observations,
                    resolver, db, -1L, ExportProgress.NONE);
            assertTrue(result.chunkWritesSuccessful());
            assertFalse(result.unreadableChunks().getOrDefault(Level.OVERWORLD, Set.of()).contains(pos));
            return result;
        }
    }

    private static void approve(MirrorTarget target) throws Exception {
        var reviewed = ConflictManager.preview(target, Level.OVERWORLD, Set.of(pos));
        assertEquals(Set.of(pos), reviewed.keySet());
        assertEquals(ConflictManager.Outcome.APPLIED,
                ConflictManager.resolve(target, Level.OVERWORLD, reviewed, true).get(pos));
    }

    private static CaptureReceipt receipt(MirrorTarget target, CompoundTag chunk) {
        return ChunkCaptureReceipt.read(
                chunk, new CaptureReceipt.Scope(target.nodeId(), target.sourceId(), DIMENSION, 0, 0));
    }

    private static CompoundTag read(MirrorTarget target) throws Exception {
        return AnvilReader.readChunk(region(target), pos);
    }

    private static CompoundTag pending(MirrorTarget target) throws Exception {
        return AnvilReader.readChunk(
                ConflictManager.getConflictDir(target.folder(), Level.OVERWORLD).resolve("r.0.0.mca"), pos);
    }

    private static Path region(MirrorTarget target) {
        return WorldSaveLayout.regionDirectory(target.folder(), Level.OVERWORLD).resolve("r.0.0.mca");
    }

    private static CompoundTag chest() {
        var record = new CompoundTag();
        record.putString("id", "minecraft:chest")
        ;
        record.putInt("x", chestPos.getX())
        ;
        record.putInt("y", chestPos.getY())
        ;
        record.putInt("z", chestPos.getZ())
        ;
        return record;
    }

    private static CompoundTag observedInventory(ListTag items) {
        var observation = new CompoundTag();
        observation.putString("id", "minecraft:chest");
        observation.putString(ContainerTracker.BLOCK_ID, "minecraft:chest");
        observation.put("Items", items);
        return observation;
    }

    private static ListTag items(int count) {
        var item = new CompoundTag();
        item.putString("id", "minecraft:diamond");
        item.putByte("Slot", (byte) 0);
        item.putInt("count", count);
        var items = new ListTag();
        items.add(item);
        return items;
    }

    private static CompoundTag entity(CompoundTag chunk) {
        return chunk.getListOrEmpty("block_entities").getCompound(0).orElseThrow();
    }

    private static CompoundTag terrain(String block, CompoundTag... records) {
        var chunk = new CompoundTag();
        chunk.putInt("DataVersion", SharedConstants.getCurrentVersion().dataVersion().version());
        chunk.putInt("xPos", 0);
        chunk.putInt("zPos", 0);
        chunk.putString("Status", "minecraft:full");
        var entities = new ListTag();
        for (var record : records) entities.add(record);
        chunk.put("block_entities", entities);
        var palette = new ListTag();
        palette.add(StringTag.valueOf(block));
        var states = new CompoundTag();
        states.put("palette", palette);
        var section = new CompoundTag();
        section.putByte("Y", (byte) 4);
        section.put("block_states", states);
        var sections = new ListTag();
        sections.add(section);
        chunk.put("sections", sections);
        return chunk;
    }
}
