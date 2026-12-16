package io.github.billstark001.worldmirror.download;

import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import net.minecraft.world.level.ChunkPos;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
/** Explicit unknown-provenance rows used to construct persistence test fixtures. */
public final class ChunkIndexFixtures {
    private ChunkIndexFixtures() {}
    public static ChunkRecord row(int x, int z, long time, String source) {
        return new ChunkRecord(x, z, time, source, null, null, null, null, null, null, null);
    }
    public static void create(java.nio.file.Path world, String source) {
        if (java.nio.file.Files.exists(
                    world.resolve(io.github.billstark001.worldmirror.format.MirrorFormat.DATABASE_FILE)))
            return;
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> ChunkDatabase.initialize(world, source));
    }
    public static boolean blocked(ChunkDatabase db, String dimension, int x, int z, String source, long time)
            throws SQLException {
        var coordinate = new io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkCoordinate(x, z);
        var reason = db.assessUpdate(new io.github.billstark001.worldmirror.format.ChunkUpdate(
                                             dimension, coordinate, time, source, null, null))
                             .reason();
        return reason != io.github.billstark001.worldmirror.format.ChunkUpdatePolicy.Reason.UNINDEXED
                && reason != io.github.billstark001.worldmirror.format.ChunkUpdatePolicy.Reason.ELIGIBLE;
    }
    public static boolean blocked(ChunkDatabase db, String dimension, ChunkPos pos, String source, long time)
            throws SQLException {
        return blocked(db, dimension, pos.getRegionX() * 32 + pos.getRegionLocalX(),
                pos.getRegionZ() * 32 + pos.getRegionLocalZ(), source, time);
    }
    public static boolean write(
            ChunkDatabase db, String dimension, Map<ChunkPos, Long> times, String source) {
        try {
            Map<ChunkPos, ChunkRecord> expected = new HashMap<>();
            Map<ChunkPos, ChunkRecord> saved = new HashMap<>();
            for (var entry : times.entrySet()) {
                var pos = entry.getKey();
                var prior = db.queryChunk(dimension, pos);
                if (prior != null && prior.updateTime() > entry.getValue())
                    continue;
                if (prior != null)
                    expected.put(pos, prior);
                saved.put(pos,
                        new ChunkRecord(pos.getRegionX() * 32 + pos.getRegionLocalX(),
                                pos.getRegionZ() * 32 + pos.getRegionLocalZ(), entry.getValue(), source, null,
                                null, null, null, null, null, null));
            }
            return db.publishVerified(dimension, expected, saved).isEmpty();
        } catch (SQLException failure) {
            return false;
        }
    }
}
