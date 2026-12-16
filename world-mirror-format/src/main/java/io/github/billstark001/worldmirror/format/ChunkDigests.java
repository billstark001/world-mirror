package io.github.billstark001.worldmirror.format;

import io.github.billstark001.worldmirror.format.internal.CanonicalNbt;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/** Canonical typed-NBT fingerprints. Compression and map iteration order do not affect them. */
public final class ChunkDigests {
    private ChunkDigests() {}

    /** Schema-two payload proof excludes only its own outer digest; all scope and approval fields remain bound. */
    public static String payloadDigest(Map<String, Object> chunk) {
        var fields = new HashMap<>(chunk);
        Object raw = fields.get(MirrorFormat.ATTACHMENTS);
        if (raw instanceof Map<?, ?> attachments && attachments.get(CaptureReceipt.ATTACHMENT) instanceof Map<?, ?> receipt) {
            var metadata = stringMap(attachments);
            var proof = stringMap(receipt);
            proof.remove("digest");
            metadata.put(CaptureReceipt.ATTACHMENT, proof);
            fields.put(MirrorFormat.ATTACHMENTS, metadata);
        }
        return HexFormat.of().formatHex(CanonicalNbt.hash(out -> {
            out.writeInt(2);
            CanonicalNbt.writeTag(out, fields, 0);
        }));
    }

    /** Input v1 strips destination provenance and capture timestamps, using the existing tickless LastUpdate equivalence. */
    public static String inputDigest(Map<String, Object> chunk) {
        var fields = new HashMap<>(chunk);
        fields.remove("ReplayRecovered");
        if (fields.get(MirrorFormat.ATTACHMENTS) instanceof Map<?, ?> attachments) {
            var metadata = stringMap(attachments);
            metadata.remove(CaptureReceipt.ATTACHMENT);
            metadata.remove(SeedTerrainDigest.ATTACHMENT);
            if (metadata.remove(SeedTerrainDigest.BLENDING_ATTACHMENT) != null)
                fields.remove(SeedTerrainDigest.BLENDING_DATA);
            if (metadata.isEmpty())
                fields.remove(MirrorFormat.ATTACHMENTS);
            else
                fields.put(MirrorFormat.ATTACHMENTS, metadata);
        }
        if (("full".equals(fields.get("Status")) || "minecraft:full".equals(fields.get("Status")))
                && fields.get("LastUpdate") instanceof Long
                && fields.get("block_ticks") instanceof List<?> blockTicks && blockTicks.isEmpty()
                && fields.get("fluid_ticks") instanceof List<?> fluidTicks && fluidTicks.isEmpty())
            fields.remove("LastUpdate");
        return "v1:" + HexFormat.of().formatHex(CanonicalNbt.hash(out -> {
            out.writeUTF("worldmirror:input");
            out.writeInt(1);
            CanonicalNbt.writeTag(out, fields, 0);
        }));
    }

    static Map<String, Object> stringMap(Map<?, ?> source) {
        var result = new HashMap<String, Object>();
        source.forEach((key, value) -> {
            if (!(key instanceof String name))
                throw new IllegalArgumentException("NBT compound key must be a string");
            result.put(name, value);
        });
        return result;
    }
}
