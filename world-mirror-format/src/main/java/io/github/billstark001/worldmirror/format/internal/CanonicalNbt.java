package io.github.billstark001.worldmirror.format.internal;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
/** Canonical typed NBT encoding shared by current proofs and explicit legacy readers. */
public final class CanonicalNbt {
    private static final int MAX_DEPTH = 512;
    private CanonicalNbt() {}
    public static void writeTag(DataOutputStream out, Object tag, int depth) throws IOException {
        if (depth > MAX_DEPTH)
            throw new IllegalArgumentException("NBT exceeds the terrain fingerprint depth limit");
        switch (tag) {
            case Byte value -> {
                out.writeByte(1);
                out.writeByte(value);
            }
            case Short value -> {
                out.writeByte(2);
                out.writeShort(value);
            }
            case Integer value -> {
                out.writeByte(3);
                out.writeInt(value);
            }
            case Long value -> {
                out.writeByte(4);
                out.writeLong(value);
            }
            case Float value -> {
                out.writeByte(5);
                out.writeInt(Float.floatToIntBits(value));
            }
            case Double value -> {
                out.writeByte(6);
                out.writeLong(Double.doubleToLongBits(value));
            }
            case byte[] values -> {
                out.writeByte(7);
                out.writeInt(values.length);
                out.write(values);
            }
            case String value -> {
                out.writeByte(8);
                writeString(out, value);
            }
            case List<?> values -> {
                out.writeByte(9);
                out.writeInt(values.size());
                for (Object value : values) writeTag(out, value, depth + 1);
            }
            case Map<?, ?> values -> {
                out.writeByte(10);
                Map<String, Object> sorted = new TreeMap<>();
                values.forEach((key, value) -> {
                    if (!(key instanceof String name))
                        throw new IllegalArgumentException("Expected an NBT compound key");
                    sorted.put(name, value);
                });
                out.writeInt(sorted.size());
                for (var entry : sorted.entrySet()) {
                    writeString(out, entry.getKey());
                    writeTag(out, entry.getValue(), depth + 1);
                }
            }
            case int[] values -> {
                out.writeByte(11);
                out.writeInt(values.length);
                for (int value : values) out.writeInt(value);
            }
            case long[] values -> {
                out.writeByte(12);
                out.writeInt(values.length);
                for (long value : values) out.writeLong(value);
            }
            case null, default -> throw new IllegalArgumentException("Unsupported NBT fingerprint tag");
        }
    }

    private static void writeString(DataOutputStream out, String value) throws IOException {
        out.writeInt(value.length());
        out.writeChars(value);
    }

    @FunctionalInterface
    public interface Write {
        void write(DataOutputStream output) throws IOException;
    }

    public static byte[] hash(Write write) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var output = new DataOutputStream(
                         new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
                write.write(output);
            }
            return digest.digest();
        } catch (IOException | NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Cannot compute terrain fingerprint", failure);
        }
    }
}
