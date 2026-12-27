package io.github.billstark001.worldmirror.io;

import io.github.billstark001.worldmirror.conflict.OverwriteResolver;
import io.github.billstark001.worldmirror.core.ChunkListener;
import io.github.billstark001.worldmirror.download.ChunkDatabase;
import io.github.billstark001.worldmirror.download.WorldGraph;
import io.github.billstark001.worldmirror.download.WorldMetadata;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class NearbyEntityExportTest {
    @Test
    void noVisibleEntitiesStillAllowsSnapshotTerrainToComplete(@TempDir Path world) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        String source = "snapshot:empty";
        ChunkDatabase.initialize(world, source);
        var metadata = WorldMetadata.create(
                source, WorldGraph.Kind.SNAPSHOT, null, WorldGraph.Role.SNAPSHOT, source);
        assertTrue(metadata.save(world));
        CompoundTag chunk = new CompoundTag();
        chunk.putInt("xPos", 0);
        chunk.putInt("zPos", 0);
        var capture = new ChunkListener.CapturedChunk(chunk, 100L, 1L, false);
        var terrain = ChunkListener.snapshotOf(Map.of(Level.OVERWORLD, Map.of(new ChunkPos(0, 0), capture)));
        try (var db = ChunkDatabase.open(world, source)) {
            var result = ChunkExporter.exportChunks(world, terrain, Map.of(Level.OVERWORLD, Map.of()),
                    Map.of(), new OverwriteResolver(), db, -1L, ExportProgress.NONE);
            assertTrue(result.chunkWritesSuccessful());
            assertEquals(1, result.totalWritten());
            assertTrue(result.entityWritesSuccessful(), "No entity revisions were requested");
            assertTrue(result.entityRevisions().isEmpty());
        }
    }
}
