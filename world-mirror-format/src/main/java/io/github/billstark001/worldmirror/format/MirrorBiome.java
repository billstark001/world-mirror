package io.github.billstark001.worldmirror.format;

/** Biomes owned by the embedded mirror pack and their replacements when removing the pack. */
public enum MirrorBiome {
    OVERWORLD("worldmirror:mirror_overworld", "minecraft:plains"),
    NETHER("worldmirror:mirror_nether", "minecraft:nether_wastes"),
    END("worldmirror:mirror_end", "minecraft:the_end");

    private final String id;
    private final String replacement;

    MirrorBiome(String id, String replacement) {
        this.id = id;
        this.replacement = replacement;
    }

    public String id() {
        return id;
    }

    public String replacement() {
        return replacement;
    }

    /** Custom dimensions have no owned mirror biome. */
    public static MirrorBiome forDimension(String dimension) {
        return switch (dimension) {
            case "minecraft:overworld" -> OVERWORLD;
            case "minecraft:the_nether" -> NETHER;
            case "minecraft:the_end" -> END;
            default -> null;
        };
    }
}
