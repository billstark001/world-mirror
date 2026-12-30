package io.github.billstark001.worldmirror.format;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BiomePaletteTest {
    private static final String MIRROR = "worldmirror:mirror_overworld";
    private static final String PLAINS = "minecraft:plains";

    @ParameterizedTest
    @ValueSource(ints = {64, 4096})
    void validatesAndRemapsEveryCellAcrossWordAndWidthBoundaries(int count) {
        var samples = new ArrayList<String>();
        var ids = List.of(MIRROR, PLAINS, "minecraft:deep_dark", "minecraft:ocean", "other:ice");
        for (int i = 0; i < count; i++) samples.add(ids.get(i % 5));
        var packed = BiomePalette.pack(samples);
        assertEquals(Math.ceilDiv(count, 21), packed.data().length);
        var original = BiomePalette.read(packed.names(), packed.data(), count);
        var changed = original.forSeededWorld("minecraft:overworld");
        assertEquals(count / 32, changed.data().length);
        assertFalse(changed.uses(MIRROR));
        for (int i = 0; i < count; i++) {
            assertEquals(samples.get(i), original.nameAt(i));
            assertEquals(i % 5 == 0 ? PLAINS : samples.get(i), changed.nameAt(i));
        }
        assertSame(changed, changed.forSeededWorld("minecraft:overworld"));
        assertThrows(IllegalArgumentException.class, () -> original.forSeededWorld("minecraft:the_end"));
        assertThrows(IllegalArgumentException.class, () -> original.forSeededWorld("example:custom"));
    }

    @Test
    void schemaOneCannotProveNoiseBiomesUnmodified() {
        var original = java.util.Map.<String, Object>of(
                "sections", List.of(java.util.Map.of("Y", (byte) 0, "biomes", java.util.Map.of())));
        var proto = java.util.Map.<String, Object>of("sections",
                List.of(java.util.Map.of("Y", (byte) 0, "biomes", java.util.Map.of(), "noise_biomes",
                        java.util.Map.of("palette", List.of(MIRROR)))));
        String baseline = SeedTerrainDigest.digest(original);
        assertEquals(baseline, SeedTerrainDigest.digest(proto));
        assertTrue(SeedTerrainDigest.verifies(original, baseline));
        assertFalse(SeedTerrainDigest.verifies(proto, baseline));
    }

    @Test
    void singletonsAndUnusedIds() {
        var original = BiomePalette.read(List.of(PLAINS, MIRROR), new long[] {0}, 64);
        assertFalse(original.uses(MIRROR));
        var changed = original.forSeededWorld("minecraft:overworld");
        assertNull(changed.data());
        assertEquals(List.of(PLAINS), changed.names());
        assertTrue(changed.sameSamples(original));
        assertFalse(changed.sameSamples(BiomePalette.read(List.of(PLAINS), null, 4096)));
        assertEquals("minecraft:nether_wastes",
                BiomePalette.read(List.of("worldmirror:mirror_nether"), null, 64)
                        .forSeededWorld("minecraft:the_nether")
                        .nameAt(63));
    }

    @Test
    void rejectsMalformedInputAndPreservesNativeWidths() {
        var ids = List.of(PLAINS, MIRROR, "minecraft:deep_dark");
        assertThrows(IllegalArgumentException.class, () -> BiomePalette.read(ids, new long[] {0, 3}, 64));
        assertThrows(IllegalArgumentException.class, () -> BiomePalette.read(ids, new long[] {0, 0}, 4096));
        assertThrows(IllegalArgumentException.class, () -> BiomePalette.read(List.of(), null, 64));
        assertThrows(IllegalArgumentException.class, () -> BiomePalette.read(List.of("Bad ID"), null, 64));
        assertThrows(
                IllegalArgumentException.class, () -> BiomePalette.read(List.of(MIRROR), new long[0], 64));
        assertThrows(IllegalArgumentException.class, () -> PackedPalette.pack(2, 4, new int[] {2}));
        assertArrayEquals(new long[] {16}, PackedPalette.pack(2, 4, new int[] {0, 1}));
    }

    @Test
    void diskBlocksRequireTheMinimumWidthAndEveryIndexInRange() {
        var data = new long[256];
        PackedPalette.validate(3, 4, 4096, data);
        data[255] = 3L << 60;
        assertThrows(IllegalArgumentException.class, () -> PackedPalette.validate(3, 4, 4096, data));
        assertThrows(IllegalArgumentException.class, () -> PackedPalette.validate(2, 4, 4096, new long[64]));
        assertThrows(IllegalArgumentException.class, () -> PackedPalette.validate(1, 4, 4096, new long[0]));
        assertThrows(IllegalArgumentException.class, () -> PackedPalette.wordCount(64, 64));
    }
}
