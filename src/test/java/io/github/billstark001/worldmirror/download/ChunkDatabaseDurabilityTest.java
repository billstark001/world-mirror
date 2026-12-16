package io.github.billstark001.worldmirror.download;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkDatabaseDurabilityTest {
    static {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void recordsEachCapturedTimestampAndNeverRegressesIt(@TempDir Path world) throws Exception {
        ChunkPos older = new ChunkPos(1, 2);
        ChunkPos newer = new ChunkPos(3, 4);
        ChunkIndexFixtures.create(world, "server:test");
        try (ChunkDatabase db = ChunkDatabase.open(world, "server:test")) {
            assertTrue(ChunkIndexFixtures.write(
                    db, "minecraft:overworld", Map.of(older, 100L, newer, 200L), "world_mirror"));

            assertFalse(io.github.billstark001.worldmirror.download.ChunkIndexFixtures.blocked(
                    db, "minecraft:overworld", 1, 2, "world_mirror", 150L));
            assertTrue(io.github.billstark001.worldmirror.download.ChunkIndexFixtures.blocked(
                    db, "minecraft:overworld", 3, 4, "world_mirror", 150L));

            assertTrue(
                    ChunkIndexFixtures.write(db, "minecraft:overworld", Map.of(newer, 50L), "world_mirror"));
            assertTrue(io.github.billstark001.worldmirror.download.ChunkIndexFixtures.blocked(
                    db, "minecraft:overworld", 3, 4, "world_mirror", 150L));
        }
    }

    @Test
    void removesOnlyUnreadableDurabilityClaims(@TempDir Path world) throws Exception {
        ChunkPos unreadable = new ChunkPos(1, 2);
        ChunkPos healthy = new ChunkPos(3, 4);
        ChunkIndexFixtures.create(world, "server:test");
        try (ChunkDatabase db = ChunkDatabase.open(world, "server:test")) {
            assertTrue(ChunkIndexFixtures.write(
                    db, "minecraft:overworld", Map.of(unreadable, 100L, healthy, 100L), "world_mirror"));

            assertTrue(db.removeUnreadableUpdates("minecraft:overworld", Set.of(unreadable)));

            assertFalse(io.github.billstark001.worldmirror.download.ChunkIndexFixtures.blocked(
                    db, "minecraft:overworld", 1, 2, "world_mirror", 50L));
            assertTrue(io.github.billstark001.worldmirror.download.ChunkIndexFixtures.blocked(
                    db, "minecraft:overworld", 3, 4, "world_mirror", 50L));
        }
    }

    @Test
    void preservesFullChunkCoordinatesWithoutBlockCoordinateOverflow(@TempDir Path world) throws Exception {
        ChunkPos chunk = new ChunkPos(Integer.MAX_VALUE, Integer.MIN_VALUE);
        ChunkIndexFixtures.create(world, "server:test");
        try (ChunkDatabase db = ChunkDatabase.open(world, "server:test")) {
            assertTrue(
                    ChunkIndexFixtures.write(db, "minecraft:overworld", Map.of(chunk, 100L), "world_mirror"));
            assertTrue(io.github.billstark001.worldmirror.download.ChunkIndexFixtures.blocked(
                    db, "minecraft:overworld", Integer.MAX_VALUE, Integer.MIN_VALUE, "world_mirror", 50L));
            assertTrue(io.github.billstark001.worldmirror.download.ChunkIndexFixtures.blocked(
                    db, "minecraft:overworld", chunk, "world_mirror", 50L));
            assertTrue(db.removeUnreadableUpdates("minecraft:overworld", Set.of(chunk)));
            assertTrue(db.queryAll("minecraft:overworld").isEmpty());
        }
    }

    @Test
    void importsValidLegacyEntriesAlongsideMalformedOrNullKeys(@TempDir Path world) throws Exception {
        Map<String, Long> entries = new HashMap<>();
        entries.put(null, 1L);
        entries.put("bad", 2L);
        entries.put("minecraft:overworld|1,2", 100L);
        entries.put("minecraft:overworld|3,4", null);
        entries.put("minecraft:overworld|5,6,7", 200L);
        try (var connection = ChunkDatabase.openWritableConnection(world)) {
            io.github.billstark001.worldmirror.format.ChunkIndexStore.initialize(connection);
            io.github.billstark001.worldmirror.legacy.LegacyChunkTimes.importInto(
                    connection, "server:test", entries);
        }
        ChunkIndexFixtures.create(world, "server:test");
        try (ChunkDatabase db = ChunkDatabase.open(world, "server:test")) {
            assertEquals(1, db.queryAll("minecraft:overworld").size());
            assertTrue(io.github.billstark001.worldmirror.download.ChunkIndexFixtures.blocked(
                    db, "minecraft:overworld", 1, 2, "world_mirror", 50L));
        }
    }
}
