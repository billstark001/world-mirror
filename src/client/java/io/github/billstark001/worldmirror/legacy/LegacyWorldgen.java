package io.github.billstark001.worldmirror.legacy;

import io.github.billstark001.worldmirror.io.MirrorWorldgenDefinition;
import io.github.billstark001.worldmirror.io.WorldStructureCreator;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;

import java.io.IOException;
import java.util.function.BiPredicate;

/** Exact recognition and conversion of earlier released World Mirror generator data. */
public final class LegacyWorldgen {
    /** Unversioned (v0) mirrors used the same one-air-layer flat generator in each dimension. */
    private static final CompoundTag FLAT_V0 = flatGenerator();
    /** Schema 1 before Minecraft 26.3 encoded void noise and block states in the old native form. */
    private static final CompoundTag NOISE_V1_BEFORE_26_3 =
            WorldStructureCreator
                    .createMirrorWorldGenSettings(WorldStructureCreator.GeneratorEncoding.BEFORE_26_3)
                    .getCompoundOrEmpty("dimensions");

    private LegacyWorldgen() {}

    public static boolean recognizes(CompoundTag generator, MirrorWorldgenDefinition.Dimension dimension) {
        return generator.equals(FLAT_V0) || matchesNoise(generator, dimension, NOISE_V1_BEFORE_26_3);
    }

    private static boolean matchesNoise(
            CompoundTag generator, MirrorWorldgenDefinition.Dimension dimension, CompoundTag released) {
        var copy = generator.copy();
        normalizeConstants(copy);
        return copy.equals(released.getCompoundOrEmpty(dimension.dimensionType()).get("generator"));
    }

#if MC_VERSION >= 260400
    private static final CompoundTag REVISION_THREE =
            WorldStructureCreator
                    .createMirrorWorldGenSettings(WorldStructureCreator.GeneratorEncoding.MC_26_3)
                    .getCompoundOrEmpty("dimensions");
#endif

    /** Revision 3 on 26.4 still emitted the removed 26.3 field. Compare the whole generator. */
    public static boolean hasObsoleteAirBlock(
            CompoundTag generator, MirrorWorldgenDefinition.Dimension dimension) {
#if MC_VERSION >= 260400
        if (!"minecraft:air".equals(
                    generator.getCompoundOrEmpty("settings").getStringOr("default_block", "")))
            return false;
        return matchesNoise(generator, dimension, REVISION_THREE);
#else
        return false;
#endif
    }

    /** Vanilla re-encodes the constant density codec as floats. Widening retains the exact value. */
    public static void normalizeConstants(CompoundTag generator) {
        var router = generator.getCompoundOrEmpty("settings").getCompoundOrEmpty("noise_router");
        for (String field : router.keySet()) {
            if (router.get(field) instanceof FloatTag constant)
                router.put(field, DoubleTag.valueOf(constant.value()));
        }
    }

    /** 1.21.11 mirrors wrote the 26.x flag, which vanilla ignored when loading the save. */
    public static boolean matchesVoidStructureOptions(
            CompoundTag observed, CompoundTag expected, String nativeKey) {
        if (!"generate_features".equals(nativeKey))
            return false;
        CompoundTag normalized = observed.copy();
        var old = normalized.remove("generate_structures");
        if (old != null && !net.minecraft.nbt.ByteTag.ZERO.equals(old))
            return false;
        var nativeOption = normalized.get(nativeKey);
        if (nativeOption == null && old == null)
            return false;
        if (nativeOption != null && !(nativeOption instanceof net.minecraft.nbt.ByteTag))
            return false;
        // Vanilla may have written true after loading the old ignored flag. The exact owned
        // void generator has no structures, even if vanilla left this option at its default.
        normalized.putBoolean(nativeKey, false);
        return normalized.equals(expected);
    }

    /** Migrate exact released generators, including obsolete fields that vanilla silently discards. */
    public static void upgrade(CompoundTag settings, CompoundTag current,
            BiPredicate<CompoundTag, String> canDecode) throws IOException {
        CompoundTag dimensions = settings.getCompoundOrEmpty("dimensions");
        CompoundTag currentDimensions = current.getCompoundOrEmpty("dimensions");
        for (var definition : MirrorWorldgenDefinition.DIMENSIONS) {
            String id = definition.dimensionType();
            CompoundTag dimension = dimensions.getCompoundOrEmpty(id);
            CompoundTag generator = dimension.getCompoundOrEmpty("generator");
            if (!hasObsoleteAirBlock(generator, definition)) {
                if (canDecode.test(generator, definition.biome()))
                    continue;
                if (!recognizes(generator, definition))
                    throw new IOException("Unrecognized generator for " + id);
            }
            dimension.put(
                    "generator", currentDimensions.getCompoundOrEmpty(id).getCompoundOrEmpty("generator"));
        }
    }

    private static CompoundTag flatGenerator() {
        CompoundTag layer = new CompoundTag();
        layer.putString("block", "minecraft:air");
        layer.putInt("height", 1);
        ListTag layers = new ListTag();
        layers.add(layer);
        CompoundTag settings = new CompoundTag();
        settings.put("layers", layers);
        settings.put("structure_overrides", new ListTag());
        settings.putString("biome", "minecraft:the_void");
        CompoundTag generator = new CompoundTag();
        generator.putString("type", "minecraft:flat");
        generator.put("settings", settings);
        return generator;
    }
}
