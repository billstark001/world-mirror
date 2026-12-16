package io.github.billstark001.worldmirror.download;

import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.conflict.ConflictResolver;
import io.github.billstark001.worldmirror.conflict.OverwriteResolver;
import io.github.billstark001.worldmirror.core.ChunkListener;
import io.github.billstark001.worldmirror.core.EntityTracker;
import io.github.billstark001.worldmirror.io.ExportProgress;
import io.github.billstark001.worldmirror.io.McaWriteSupport;
import io.github.billstark001.worldmirror.io.WorldSaveLayout;
import io.github.billstark001.worldmirror.io.WorldWriteLock;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Export transactions against temporary native regions, metadata, and SQLite. */
class ExportTransactionTest {
    @Test
    void aDamagedNeighborCannotAuthorizeHeaderRepairOrEraseHealthyReceipts(@TempDir Path world)
            throws Exception {
        assertTrue(write(terrain(1), world, new OverwriteResolver()).metadataCommitted());
        Path file =
                io.github.billstark001.worldmirror.io.WorldSaveLayout.regionDirectory(world, Level.OVERWORLD)
                        .resolve("r.0.0.mca");
        byte[] bytes = Files.readAllBytes(file);
        java.nio.ByteBuffer.wrap(bytes).putInt(4, 1 << 8 | 1); // Neighbor illegally overlaps the header.
        Files.write(file, bytes);
        var outcome = write(terrain(2), world, new OverwriteResolver());
        assertEquals(0, outcome.result().totalWritten());
        assertTrue(outcome.remaining().hasTerrain());
        assertArrayEquals(bytes, Files.readAllBytes(file));
        assertEquals(Set.of(new ChunkPos(1, 0)), outcome.result().unreadableChunks().get(Level.OVERWORLD));
        ChunkIndexFixtures.create(world, "server:transaction");
        try (var db = ChunkDatabase.open(world, "server:transaction")) {
            assertTrue(io.github.billstark001.worldmirror.download.ChunkIndexFixtures.blocked(
                    db, "minecraft:overworld", new ChunkPos(0, 0), "world_mirror", 100L));
        }
    }

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void lockedTargetRetainsTheExactWorkAndRetriesWithTheOriginalCaptureTime(@TempDir Path world)
            throws Exception {
        var work = terrain(1);
        ExportTestTargets.reserve(world, work);
        var claim = MirrorClaim.read(world);
        MirrorExportTransaction.ExportOutcome blocked;
        try (var lock = WorldWriteLock.acquireDirectory(world)) {
            blocked = write(work, world, new OverwriteResolver());
            assertFalse(blocked.successful());
            assertFalse(blocked.indexCommitted());
            assertSame(work, blocked.remaining());
            assertEquals(claim, MirrorClaim.read(world));
            assertFalse(Files.exists(world.resolve("level.dat")));
        }

        var written = write(blocked.remaining(), world, new OverwriteResolver());
        assertTrue(written.successful());
        assertEquals(1, written.result().totalWritten());
        assertNull(MirrorClaim.read(world));
        ChunkIndexFixtures.create(world, work.context().session().target().sourceId());
        try (var db = ChunkDatabase.open(world, work.context().session().target().sourceId())) {
            assertEquals(100L, db.queryAll("minecraft:overworld").getFirst().updateTime());
        }
    }

    @Test
    void liveSyncUsesTheReplayPriorityAndOnlyReplacesItWithANewerCaptureAtEqualPriority(@TempDir Path world)
            throws Exception {
        String dimension = "minecraft:overworld";
        var pos = new ChunkPos(0, 0);
        assertTrue(write(terrain(1), world, new OverwriteResolver()).successful());
        ChunkIndexFixtures.create(world, "server:transaction");
        try (var db = ChunkDatabase.open(world, "server:transaction")) {
            assertTrue(ChunkIndexFixtures.write(db, dimension, Map.of(pos, 100L), "replay_import"));
        }
        Path index = world.resolve("data/world_mirror.sqlite");
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + index);
                var sql = connection.createStatement()) {
            sql.executeUpdate("UPDATE update_sources SET priority=5 WHERE update_source='replay_import'");
        }
        var blocked = write(terrain(2), world, new OverwriteResolver());
        assertTrue(blocked.successful());
        assertEquals(0, blocked.result().totalWritten());
        ChunkIndexFixtures.create(world, "server:transaction");
        try (var db = ChunkDatabase.open(world, "server:transaction")) {
            assertEquals("replay_import", db.queryAll(dimension).getFirst().updateSource());
        }

        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + index);
                var sql = connection.createStatement()) {
            sql.executeUpdate("UPDATE update_sources SET priority=10 WHERE update_source='replay_import'");
        }
        assertEquals(0, write(terrain(1), world, new OverwriteResolver()).result().totalWritten());
        var written = write(terrain(2), world, new OverwriteResolver());
        assertTrue(written.successful());
        assertEquals(1, written.result().totalWritten());
        ChunkIndexFixtures.create(world, "server:transaction");
        try (var db = ChunkDatabase.open(world, "server:transaction")) {
            var row = db.queryAll(dimension).getFirst();
            assertEquals("world_mirror", row.updateSource());
            assertEquals(200L, row.updateTime());
        }
    }

    @Test
    void equalFullTerrainAdvancesItsReceiptWithoutRewritingTheRegion(@TempDir Path world) throws Exception {
        var pos = new ChunkPos(0, 0);
        var chunk = new CompoundTag();
        chunk.putString("Status", "minecraft:full");
        chunk.putLong("LastUpdate", 1_000L);
        chunk.put("block_ticks", new ListTag());
        chunk.put("fluid_ticks", new ListTag());

        assertEquals(1, write(terrain(1, chunk), world, new OverwriteResolver()).result().totalWritten());
        Path region = WorldSaveLayout.regionDirectory(world, Level.OVERWORLD).resolve("r.0.0.mca");
        byte[] before = Files.readAllBytes(region);
        var beforeTime = Files.getLastModifiedTime(region);
        var later = chunk.copy();
        later.putLong("LastUpdate", 2000L);
        var outcome = write(terrain(2, later), world, new OverwriteResolver());

        assertTrue(outcome.successful());
        assertFalse(outcome.remaining().hasTerrain());
        assertEquals(0, outcome.result().totalWritten());
        assertEquals(1, outcome.result().totalReused());
        assertEquals(Map.of(pos, 2L), outcome.durableWritten().get(Level.OVERWORLD));
        assertArrayEquals(before, Files.readAllBytes(region));
        assertEquals(beforeTime, Files.getLastModifiedTime(region));
        ChunkIndexFixtures.create(world, "server:transaction");
        try (var db = ChunkDatabase.open(world, "server:transaction")) {
            assertEquals(200L, db.queryChunk("minecraft:overworld", pos).updateTime());
        }
        assertEquals(200L, WorldMetadata.loadIfPresent(world).orElseThrow().lastSyncTime);
    }

    @Test
    void reuseRequiresMatchingNativeContentBeyondASaveTime(@TempDir Path world) throws Exception {
        var chunk = new CompoundTag();
        chunk.putString("Status", "minecraft:full");
        chunk.putLong("LastUpdate", 1000L);
        var scheduled = new CompoundTag();
        scheduled.putString("i", "minecraft:water");
        var fluidTicks = new ListTag();
        fluidTicks.add(scheduled);
        chunk.put("block_ticks", new ListTag());
        chunk.put("fluid_ticks", fluidTicks);

        assertEquals(1, write(terrain(1, chunk), world, new OverwriteResolver()).result().totalWritten());
        var later = chunk.copy();
        later.putLong("LastUpdate", 2000L);
        var outcome = write(terrain(2, later), world, new OverwriteResolver());
        assertTrue(outcome.successful());
        assertEquals(1, outcome.result().totalWritten());
        assertEquals(0, outcome.result().totalReused());
    }

    @Test
    void mismatchedLocalSlotNeverAuthorizesOneOfItsClaims(@TempDir Path world) throws Exception {
        var pos = new ChunkPos(0, 0);
        assertTrue(write(terrain(1), world, new OverwriteResolver()).successful());
        Path region = WorldSaveLayout.regionDirectory(world, Level.OVERWORLD).resolve("r.0.0.mca");
        var relocated = new CompoundTag();
        relocated.putInt("xPos", -1);
        relocated.putInt("zPos", 0);
        McaWriteSupport.writeChunks(region, Level.OVERWORLD, Map.of(pos, relocated));
        byte[] before = Files.readAllBytes(region);

        var outcome = write(terrain(2), world, new OverwriteResolver());
        assertFalse(outcome.successful());
        assertTrue(outcome.remaining().hasTerrain());
        assertEquals(Set.of(pos), outcome.result().unreadableChunks().get(Level.OVERWORLD));
        assertArrayEquals(before, Files.readAllBytes(region));
    }

    @Test
    void incompleteIncomingCoordinatesRetainTheExistingTerrainAndDurability(@TempDir Path world)
            throws Exception {
        var pos = new ChunkPos(0, 0);
        assertTrue(write(terrain(1), world, new OverwriteResolver()).successful());
        Path region = WorldSaveLayout.regionDirectory(world, Level.OVERWORLD).resolve("r.0.0.mca");
        byte[] before = Files.readAllBytes(region);
        var incoming = new CompoundTag();
        incoming.putInt("xPos", 0);

        var outcome = write(terrain(2, incoming), world, new OverwriteResolver());
        assertFalse(outcome.successful());
        assertTrue(outcome.remaining().hasTerrain());
        assertTrue(outcome.result().unreadableChunks().get(Level.OVERWORLD).isEmpty());
        assertArrayEquals(before, Files.readAllBytes(region));
        ChunkIndexFixtures.create(world, "server:transaction");
        try (var db = ChunkDatabase.open(world, "server:transaction")) {
            assertEquals(100L, db.queryChunk("minecraft:overworld", pos).updateTime());
        }
    }

    @Test
    void failedEntityRegionsDoNotBlockSuccessiveTerrainAndMetadataCommits(@TempDir Path world)
            throws Exception {
        Path entities = io.github.billstark001.worldmirror.io.WorldSaveLayout
                                .dimensionDirectory(world, Level.OVERWORLD)
                                .resolve("entities/r.0.0.mca");
        Files.createDirectories(entities.getParent());
        byte[] corrupt = {1, 2, 3, 4, 5};
        Files.write(entities, corrupt);
        UUID uuid = new UUID(88, 1);
        CompoundTag entity = new CompoundTag();
        entity.putString("id", "minecraft:pig");
        entity.putIntArray("UUID", net.minecraft.core.UUIDUtil.uuidToIntArray(uuid));
        var update = new EntityTracker.ChunkUpdate(1, EntityTracker.Observation.PARTIAL,
                Map.of(uuid, new EntityTracker.EntityRecord(uuid, Set.of(uuid), entity)), Set.of());
        var status = new ExportStatusStore();
        ExportWork.Frozen remaining = null;
        for (int revision = 1; revision <= 2; revision++) {
            var base = terrain(revision);
            var work = new ExportWork.Frozen(base.context(), base.terrain(),
                    Map.of(Level.OVERWORLD, Map.of(new ChunkPos(0, 0), update)), Map.of(), 0,
                    OptionalLong.empty());
            status.queued(work);
            var phases = new java.util.ArrayList<ExportProgress.Part>();
            var outcome = MirrorExportTransaction.write(work,
                    ()
                            -> ExportTestTargets.reserve(world, work),
                    new OverwriteResolver(), -1L, (part, dimension, chunks) -> {
                        status.writing(work, part, dimension, chunks);
                        phases.add(part);
                        assertEquals(ExportStatus.State.WRITING,
                                status.inRange(work.context().session().id(), dimension, 0, 0, 0, 0)
                                        .getFirst()
                                        .state());
                    });
            assertEquals(
                    java.util.List.of(ExportProgress.Part.TERRAIN, ExportProgress.Part.ENTITIES), phases);
            assertEquals(1, status.finish(work, outcome).counts().partial());
            remaining = outcome.remaining();
            assertTrue(outcome.result().chunkWritesSuccessful());
            assertFalse(outcome.result().entityWritesSuccessful());
            assertTrue(outcome.indexCommitted());
            assertTrue(outcome.metadataCommitted());
            assertFalse(outcome.remaining().hasTerrain());
            assertTrue(outcome.remaining().hasEntities());
            assertEquals(revision * 100L, WorldMetadata.loadIfPresent(world).orElseThrow().lastSyncTime);
            assertArrayEquals(corrupt, Files.readAllBytes(entities));
        }
        Files.delete(entities);
        var retry = remaining.retry();
        assertFalse(retry.hasTerrain(), "entity recovery must not rewrite committed terrain");
        status.queued(retry);
        var recovered = write(retry, world, new OverwriteResolver());
        assertTrue(recovered.successful());
        assertEquals(0, recovered.result().totalWritten());
        assertTrue(status.finish(retry, recovered).settled());
        assertEquals(1, status.health(retry.context().session().id()).counts().succeeded());
    }

    @Test
    void indexFailureRetainsVerifiedTerrainUntilItsReceiptIsCommitted(@TempDir Path world) throws Exception {
        var status = new ExportStatusStore();
        assertTrue(write(terrain(1), world, new OverwriteResolver()).successful());
        Path database = world.resolve(io.github.billstark001.worldmirror.format.MirrorFormat.DATABASE_FILE);
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database.toAbsolutePath());
                var sql = connection.createStatement()) {
            sql.execute(
                    "CREATE TRIGGER reject_capture BEFORE INSERT ON chunks BEGIN SELECT RAISE(FAIL, 'injected'); END");
            var work = terrain(2);
            status.queued(work);
            var failed = write(work, world, new OverwriteResolver());
            assertEquals(1, status.finish(work, failed).counts().failed());
            assertEquals(
                    ExportStatus.FailureStage.INDEX, status.health(work.context().session().id()).stage());
            assertTrue(failed.result().chunkWritesSuccessful());
            assertFalse(failed.indexCommitted());
            assertTrue(failed.durableWritten().isEmpty());
            assertTrue(failed.remaining().hasTerrain());
            assertEquals(100L, WorldMetadata.loadIfPresent(world).orElseThrow().lastSyncTime);
            sql.execute("DROP TRIGGER reject_capture");
            var retry = write(failed.remaining().retry(), world, new OverwriteResolver());
            assertTrue(retry.successful());
            assertFalse(retry.remaining().hasTerrain());
            assertEquals(200L, WorldMetadata.loadIfPresent(world).orElseThrow().lastSyncTime);
            assertTrue(status.finish(failed.remaining(), retry).settled());
        }
    }

    @Test
    void metadataFailureKeepsOnlyTheDurableTimeForAMetadataOnlyRetry(@TempDir Path world) throws Exception {
        var status = new ExportStatusStore();
        assertTrue(write(terrain(1), world, new OverwriteResolver()).successful());
        Path metadata = world.resolve(MirrorFormat.METADATA_FILE),
             backup = world.resolve("metadata-backup.json");
        ConflictResolver obstructMetadataAfterInspection = context -> {
            try {
                Files.move(metadata, backup);
                Files.createDirectory(metadata);
                Files.writeString(metadata.resolve("blocker"), "injected metadata failure");
            } catch (java.io.IOException failure) {
                throw new UncheckedIOException(failure);
            }
            return ConflictResolver.Decision.WRITE;
        };
        var work = terrain(2);
        status.queued(work);
        var failed = write(work, world, obstructMetadataAfterInspection);
        var health = status.finish(work, failed);
        assertEquals(1, health.counts().partial());
        assertTrue(health.blocked());
        assertEquals(ExportStatus.FailureStage.METADATA, health.stage());
        assertTrue(failed.result().chunkWritesSuccessful());
        assertTrue(failed.indexCommitted());
        assertFalse(failed.metadataCommitted());
        assertFalse(failed.remaining().hasTerrain());
        assertEquals(200L, failed.remaining().durableCaptureTime());
        Files.delete(metadata.resolve("blocker"));
        Files.delete(metadata);
        Files.move(backup, metadata);
        var retry = write(failed.remaining().retry(), world, new OverwriteResolver());
        assertTrue(retry.successful());
        assertEquals(0, retry.result().totalWritten());
        assertEquals(200L, WorldMetadata.loadIfPresent(world).orElseThrow().lastSyncTime);
        assertTrue(status.finish(failed.remaining(), retry).settled());
    }

    @Test
    void unchangedMetadataSkipsReplacementButStillRequiresTheInspectedDocument(@TempDir Path world)
            throws Exception {
        assertTrue(write(terrain(1), world, new OverwriteResolver()).successful());
        Path metadata = world.resolve(MirrorFormat.METADATA_FILE);
        Files.setLastModifiedTime(metadata, java.nio.file.attribute.FileTime.fromMillis(1_000L));
        var originalTime = Files.getLastModifiedTime(metadata);
        assertTrue(write(terrain(1), world, new OverwriteResolver()).successful());
        assertEquals(originalTime, Files.getLastModifiedTime(metadata));

        var blocked = write(terrain(2), world, context -> {
            try {
                Files.move(metadata, world.resolve("metadata-backup.json"));
                Files.createDirectory(metadata);
            } catch (java.io.IOException failure) {
                throw new UncheckedIOException(failure);
            }
            return ConflictResolver.Decision.KEEP;
        });
        assertTrue(blocked.indexCommitted());
        assertFalse(blocked.metadataCommitted());
        assertTrue(Files.isDirectory(metadata));
    }

    @Test
    void changedTargetIdentityCannotAuthorizeAnotherSourcesWrite(@TempDir Path world) throws Exception {
        assertTrue(write(terrain(1), world, new OverwriteResolver()).successful());
        var metadata = WorldMetadata.loadIfPresent(world).orElseThrow();
        metadata.sourceId = "server:other";
        ChunkIndexFixtures.create(world, metadata.sourceId);
        assertTrue(metadata.save(world));
        var outcome = write(terrain(2), world, new OverwriteResolver());
        assertFalse(outcome.successful());
        assertEquals(0, outcome.result().totalWritten());
        assertTrue(outcome.remaining().hasTerrain());
        assertEquals("server:other", WorldMetadata.loadIfPresent(world).orElseThrow().sourceId);
    }

    private static ExportWork.Frozen terrain(int revision) {
        CompoundTag nbt = new CompoundTag();
        nbt.putInt("marker", revision);
        return terrain(revision, nbt);
    }

    private static ExportWork.Frozen terrain(int revision, CompoundTag nbt) {
        nbt = nbt.copy();
        if (!nbt.contains("xPos") && !nbt.contains("zPos")) {
            nbt.putInt("xPos", 0);
            nbt.putInt("zPos", 0);
        }
        var snapshot = ChunkListener.snapshotOf(Map.of(Level.OVERWORLD,
                Map.of(new ChunkPos(0, 0),
                        new ChunkListener.CapturedChunk(nbt, revision * 100L, revision, false))));
        return new ExportWork.Frozen(new ExportWork.Context(ExportWork.Trigger.STOP, false,
                                             ExportTestTargets.session("server:transaction")),
                snapshot, Map.of(), Map.of(), 0, OptionalLong.empty());
    }

    private static MirrorExportTransaction.ExportOutcome write(
            ExportWork.Frozen work, Path world, ConflictResolver resolver) {
        return MirrorExportTransaction.write(
                work, () -> ExportTestTargets.reserve(world, work), resolver, -1L, ExportProgress.NONE);
    }
    @Test
    void preparingAnotherDimensionCannotEraseEarlierTerrainReceipts(@TempDir Path world) throws Exception {
        var original = terrain(1);
        var dimensions = new java.util.HashMap<net.minecraft.resources.ResourceKey<Level>,
                Map<ChunkPos, ChunkListener.CapturedChunk>>();
        for (var dimension : java.util.List.of(Level.OVERWORLD, Level.NETHER, Level.END)) {
            dimensions.put(dimension, original.terrain().chunks().get(Level.OVERWORLD));
        }
        var snapshot = ChunkListener.snapshotOf(dimensions);
        var bad = new java.util.ArrayList<>(snapshot.chunks().keySet()).getLast();
        Path blocked = io.github.billstark001.worldmirror.io.WorldSaveLayout.regionDirectory(world, bad);
        Files.createDirectories(blocked.getParent());
        Files.writeString(blocked, "not a directory");
        var work = new ExportWork.Frozen(
                original.context(), snapshot, Map.of(), Map.of(), 0, OptionalLong.empty());
        var outcome = write(work, world, new OverwriteResolver());
        assertEquals(2, outcome.result().totalWritten());
        assertTrue(outcome.indexCommitted());
        assertEquals(1, outcome.remaining().terrainCount());
        assertTrue(outcome.remaining().terrain().chunks().containsKey(bad));
    }

    @Test
    void invalidEntityDimensionDoesNotEraseDurableTerrain(@TempDir Path world) throws Exception {
        var original = terrain(1);
        var invalid =
                net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
                        net.minecraft.resources.Identifier.parse("audit:../escape"));
        var work = new ExportWork.Frozen(original.context(), original.terrain(),
                Map.of(invalid,
                        Map.of(new ChunkPos(0, 0),
                                new EntityTracker.ChunkUpdate(
                                        2, EntityTracker.Observation.COMPLETE, Map.of(), Set.of()))),
                Map.of(), 0, OptionalLong.empty());
        var outcome = write(work, world, new OverwriteResolver());
        assertEquals(1, outcome.result().totalWritten());
        assertTrue(outcome.indexCommitted());
        assertFalse(outcome.remaining().hasTerrain());
        assertTrue(outcome.remaining().hasEntities());
    }

    @Test
    void corruptOptionalClocksPreserveTheirBytesAndAllowTerrain(@TempDir Path world) throws Exception {
        assertTrue(write(terrain(1), world, new OverwriteResolver()).successful());
        Path clock = world.resolve("data/minecraft/world_clocks.dat");
        Files.createDirectories(clock.getParent());
        byte[] corrupt = {1, 2, 3};
        Files.write(clock, corrupt);
        var outcome = write(terrain(2), world, new OverwriteResolver());
        assertTrue(outcome.successful());
        assertEquals(1, outcome.result().totalWritten());
        assertArrayEquals(corrupt, Files.readAllBytes(clock));
    }

    @Test
    void failedRuleReadsNeitherWriteTerrainNorDeleteProtectedClaims(@TempDir Path world) throws Exception {
        assertTrue(write(terrain(1), world, new OverwriteResolver()).successful());
        try (var connection = DriverManager.getConnection(
                     "jdbc:sqlite:" + world.resolve("data/world_mirror.sqlite"));
                var sql = connection.createStatement()) {
            sql.execute("UPDATE chunks SET update_source='player'");
        }
        var work = terrain(2);
        var outcome = MirrorExportTransaction.write(work,
                ()
                        -> ExportTestTargets.reserve(world, work),
                new OverwriteResolver(), -1L, (part, dimension, chunks) -> {
                    try (var connection = DriverManager.getConnection(
                                 "jdbc:sqlite:" + world.resolve("data/world_mirror.sqlite"));
                            var sql = connection.createStatement()) {
                        sql.execute("DROP TABLE update_sources");
                    } catch (java.sql.SQLException failure) {
                        throw new IllegalStateException(failure);
                    }
                });
        assertEquals(0, outcome.result().totalWritten());
        assertTrue(outcome.remaining().hasTerrain());
        assertTrue(outcome.result().unreadableChunks().values().stream().allMatch(Set::isEmpty));
        org.junit.jupiter.api.Assertions.assertThrows(
                java.sql.SQLException.class, () -> ChunkDatabase.open(world, "server:transaction"));
        try (var connection = DriverManager.getConnection(
                     "jdbc:sqlite:" + world.resolve("data/world_mirror.sqlite"));
                var sql = connection.createStatement();
                var rows = sql.executeQuery("SELECT update_source FROM chunks")) {
            assertTrue(rows.next());
            assertEquals("player", rows.getString(1));
        }
    }
}
