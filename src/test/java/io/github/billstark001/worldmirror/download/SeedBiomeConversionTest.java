package io.github.billstark001.worldmirror.download;

import io.github.billstark001.worldmirror.io.AnvilReader;
import io.github.billstark001.worldmirror.io.McaWriteSupport;
import io.github.billstark001.worldmirror.io.TerrainChunkNbt;
import io.github.billstark001.worldmirror.io.WorldSaveLayout;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SeedBiomeConversionTest {
    @BeforeAll
    static void bootstrap() {
        SeedConversionTest.bootstrap();
    }

    @Test
    void packedBiomesUseTheVersionOfEachProtectedColumn(@TempDir Path world) throws Exception {
        int version = SharedConstants.getCurrentVersion().dataVersion().version();
        org.junit.jupiter.api.Assumptions.assumeTrue(version >= TerrainChunkNbt.BLOCK_BIOMES_VERSION);
        var target = SeedConversionTest.mirror(world);
        Path region = WorldSaveLayout.regionDirectory(world, Level.OVERWORLD).resolve("r.0.0.mca");
        var old = mixed(5023);
        var modern = mixed(version);
        var p = new ChunkPos(0, 0);
        var q = new ChunkPos(1, 0);
        McaWriteSupport.writeChunks(region, Level.OVERWORLD, Map.of(p, old, q, modern));
        try (var index = ChunkDatabase.open(world, target.sourceId())) {
            assertTrue(ChunkIndexFixtures.write(
                    index, "minecraft:overworld", Map.of(p, 20L, q, 21L), "world_mirror"));
        }
        var plan = SeedConversion.preview(target, SeedConversion.Request.set(25L, false));
        assertEquals(0, plan.preview().removed());
        assertEquals(2, plan.preview().repairedBiomes());
        SeedConversion.apply(plan);
        for (var pos : java.util.List.of(p, q)) {
            var saved = AnvilReader.readChunk(region, pos);
            var section = saved.getListOrEmpty("sections").getCompoundOrEmpty(0);
            assertFalse(SeedTerrainBiomes.hasMirrorBiomes(saved, Level.OVERWORLD));
            var data = section.getCompoundOrEmpty("biomes").getLongArray("data").orElseThrow();
            assertEquals(pos.equals(p) ? 1 : 64, data.length);
            assertEquals(Long.MIN_VALUE, data[data.length - 1]);
            if (pos.equals(q))
                assertArrayEquals(new long[] {Long.MIN_VALUE},
                        section.getCompoundOrEmpty("noise_biomes").getLongArray("data").orElseThrow());
        }
    }

    @Test
    void corruptPackedInputsStopThePreviewAndRetainTheOriginal(@TempDir Path world) throws Exception {
        var target = SeedConversionTest.mirror(world);
        var chunk = mixed(SharedConstants.getCurrentVersion().dataVersion().version());
        var pos = new ChunkPos(1, 0);
        var section = chunk.getListOrEmpty("sections").getCompoundOrEmpty(0);
        section.getCompoundOrEmpty("biomes").putLongArray("data", new long[3]);
        Path region = WorldSaveLayout.regionDirectory(world, Level.OVERWORLD).resolve("r.0.0.mca");
        McaWriteSupport.writeChunks(region, Level.OVERWORLD, Map.of(pos, chunk));
        var original = java.nio.file.Files.readAllBytes(region);
        assertThrows(IOException.class,
                () -> SeedConversion.preview(target, SeedConversion.Request.set(25L, false)));
        assertArrayEquals(original, java.nio.file.Files.readAllBytes(region));
    }

    private static CompoundTag mixed(int version) {
        var result = SeedConversionTest.terrain("minecraft:air", "worldmirror:mirror_overworld");
        result.remove(TerrainChunkNbt.statusKey(result));
        result.putInt("DataVersion", version);
        result.putString(TerrainChunkNbt.statusKey(result), "minecraft:full");
        var section = result.getListOrEmpty("sections").getCompoundOrEmpty(0);
        var biomes = section.getCompoundOrEmpty("biomes");
        biomes.getListOrEmpty("palette").add(StringTag.valueOf("minecraft:deep_dark"));
        biomes.putLongArray("data", new long[] {Long.MIN_VALUE});
        if (version >= TerrainChunkNbt.BLOCK_BIOMES_VERSION) {
            section.put("noise_biomes", biomes.copy());
            var words = new long[64];
            words[63] = Long.MIN_VALUE;
            biomes.putLongArray("data", words);
        }
        return result;
    }
}
