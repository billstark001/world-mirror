package io.github.billstark001.worldmirror.format;

import static io.github.billstark001.worldmirror.format.internal.CanonicalNbt.hash;
import static io.github.billstark001.worldmirror.format.internal.CanonicalNbt.writeTag;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Canonical seed terrain fingerprint shared by Minecraft and standalone NBT readers. */
public final class SeedTerrainDigest {
    public static final String ATTACHMENT = "worldmirror:seed_generated";
    public static final String SEED_SCHEMA = "schema";
    public static final int SEED_SCHEMA_VERSION = 1;
    public static final String SEED_EDITED = "edited";
    public static final String EPOCH = "epoch";
    public static final String DATA_VERSION = "data_version";
    public static final String BASELINE = "baseline";
    public static final String BLENDING_ATTACHMENT = "worldmirror:seed_blending";
    public static final String BLENDING_DATA = "blending_data";
    public static final int BLENDING_MIN_SECTION = -4;
    public static final int BLENDING_MAX_SECTION = 20;

    private static final int SCHEMA = 1;

    private SeedTerrainDigest() {}

    /** Schema 1 never covered the protochunk noise container. Such a baseline cannot authorize deletion. */
    public static boolean verifies(Map<String, Object> chunk, String baseline) {
        for (Object item : list(chunk.get("sections"))) {
            if (item instanceof Map<?, ?> section && section.containsKey("noise_biomes"))
                return false;
        }
        return digest(chunk).equals(baseline);
    }

    /** Numeric wrappers and primitive arrays retain their corresponding NBT tag types. */
    public static String digest(Map<String, Object> chunk) {
        Map<Byte, Map<String, Object>> sections = new TreeMap<>();
        var heights = new HashSet<Byte>();
        for (Object item : list(chunk.get("sections"))) {
            if (!(item instanceof Map<?, ?> section) || !(section.get("Y") instanceof Byte y))
                throw new IllegalArgumentException("Invalid chunk section height");
            if (!heights.add(y))
                throw new IllegalArgumentException("Duplicate chunk section height");
            var terrain = new TreeMap<String, Object>();
            terrain.put("Y", y);
            for (String key : List.of("block_states", "biomes")) {
                if (section.containsKey(key)) {
                    Object value = section.get(key);
                    if (!(value instanceof Map<?, ?>))
                        throw new IllegalArgumentException("Invalid section tag " + key);
                    terrain.put(key, value);
                }
            }
            if (terrain.size() > 1)
                sections.put(y, terrain);
        }

        List<byte[]> blockEntities = new ArrayList<>();
        for (Object entity : list(chunk.getOrDefault("block_entities", List.of()))) {
            if (!(entity instanceof Map<?, ?>))
                throw new IllegalArgumentException("Invalid block entity");
            blockEntities.add(hash(out -> writeTag(out, entity, 0)));
        }
        blockEntities.sort(Arrays::compareUnsigned);
        byte[] digest = hash(out -> {
            out.writeInt(SCHEMA);
            out.writeInt(sections.size());
            for (Map<String, Object> section : sections.values()) writeTag(out, section, 0);
            out.writeInt(blockEntities.size());
            for (byte[] entity : blockEntities) out.write(entity);
        });
        return HexFormat.of().formatHex(digest);
    }

    private static List<?> list(Object tag) {
        if (tag instanceof List<?> list)
            return list;
        throw new IllegalArgumentException("Expected an NBT list");
    }
}
