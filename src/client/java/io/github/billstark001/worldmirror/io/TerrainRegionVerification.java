package io.github.billstark001.worldmirror.io;
import io.github.billstark001.worldmirror.merge.RegionMerge;
import io.github.billstark001.worldmirror.io.AnvilReader.RegionCoordinates;
import net.minecraft.world.level.ChunkPos;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
/** Reopens staged terrain and proves neighboring region occupancy. */
final class TerrainRegionVerification {
    private TerrainRegionVerification() {}
    static RegionMerge.Verification<ChunkPos> verifyWrittenRegion(Path regionFile, int regionX, int regionZ,
            Map<ChunkPos, TerrainDimensionExport.StagedChunk> staged) {
        Set<ChunkPos> verified = new HashSet<>();
        Set<ChunkPos> unreadable = new HashSet<>(staged.keySet());
        boolean regionUsable = false;
        try (var reader = AnvilReader.inspect(regionFile, regionX, regionZ)) {
            var inspection = reader.inspection();
            if (!inspection.usable()) {
                return new RegionMerge.Verification<>(false, Set.of(), unreadable);
            }
            unreadable.addAll(inspection.invalidChunks());
            regionUsable = true;
            for (ChunkPos pos : staged.keySet()) {
                if (inspection.invalidChunks().contains(pos))
                    continue;
                if (matchesStagedChunk(reader, pos, staged.get(pos))) {
                    verified.add(pos);
                    unreadable.remove(pos);
                }
            }
        } catch (Exception ignored) {
            // Treat an inspection/open failure as a failed durability check.
        }
        return new RegionMerge.Verification<>(regionUsable, verified, unreadable);
    }

    private static boolean matchesStagedChunk(
            AnvilReader.Reader reader, ChunkPos pos, TerrainDimensionExport.StagedChunk staged) {
        try {
            return reader.matches(pos, staged.digest());
        } catch (Exception ignored) {
            // The summary warning contains the region and failure count.
            return false;
        }
    }

    static boolean bordersUnwritten(Path regionDir, ChunkPos pos, Set<ChunkPos> candidates,
            Map<RegionCoordinates, Set<ChunkPos>> occupancy) {
        int x = pos.getRegionX() * 32 + pos.getRegionLocalX();
        int z = pos.getRegionZ() * 32 + pos.getRegionLocalZ();
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx == 0 && dz == 0)
                    continue;
                var neighbor = new ChunkPos(x + dx, z + dz);
                var key = new RegionCoordinates(neighbor.getRegionX(), neighbor.getRegionZ());
                if (candidates.contains(neighbor))
                    continue;
                var present = occupancy.get(key);
                if (present == null) {
                    var path = regionDir.resolve("r." + key.x() + "." + key.z() + ".mca");
                    try {
                        present = McaWriteSupport.listChunkPositions(path, key.x(), key.z());
                    } catch (IOException unreadable) {
                        continue; // An unreadable neighboring region is not proof of a hole.
                    }
                    occupancy.put(key, present);
                }
                if (!present.contains(neighbor))
                    return true;
            }
        }
        return false;
    }
}
