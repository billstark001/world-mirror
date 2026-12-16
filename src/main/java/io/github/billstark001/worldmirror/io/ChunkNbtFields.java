package io.github.billstark001.worldmirror.io;

import net.minecraft.nbt.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Owns the typed NBT conversion at the shared receipt and fingerprint boundary. */
public final class ChunkNbtFields {
    private ChunkNbtFields() {}

    public static Map<String, Object> read(CompoundTag compound) {
        Map<String, Object> result = new HashMap<>();
        compound.entrySet().forEach(entry -> result.put(entry.getKey(), read(entry.getValue())));
        return result;
    }

    private static Object read(Tag tag) {
        return switch (tag) {
            case CompoundTag compound -> read(compound);
            case ListTag list -> list.stream().map(ChunkNbtFields::read).toList();
            case NumericTag number -> number.asNumber().orElseThrow();
            case StringTag string -> string.asString().orElseThrow();
            case ByteArrayTag array -> array.getAsByteArray().clone();
            case IntArrayTag array -> array.getAsIntArray().clone();
            case LongArrayTag array -> array.getAsLongArray().clone();
            default -> throw new IllegalArgumentException("Unsupported chunk NBT tag: " + tag.getId());
        };
    }

    public static CompoundTag write(Map<String, Object> fields) {
        var result = new CompoundTag();
        fields.forEach((name, value) -> result.put(name, tag(value)));
        return result;
    }

    private static Tag tag(Object value) {
        return switch (value) {
            case Byte number -> ByteTag.valueOf(number);
            case Short number -> ShortTag.valueOf(number);
            case Integer number -> IntTag.valueOf(number);
            case Long number -> LongTag.valueOf(number);
            case Float number -> FloatTag.valueOf(number);
            case Double number -> DoubleTag.valueOf(number);
            case String string -> StringTag.valueOf(string);
            case byte[] array -> new ByteArrayTag(array.clone());
            case int[] array -> new IntArrayTag(array.clone());
            case long[] array -> new LongArrayTag(array.clone());
            case Map<?, ?> map -> writeMap(map);
            case List<?> list -> writeList(list);
            default -> throw new IllegalArgumentException("Unsupported portable chunk value: " + value);
        };
    }

    private static CompoundTag writeMap(Map<?, ?> fields) {
        var result = new CompoundTag();
        fields.forEach((key, value) -> {
            if (!(key instanceof String name))
                throw new IllegalArgumentException("Non-string NBT compound key");
            result.put(name, tag(value));
        });
        return result;
    }

    private static ListTag writeList(List<?> fields) {
        var result = new ListTag();
        for (Object value : fields) {
            if (!result.add(tag(value)))
                throw new IllegalArgumentException("Mixed NBT list element types");
        }
        return result;
    }
}
