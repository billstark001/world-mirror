package io.github.billstark001.worldmirror.format;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;

/** Validated biome samples. The host selects the cell count from the native container and data version. */
public final class BiomePalette {
    private static final Pattern ID = Pattern.compile("(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+");
    private final List<String> names;
    private final long[] data;
    private final int bits;
    private final int cells;

    private BiomePalette(List<String> names, long[] data, int cells) {
        this.names = List.copyOf(names);
        this.data = data;
        this.bits = PackedPalette.bits(names.size());
        this.cells = cells;
    }

    private static void requireCells(int cells) {
        if (cells != 64 && cells != 4096)
            throw new IllegalArgumentException("Unsupported biome sample count " + cells);
    }

    /** A single value has no data tag. Even an unused out-of-range sample invalidates the container. */
    public static BiomePalette read(List<String> names, long[] data, int cells) {
        requireCells(cells);
        if (names.isEmpty() || names.size() > cells)
            throw new IllegalArgumentException("Invalid biome palette size " + names.size());
        for (String name : names)
            if (name == null || !ID.matcher(name).matches())
                throw new IllegalArgumentException("Invalid biome name " + name);
        PackedPalette.validate(names.size(), 0, cells, data);
        return new BiomePalette(names, data == null ? null : data.clone(), cells);
    }

    public static BiomePalette pack(List<String> samples) {
        requireCells(samples.size());
        var indices = new LinkedHashMap<String, Integer>();
        int[] packed = new int[samples.size()];
        for (int cell = 0; cell < samples.size(); cell++)
            packed[cell] = indices.computeIfAbsent(samples.get(cell), ignored -> indices.size());
        return read(new ArrayList<>(indices.keySet()), PackedPalette.pack(indices.size(), 0, packed),
                samples.size());
    }

    public List<String> names() {
        return names;
    }

    public long[] data() {
        return data == null ? null : data.clone();
    }

    public String nameAt(int cell) {
        java.util.Objects.checkIndex(cell, cells);
        return names.get(PackedPalette.cell(data, bits, cell));
    }

    public boolean uses(String biome) {
        if (!names.contains(biome))
            return false;
        if (names.size() == 1)
            return true;
        for (int cell = 0; cell < cells; cell++)
            if (nameAt(cell).equals(biome))
                return true;
        return false;
    }

    public boolean sameSamples(BiomePalette other) {
        if (cells != other.cells)
            return false;
        for (int cell = 0; cell < cells; cell++)
            if (!nameAt(cell).equals(other.nameAt(cell)))
                return false;
        return true;
    }

    /** Return this object unchanged when no owned id occurs, including unused palette entries. */
    public BiomePalette forSeededWorld(String dimension) {
        MirrorBiome owned = MirrorBiome.forDimension(dimension);
        boolean changed = false;
        for (String name : names) {
            if (name.startsWith("worldmirror:")) {
                if (owned == null || !name.equals(owned.id()))
                    throw new IllegalArgumentException("Unexpected owned biome " + name + " in " + dimension);
                changed = true;
            }
        }
        if (!changed)
            return this;
        var indices = new LinkedHashMap<String, Integer>();
        int[] remap = new int[names.size()];
        for (int i = 0; i < names.size(); i++) {
            String key = names.get(i).equals(owned.id()) ? owned.replacement() : names.get(i);
            remap[i] = indices.computeIfAbsent(key, ignored -> indices.size());
        }
        long[] words = data;
        if (indices.size() != names.size()) {
            int[] values = new int[cells];
            for (int cell = 0; cell < cells; cell++)
                values[cell] = remap[PackedPalette.cell(data, bits, cell)];
            words = PackedPalette.pack(indices.size(), 0, values);
        }
        return new BiomePalette(new ArrayList<>(indices.keySet()), words, cells);
    }
}
