package io.github.billstark001.worldmirror.format;

/** Non-spanning paletted-container and heightmap words. Entries never straddle two longs. */
public final class PackedPalette {
    private PackedPalette() {}

    public static int bits(int size) {
        if (size <= 0)
            throw new IllegalArgumentException("Empty palette");
        return Integer.SIZE - Integer.numberOfLeadingZeros(size - 1);
    }

    public static int wordCount(int cells, int bits) {
        if (cells < 0 || bits < 0 || bits > 31)
            throw new IllegalArgumentException("Invalid packed array dimensions");
        return bits == 0 ? 0 : Math.ceilDiv(cells, Long.SIZE / bits);
    }

    public static int cell(long[] data, int bits, int index) {
        if (bits == 0)
            return 0;
        int perWord = Long.SIZE / bits;
        return (int) ((data[index / perWord] >>> ((index % perWord) * bits)) & ((1L << bits) - 1));
    }

    /** Validate disk storage, including entries in the last, possibly partial word. */
    public static void validate(int size, int minimumBits, int cells, long[] data) {
        if (size <= 0 || size > cells || minimumBits < 0 || minimumBits > 31)
            throw new IllegalArgumentException("Invalid palette dimensions");
        int bits = size == 1 ? 0 : Math.max(minimumBits, bits(size));
        int words = wordCount(cells, bits);
        if (words == 0 ? data != null : data == null || data.length != words)
            throw new IllegalArgumentException("Invalid packed array, expected " + words + " words");
        if (size != (1 << bits))
            for (int index = 0; index < cells; index++)
                if (cell(data, bits, index) >= size)
                    throw new IllegalArgumentException("Invalid palette index at sample " + index);
    }

    /** Disk palettes use a minimum of four bits for multi-value block states and zero for biomes. */
    public static long[] pack(int size, int minimumBits, int[] indices) {
        if (minimumBits < 0 || minimumBits > 31)
            throw new IllegalArgumentException("Invalid minimum palette width");
        int bits = Math.max(minimumBits, bits(size));
        for (int index : indices)
            if (index < 0 || index >= size)
                throw new IllegalArgumentException("Palette index out of range " + index);
        if (size == 1)
            return null;
        long[] words = new long[wordCount(indices.length, bits)];
        int perWord = Long.SIZE / bits;
        for (int cell = 0; cell < indices.length; cell++)
            words[cell / perWord] |= (long) indices[cell] << ((cell % perWord) * bits);
        return words;
    }
}
