package io.github.billstark001.worldmirror.download;

import io.github.billstark001.worldmirror.conflict.OverwriteResolver;
import io.github.billstark001.worldmirror.core.ChunkListener;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.io.ExportProgress;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises partial publication through native region writes and the real SQLite transaction. */
class ExportIndexPublicationTest {
    private static final String SOURCE = "server:partial-publication";
    private static final String DIMENSION = "minecraft:overworld";
    private static final long COMPETING_TIME = 999L;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void partialIndexComparisonAcknowledgesOnlyPublishedCapturesAndAdvancesTheirTime(@TempDir Path world)
            throws Exception {
        var initial = terrain(false);
        assertTrue(write(initial, world).successful());
        Map<ChunkPos, ChunkRecord> previous = new HashMap<>();
        ChunkIndexFixtures.create(world, SOURCE);
        try (var db = ChunkDatabase.open(world, SOURCE)) {
            for (var pos : initial.terrain().chunks().get(Level.OVERWORLD).keySet())
                previous.put(pos, db.queryChunk(DIMENSION, pos));
        }

        Path database = world.resolve(MirrorFormat.DATABASE_FILE);
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database.toAbsolutePath());
                var sql = connection.createStatement()) {
            // Whichever row is published first changes every other expected row. No iteration order is assumed.
            sql.execute("""
                    CREATE TRIGGER compete_after_first_publication
                    AFTER UPDATE OF payload_digest ON chunks
                    WHEN OLD.update_time=100 AND NEW.update_time>100 AND NEW.update_time<999
                    BEGIN
                      UPDATE chunks SET update_time=999
                      WHERE source=NEW.source AND dimension=NEW.dimension AND update_time=100
                        AND NOT (x=NEW.x AND y=NEW.y);
                    END
                    """);
        }

        var work = terrain(true);
        var outcome = write(work, world);
        var written = outcome.result().written().get(Level.OVERWORLD);
        var durable = outcome.durableWritten().get(Level.OVERWORLD);
        var retained = outcome.remaining().terrain().chunks().get(Level.OVERWORLD);

        assertTrue(outcome.result().chunkWritesSuccessful());
        assertEquals(3, outcome.result().totalWritten());
        assertFalse(outcome.indexCommitted());
        assertFalse(outcome.successful());
        assertTrue(outcome.metadataCommitted());
        assertNotNull(durable);
        assertEquals(1, durable.size());
        assertEquals(2, retained.size());
        long publishedTime = 0;
        try (var db = ChunkDatabase.open(world, SOURCE)) {
            for (var entry : work.terrain().chunks().get(Level.OVERWORLD).entrySet()) {
                var pos = entry.getKey();
                var captured = entry.getValue();
                if (durable.containsKey(pos)) {
                    assertEquals(captured.revision(), durable.get(pos).longValue());
                    assertEquals(written.get(pos).savedIndex(), db.queryChunk(DIMENSION, pos));
                    assertFalse(retained.containsKey(pos));
                    publishedTime = Math.max(publishedTime, captured.capturedAtMs());
                } else {
                    assertSame(
                            captured, retained.get(pos), "failed comparisons must retain the exact capture");
                    assertEquals(withUpdateTime(previous.get(pos), COMPETING_TIME),
                            db.queryChunk(DIMENSION, pos),
                            "failed comparisons must preserve the competing complete row");
                }
            }
        }
        assertTrue(publishedTime >= 200L && publishedTime <= 400L);
        assertEquals(publishedTime, outcome.remaining().durableCaptureTime());
        assertEquals(publishedTime, WorldMetadata.loadIfPresent(world).orElseThrow().lastSyncTime);
    }

    private static ExportWork.Frozen terrain(boolean newer) {
        Map<ChunkPos, ChunkListener.CapturedChunk> captures = new HashMap<>();
        for (int x = 0; x < 3; x++) {
            var nbt = new CompoundTag();
            nbt.putInt("xPos", x);
            nbt.putInt("zPos", 0);
            nbt.putInt("marker", newer ? 2 : 1);
            long time = newer ? 200L + x * 100L : 100L;
            long revision = newer ? 20L + x : 10L + x;
            captures.put(new ChunkPos(x, 0), new ChunkListener.CapturedChunk(nbt, time, revision, false));
        }
        return new ExportWork.Frozen(
                new ExportWork.Context(ExportWork.Trigger.STOP, false, ExportTestTargets.session(SOURCE)),
                ChunkListener.snapshotOf(Map.of(Level.OVERWORLD, captures)), Map.of(), Map.of(), 0L,
                OptionalLong.empty());
    }

    private static ChunkRecord withUpdateTime(ChunkRecord row, long time) {
        return new ChunkRecord(row.x(), row.z(), time, row.updateSource(), row.editRevision(),
                row.payloadDigest(), row.completedAt(), row.baseOrigin(), row.baseSource(), row.baseTime(),
                row.baseDigest());
    }

    private static MirrorExportTransaction.ExportOutcome write(ExportWork.Frozen work, Path world) {
        return MirrorExportTransaction.write(work,
                ()
                        -> ExportTestTargets.reserve(world, work),
                new OverwriteResolver(), -1L, ExportProgress.NONE);
    }
}
