package io.github.billstark001.worldmirror.io;

import io.github.billstark001.worldmirror.format.MirrorBiome;
import java.util.List;

/** Version-neutral description consumed by the Minecraft-specific NBT adapters. */
public final class MirrorWorldgenDefinition {
    /**
     * Positive density selects air via the material rule (26.4+) or default block.
     * Earlier generators also avoid the aquifer branch and its lava fallback.
     */
    public static final double VOID_FINAL_DENSITY = 1.0D;

    public static final List<String> ZERO_NOISE_ROUTER_FIELDS = List.of("barrier", "fluid_level_floodedness",
            "fluid_level_spread", "lava", "temperature", "vegetation", "continents", "erosion", "depth",
            "ridges", "preliminary_surface_level", "vein_toggle", "vein_ridged", "vein_gap");

    public static final List<String> MODERN_ZERO_NOISE_ROUTER_FIELDS = List.of(
            "temperature", "vegetation", "continents", "erosion", "depth", "ridges", "chunk_surface_level");

    public static final List<Dimension> DIMENSIONS =
            List.of(new Dimension("minecraft:overworld", MirrorBiome.OVERWORLD.id(), -64, 384, 63, 1, 2),
                    new Dimension("minecraft:the_end", MirrorBiome.END.id(), 0, 128, 0, 2, 1),
                    new Dimension("minecraft:the_nether", MirrorBiome.NETHER.id(), 0, 128, 32, 1, 2));

    private MirrorWorldgenDefinition() {}

    public record Dimension(String dimensionType, String biome, int minY, int height, int seaLevel,
            int horizontalSize, int verticalSize) {}
}
