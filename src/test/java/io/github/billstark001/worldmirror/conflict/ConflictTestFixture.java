package io.github.billstark001.worldmirror.conflict;

import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.download.ChunkIndexFixtures;
import io.github.billstark001.worldmirror.download.WorldGraph;
import io.github.billstark001.worldmirror.download.WorldMetadata;
import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.io.ChunkCaptureReceipt;
import io.github.billstark001.worldmirror.io.McaWriteSupport;
import io.github.billstark001.worldmirror.io.WorldSaveLayout;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

abstract class ConflictTestFixture {
    static {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }
    protected static CompoundTag receiptedChunk(
            io.github.billstark001.worldmirror.io.MirrorTarget target, ChunkPos pos, int marker, long time) {
        var result = chunk(pos, marker);
        var scope = new CaptureReceipt.Scope(target.nodeId(), target.sourceId(), "minecraft:overworld",
                pos.getRegionX() * 32 + pos.getRegionLocalX(), pos.getRegionZ() * 32 + pos.getRegionLocalZ());
        ChunkCaptureReceipt.write(result,
                new CaptureReceipt(scope, "world_mirror", time, null,
                        new CaptureReceipt.Input("remote:conflict-test", "world_mirror", time,
                                ChunkCaptureReceipt.inputDigest(result)),
                        null));
        return result;
    }
    protected static Path distinctLockWorld(Path root) {
        for (int index = 0; index < 256; index++) {
            Path world = root.resolve("world-" + index);
            Path region = WorldSaveLayout.regionDirectory(world, Level.OVERWORLD).resolve("r.0.0.mca");
            Path conflicts = ConflictManager.getConflictDir(world, Level.OVERWORLD).resolve("r.0.0.mca");
            if (McaWriteSupport.lockFor(region) != McaWriteSupport.lockFor(conflicts))
                return world;
        }
        throw new AssertionError("Could not find distinct lock stripes for the concurrency fixture");
    }
    protected static CompoundTag chunk(ChunkPos pos, int marker) {
        CompoundTag chunk = new CompoundTag();
        chunk.putInt("DataVersion", SharedConstants.getCurrentVersion().dataVersion().version());
        chunk.putInt("xPos", pos.getMinBlockX() >> 4);
        chunk.putInt("zPos", pos.getMinBlockZ() >> 4);
        chunk.putString("Status", "minecraft:full");
        chunk.putInt("marker", marker);
        return chunk;
    }
    protected static CompoundTag readWorldChunk(Path world, ChunkPos pos) throws Exception {
        return readWorldChunk(world, pos, Level.OVERWORLD);
    }
    protected static CompoundTag readWorldChunk(Path world, ChunkPos pos, ResourceKey<Level> dimension)
            throws Exception {
        Path directory = WorldSaveLayout.regionDirectory(world, dimension);
        Path file = directory.resolve("r." + pos.getRegionX() + "." + pos.getRegionZ() + ".mca");
        try (RegionFile region = new RegionFile(
                     new RegionStorageInfo("test", dimension, "chunk"), file, directory, false);
                var input = region.getChunkDataInputStream(pos)) {
            return NbtIo.read(input);
        }
    }
    protected static io.github.billstark001.worldmirror.io.MirrorTarget target(Path world) {
        return new io.github.billstark001.worldmirror.io.MirrorTarget(
                world, "mirror:conflict-test", "server:conflict-test");
    }
    protected static boolean savePending(
            Path world, ChunkPos pos, CompoundTag chunk, ResourceKey<Level> dimension) {
        seedMetadata(world);
        return ConflictManager.saveConflict(world, pos, chunk, dimension);
    }
    protected static void seedMetadata(Path world) {
        if (Files.exists(world) && !Files.isDirectory(world))
            return;
        if (Files.notExists(world.resolve(MirrorFormat.METADATA_FILE))) {
            assertTrue(io.github.billstark001.worldmirror.io.WorldStructureCreator.createVoidWorld(world,
                    "conflict fixture",
                    io.github.billstark001.worldmirror.io.WorldSettingsSnapshot.defaults()));
            var metadata = WorldMetadata.create("mirror:conflict-test", WorldGraph.Kind.MIRROR,
                    "remote:conflict-test", WorldGraph.Role.SYNC, "server:conflict-test");
            metadata.markWorldgenCurrent(SharedConstants.getCurrentVersion().dataVersion().version(),
                    io.github.billstark001.worldmirror.io.MirrorWorldgenAssets.ASSET_REVISION);
            ChunkIndexFixtures.create(world, metadata.sourceId);
            metadata.save(world);
        }
    }
    protected static boolean resolveSingle(io.github.billstark001.worldmirror.io.MirrorTarget target,
            ChunkPos pos, ResourceKey<Level> dimension, boolean overwrite) {
        try {
            var reviewed = ConflictManager.preview(target, dimension, Set.of(pos));
            return successful(ConflictManager.resolve(target, dimension, reviewed, overwrite))
                    && !reviewed.isEmpty();
        } catch (IOException failure) {
            return false;
        }
    }
    protected static boolean resolveAll(
            io.github.billstark001.worldmirror.io.MirrorTarget target, boolean overwrite) throws IOException {
        boolean result = true;
        for (var dimension : ConflictManager.previewAll(target).entrySet())
            result &= successful(
                    ConflictManager.resolve(target, dimension.getKey(), dimension.getValue(), overwrite));
        return result;
    }
    private static boolean successful(Map<ChunkPos, ConflictManager.Outcome> results) {
        return results.values().stream().allMatch(value
                -> value == ConflictManager.Outcome.APPLIED || value == ConflictManager.Outcome.KEPT_LOCAL);
    }
}
