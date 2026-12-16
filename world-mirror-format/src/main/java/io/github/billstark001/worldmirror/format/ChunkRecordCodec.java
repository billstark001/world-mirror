package io.github.billstark001.worldmirror.format;

import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Canonical, reversible full-row key, including an explicit absent-row marker. */
public final class ChunkRecordCodec {
    private static final int SCHEMA = 1;
    private static final int MAX_BYTES = 65536;

    private ChunkRecordCodec() {}

    public static byte[] encode(ChunkRecord row) {
        try {
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                out.writeByte(SCHEMA);
                out.writeBoolean(row != null);
                if (row != null)
                    write(out, row);
            }
            return bytes.toByteArray();
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot encode chunk row", failure);
        }
    }

    public static ChunkRecord decode(byte[] encoded) {
        if (encoded == null || encoded.length > MAX_BYTES)
            throw new IllegalArgumentException("Unsupported chunk row encoding");
        try {
            try (var in = new DataInputStream(new ByteArrayInputStream(encoded))) {
                if (in.readUnsignedByte() != SCHEMA)
                    throw new IllegalArgumentException("Unsupported chunk row schema");
                ChunkRecord row = in.readBoolean() ? read(in) : null;
                if (in.available() != 0 || !Arrays.equals(encode(row), encoded))
                    throw new IllegalArgumentException("Noncanonical chunk row encoding");
                return row;
            }
        } catch (IOException failure) {
            throw new IllegalArgumentException("Truncated chunk row encoding", failure);
        }
    }

    private static void write(DataOutputStream out, ChunkRecord row) throws IOException {
        out.writeInt(row.x());
        out.writeInt(row.z());
        out.writeLong(row.updateTime());
        string(out, row.updateSource());
        string(out, row.editRevision());
        string(out, row.payloadDigest());
        number(out, row.completedAt());
        string(out, row.baseOrigin());
        string(out, row.baseSource());
        number(out, row.baseTime());
        string(out, row.baseDigest());
    }

    private static ChunkRecord read(DataInputStream in) throws IOException {
        return new ChunkRecord(in.readInt(), in.readInt(), in.readLong(), string(in), string(in), string(in),
                number(in), string(in), string(in), number(in), string(in));
    }

    private static void string(DataOutputStream out, String value) throws IOException {
        if (value == null) {
            out.writeInt(-1);
            return;
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static String string(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length == -1)
            return null;
        if (length < 0 || length > 16384 || length > in.available())
            throw new IllegalArgumentException("Invalid chunk row string length");
        return new String(in.readNBytes(length), StandardCharsets.UTF_8);
    }

    private static void number(DataOutputStream out, Long value) throws IOException {
        out.writeBoolean(value != null);
        if (value != null)
            out.writeLong(value);
    }

    private static Long number(DataInputStream in) throws IOException {
        return in.readBoolean() ? in.readLong() : null;
    }
}
