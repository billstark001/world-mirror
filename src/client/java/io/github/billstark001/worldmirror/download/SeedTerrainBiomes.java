package io.github.billstark001.worldmirror.download;

import io.github.billstark001.worldmirror.format.PackedPalette;
import io.github.billstark001.worldmirror.format.BiomePalette;
import io.github.billstark001.worldmirror.format.MirrorBiome;
import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.format.SeedTerrainDigest;
import io.github.billstark001.worldmirror.io.TerrainChunkNbt;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.blending.BlendingData;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Recognizes void terrain and translates owned biome palettes for use without the data pack. */
public final class SeedTerrainBiomes {
    private static final List<String> CHUNK_CONTENT =
            List.of("block_entities", "entities", "Entities", "block_ticks", "fluid_ticks");
    private static final Set<String> BLENDING_FIELDS = Set.of("min_section", "max_section", "heights");
    private static final Set<String> CHUNK_FIELDS = Set.of("DataVersion", "InhabitedTime", "LastUpdate",
            "PostProcessing", "Status", "status", "xPos", "yPos", "zPos", "block_entities", "block_ticks",
            "entities", "Entities", "fluid_ticks", "structures", "sections", "isLightOn", "Heightmaps",
            "carving_mask", SeedTerrainDigest.BLENDING_DATA);
    private static final Set<String> SECTION_FIELDS =
            Set.of("Y", "SkyLight", "BlockLight", "biomes", "noise_biomes", "block_states");
    private static final Set<String> BIOME_FIELDS = Set.of("palette", "data");
    private static final Set<String> NATIVE_TERRAIN_STATUS = Set.of("noise", "surface", "terrain", "carvers",
            "features", "initialize_light", "light", "spawn", "full");
    private static final Set<String> HEIGHTMAP_FIELDS = Set.of("WORLD_SURFACE_WG", "OCEAN_FLOOR_WG",
            "WORLD_SURFACE", "OCEAN_FLOOR", "MOTION_BLOCKING", "MOTION_BLOCKING_NO_LEAVES");
    private static final int OVERWORLD_MIN_SECTION = -4;
    private static final int OVERWORLD_SECTION_COUNT = 24;
    // All three vanilla dimension heights use nine bits per heightmap entry.
    private static final int HEIGHTMAP_WORDS = PackedPalette.wordCount(256, 9);

    private enum BiomeUse { INVALID, VANILLA, MIRROR }

    private SeedTerrainBiomes() {}

    private static boolean nonemptyList(CompoundTag tag, String key) {
        return tag.contains(key) && (!(tag.get(key) instanceof ListTag list) || !list.isEmpty());
    }

    public static boolean isOwnedVoid(CompoundTag chunk, ResourceKey<Level> dimension) {
        if (!hasEmptyContent(chunk, dimension) || !CHUNK_FIELDS.containsAll(chunk.keySet())
                || !hasEmptyPostProcessing(chunk) || !hasZeroHeightmaps(chunk))
            return false;
        var mirror = MirrorBiome.forDimension(dimension.identifier().toString());
        if (mirror == null)
            return false;
        boolean allowVanilla = dimension.equals(Level.OVERWORLD);
        boolean hasMirrorBiome = false;
        var seen = new HashSet<Byte>();
        for (Tag tag : chunk.getListOrEmpty("sections")) {
            if (!(tag instanceof CompoundTag section) || !SECTION_FIELDS.containsAll(section.keySet()))
                return false;
            if (!(section.get("Y") instanceof ByteTag height) || !seen.add(height.value()))
                return false;
            byte y = height.value();
            if (!section.contains("biomes") && !section.contains("noise_biomes")
                    && !section.contains("block_states"))
                continue;
            int min = allowVanilla ? OVERWORLD_MIN_SECTION : 0;
            int count = allowVanilla ? OVERWORLD_SECTION_COUNT : 16;
            if (y < min || y >= min + count || !hasOnlyAir(section))
                return false;
            var use = biomeUse(chunk, section, mirror.id(), allowVanilla);
            if (use == BiomeUse.INVALID)
                return false;
            hasMirrorBiome |= use == BiomeUse.MIRROR;
        }
        return hasMirrorBiome;
    }

    /** Also needs a verified void generator, no index or auxiliary data, and a matching capture boundary. */
    public static boolean isNativeVoid(CompoundTag chunk, ResourceKey<Level> dimension) {
        if (!dimension.equals(Level.OVERWORLD) || !hasEmptyContent(chunk, dimension)
                || !CHUNK_FIELDS.containsAll(chunk.keySet()) || chunk.getLongOr("InhabitedTime", -1L) != 0
                || chunk.getIntOr("yPos", Integer.MIN_VALUE) != OVERWORLD_MIN_SECTION
                || !hasEmptyGenerationData(chunk))
            return false;
        return hasCompleteVanillaAirSections(chunk);
    }

    /** Connects complete native-only air candidates to a known void or captured boundary. */
    public static Set<ChunkPos> corroboratedNativeVoids(
            Set<ChunkPos> candidates, Set<ChunkPos> owned, Set<ChunkPos> captured) {
        Set<ChunkPos> verified = new HashSet<>();
        var pending = new ArrayDeque<ChunkPos>();
        for (ChunkPos pos : candidates) {
            if (cardinal(pos).stream().anyMatch(next -> owned.contains(next) || captured.contains(next))) {
                verified.add(pos);
                pending.add(pos);
            }
        }
        while (!pending.isEmpty()) {
            for (ChunkPos next : cardinal(pending.removeFirst()))
                if (candidates.contains(next) && verified.add(next))
                    pending.add(next);
        }
        return verified;
    }

    private static List<ChunkPos> cardinal(ChunkPos pos) {
        int x = pos.getRegionX() * ChunkPos.REGION_SIZE + pos.getRegionLocalX();
        int z = pos.getRegionZ() * ChunkPos.REGION_SIZE + pos.getRegionLocalZ();
        return List.of(new ChunkPos(x - 1, z), new ChunkPos(x + 1, z), new ChunkPos(x, z - 1),
                new ChunkPos(x, z + 1));
    }

    private static boolean hasEmptyContent(CompoundTag chunk, ResourceKey<Level> dimension) {
        if (chunk == null || !TerrainChunkNbt.hasSupportedDataVersion(chunk))
            return false;
        var status = TerrainChunkNbt.status(chunk);
        if (status.startsWith("minecraft:"))
            status = status.substring("minecraft:".length());
        if (!NATIVE_TERRAIN_STATUS.contains(status) && !"biomes".equals(status)
                && !"noise_biomes".equals(status))
            return false;
        for (String key : CHUNK_CONTENT)
            if (nonemptyList(chunk, key))
                return false;
        return !hasStructures(chunk) && !chunk.contains("below_zero_retrogen")
                && !chunk.contains("UpgradeData") && hasOnlyNativeBlending(chunk, dimension)
                && !chunk.contains(MirrorFormat.ATTACHMENTS);
    }

    private static boolean hasOnlyAir(CompoundTag section) {
        var blocks = section.getCompoundOrEmpty("block_states");
        var palette = blocks.getListOrEmpty("palette");
        return blocks.size() == 1 && palette.size() == 1 && isVanillaAir(palette.getFirst());
    }

    private static boolean hasCompleteVanillaAirSections(CompoundTag chunk) {
        var seen = new HashSet<Byte>();
        int terrainCount = 0;
        for (Tag tag : chunk.getListOrEmpty("sections")) {
            if (!(tag instanceof CompoundTag section) || !SECTION_FIELDS.containsAll(section.keySet()))
                return false;
            if (!(section.get("Y") instanceof ByteTag height) || !seen.add(height.value()))
                return false;
            byte y = height.value();
            if (!section.contains("biomes") && !section.contains("noise_biomes")
                    && !section.contains("block_states"))
                continue;
            int index = y - OVERWORLD_MIN_SECTION;
            if (index < 0 || index >= OVERWORLD_SECTION_COUNT || !hasOnlyAir(section))
                return false;
            if (!section.contains("biomes") || biomeUse(chunk, section, null, true) != BiomeUse.VANILLA)
                return false;
            terrainCount++;
        }
        return terrainCount == OVERWORLD_SECTION_COUNT;
    }

    private static boolean hasEmptyGenerationData(CompoundTag chunk) {
        String status = TerrainChunkNbt.status(chunk);
        if (status.startsWith("minecraft:"))
            status = status.substring("minecraft:".length());
        if (!NATIVE_TERRAIN_STATUS.contains(status) || !hasEmptyPostProcessing(chunk))
            return false;
        if (!chunk.contains("Heightmaps"))
            return status.equals("carvers") || status.equals("noise") || status.equals("surface");
        var heights = chunk.getCompoundOrEmpty("Heightmaps");
        return (!status.equals("full") || heights.contains("WORLD_SURFACE")) && hasZeroHeightmaps(chunk);
    }

    private static boolean hasEmptyPostProcessing(CompoundTag chunk) {
        if (!chunk.contains("PostProcessing"))
            return true;
        if (!(chunk.get("PostProcessing") instanceof ListTag sections))
            return false;
        for (Tag section : sections)
            if (!(section instanceof ListTag entries) || !entries.isEmpty())
                return false;
        return true;
    }

    private static boolean hasZeroHeightmaps(CompoundTag chunk) {
        if (!chunk.contains("Heightmaps"))
            return true;
        if (!(chunk.get("Heightmaps") instanceof CompoundTag heightmaps)
                || !HEIGHTMAP_FIELDS.containsAll(heightmaps.keySet()))
            return false;
        for (String key : heightmaps.keySet()) {
            var words = heightmaps.getLongArray(key).orElse(null);
            if (words == null || words.length != HEIGHTMAP_WORDS || !allZero(words))
                return false;
        }
        return true;
    }

    private static boolean allZero(long[] words) {
        for (long word : words)
            if (word != 0)
                return false;
        return true;
    }

    public static boolean hasStructures(CompoundTag chunk) {
        if (!chunk.contains("structures"))
            return false;
        if (!(chunk.get("structures") instanceof CompoundTag structures))
            return true;
        for (String key : structures.keySet()) {
            if (!(structures.get(key) instanceof CompoundTag entries) || !entries.isEmpty())
                return true;
        }
        return false;
    }

    public static boolean hasOnlyNativeBlending(CompoundTag chunk, ResourceKey<Level> dimension) {
        if (!chunk.contains(SeedTerrainDigest.BLENDING_DATA))
            return true;
        if (!dimension.equals(Level.OVERWORLD)
                || !(chunk.get(SeedTerrainDigest.BLENDING_DATA) instanceof CompoundTag tag)
                || !BLENDING_FIELDS.containsAll(tag.keySet()))
            return false;
        // Version upgrades write this metadata even in a void world.
        var packed = BlendingData.Packed.CODEC.parse(NbtOps.INSTANCE, tag).result().orElse(null);
        return packed != null && packed.minSection() >= SeedTerrainDigest.BLENDING_MIN_SECTION
                && packed.maxSection() <= SeedTerrainDigest.BLENDING_MAX_SECTION
                && packed.minSection() < packed.maxSection()
                && (!tag.contains("heights") || packed.heights().isPresent());
    }

    private static final List<String> CONTAINERS = List.of("biomes", "noise_biomes");

    private static BiomePalette read(CompoundTag chunk, CompoundTag section, String key) {
        int version = chunk.getIntOr("DataVersion", 0);
        boolean modern = version >= TerrainChunkNbt.BLOCK_BIOMES_VERSION;
        if (!TerrainChunkNbt.hasSupportedDataVersion(chunk) || (!modern && key.equals("noise_biomes")))
            throw new IllegalArgumentException("Unsupported biome container for DataVersion " + version);
        var container = section.getCompoundOrEmpty(key);
        if (!BIOME_FIELDS.containsAll(container.keySet()))
            throw new IllegalArgumentException("Unrecognized biome container fields");
        var palette = container.getListOrEmpty("palette");
        var names = new java.util.ArrayList<String>(palette.size());
        for (Tag tag : palette) {
            if (!(tag instanceof StringTag name))
                throw new IllegalArgumentException("Invalid saved biome name");
            names.add(name.asString().orElseThrow());
        }
        var data = container.contains("data")
                ? container.getLongArray("data").orElseThrow(
                          () -> new IllegalArgumentException("Invalid biome data tag"))
                : null;
        return BiomePalette.read(names, data, modern && key.equals("biomes") ? 4096 : 64);
    }

    private static BiomeUse biomeUse(
            CompoundTag chunk, CompoundTag section, String mirrorBiome, boolean allowVanilla) {
        BiomeUse use = BiomeUse.INVALID;
        try {
            for (String key : CONTAINERS) {
                if (!section.contains(key))
                    continue;
                var palette = read(chunk, section, key);
                for (String name : palette.names()) {
                    if (!name.equals(mirrorBiome) && (!allowVanilla || !isVanillaBiome(name)))
                        return BiomeUse.INVALID;
                }
                if (mirrorBiome != null && palette.uses(mirrorBiome))
                    use = BiomeUse.MIRROR;
                else if (use == BiomeUse.INVALID)
                    use = BiomeUse.VANILLA;
            }
        } catch (IllegalArgumentException invalid) {
            return BiomeUse.INVALID;
        }
        return use;
    }

    /** Legacy repair needs positive, cell-for-cell evidence for every terrain container. */
    public static boolean sameBiomes(
            CompoundTag before, CompoundTag expectedSection, CompoundTag current, CompoundTag actualSection) {
        boolean present = false;
        try {
            for (String key : CONTAINERS) {
                if (!expectedSection.contains(key) && !actualSection.contains(key))
                    continue;
                if (!read(before, expectedSection, key).sameSamples(read(current, actualSection, key)))
                    return false;
                present = true;
            }
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        return present;
    }

    private static boolean isVanillaBiome(String name) {
        if (!name.startsWith("minecraft:"))
            return false;
        var id = Identifier.tryParse(name);
        return id != null && !id.getPath().isEmpty();
    }

    public static boolean isVanillaAir(Tag state) {
        if (state instanceof StringTag name)
            return name.asString().orElse("").equals("minecraft:air");
        return state instanceof CompoundTag compound && compound.size() == 1
                && (compound.getStringOr("Name", "").equals("minecraft:air")
                        || compound.getStringOr("id", "").equals("minecraft:air")
                        || compound.getStringOr("", "").equals("minecraft:air"));
    }

    static boolean hasMirrorBiomes(CompoundTag chunk, ResourceKey<Level> dimension) throws IOException {
        return transform(chunk, dimension, false);
    }

    public static void replaceBiomes(CompoundTag chunk, ResourceKey<Level> dimension) throws IOException {
        transform(chunk, dimension, true);
    }

    /** Preview runs the exact transform without installing the result. Also validate unmodified containers. */
    private static boolean transform(CompoundTag chunk, ResourceKey<Level> dimension, boolean apply)
            throws IOException {
        if (chunk.contains("sections") && !(chunk.get("sections") instanceof ListTag))
            throw new IOException("Invalid terrain sections in " + dimension.identifier());
        boolean changed = false;
        var seen = new HashSet<Byte>();
        for (Tag tag : chunk.getListOrEmpty("sections")) {
            if (!(tag instanceof CompoundTag section) || !(section.get("Y") instanceof ByteTag y)
                    || !seen.add(y.value()))
                throw new IOException("Invalid or duplicate section height in " + dimension.identifier()
                        + " chunk (" + chunk.get("xPos") + ", " + chunk.get("zPos") + ")");
            for (String key : CONTAINERS) {
                if (!section.contains(key))
                    continue;
                try {
                    var original = read(chunk, section, key);
                    var updated = original.forSeededWorld(dimension.identifier().toString());
                    if (updated == original)
                        continue;
                    changed = true;
                    if (apply)
                        write(section.getCompoundOrEmpty(key), updated);
                } catch (IllegalArgumentException invalid) {
                    throw new IOException("Invalid " + key + " in " + dimension.identifier() + " chunk ("
                                    + chunk.getIntOr("xPos", 0) + ", " + chunk.getIntOr("zPos", 0)
                                    + ") section Y=" + section.get("Y") + " - " + invalid.getMessage(),
                            invalid);
                }
            }
        }
        return changed;
    }

    private static void write(CompoundTag container, BiomePalette updated) {
        var names = new ListTag();
        for (String name : updated.names()) names.add(StringTag.valueOf(name));
        container.put("palette", names);
        var data = updated.data();
        if (data == null)
            container.remove("data");
        else
            container.putLongArray("data", data);
    }
}
