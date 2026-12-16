package io.github.billstark001.worldmirror.legacy;

import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.format.SeedTerrainDigest;

import java.util.Map;
import java.util.TreeMap;
import java.util.HexFormat;
import io.github.billstark001.worldmirror.format.internal.CanonicalNbt;

/** Schema-zero capture receipts: intentionally no scope, player revision, baseline, or approval synthesis. */
public final class LegacyCaptureReceipt {
    public record Receipt(String source, long time) {}

    private LegacyCaptureReceipt() {}

    public static boolean isLegacy(Map<String, Object> chunk) {
        var body = body(chunk);
        return body != null && !body.containsKey("schema");
    }

    public static Receipt read(Map<String, Object> chunk, String node) {
        var body = body(chunk);
        if (body == null || body.containsKey("schema"))
            return null;
        if (!node.equals(body.get("node")) || !(body.get("source") instanceof String source)
                || (!source.equals("world_mirror") && !source.equals("replay_import"))
                || !(body.get("time") instanceof Long time) || time <= 0
                || !(body.get("digest") instanceof String digest) || !digest.equals(payloadDigest(chunk)))
            throw new IllegalArgumentException("Invalid legacy capture receipt");
        return new Receipt(source, time);
    }

    /** Proves the complete captured chunk, excluding only the receipt being verified. */
    public static String payloadDigest(Map<String, Object> chunk) {
        Map<String, Object> fields = new TreeMap<>(chunk);
        if (fields.get(MirrorFormat.ATTACHMENTS) instanceof Map<?, ?> attachments && attachments.containsKey(CaptureReceipt.ATTACHMENT)) {
            var others = new java.util.HashMap<>(attachments);
            others.remove(CaptureReceipt.ATTACHMENT);
            if (others.isEmpty())
                fields.remove(MirrorFormat.ATTACHMENTS);
            else
                fields.put(MirrorFormat.ATTACHMENTS, others);
        }
        return HexFormat.of().formatHex(CanonicalNbt.hash(out -> {
            out.writeInt(1);
            CanonicalNbt.writeTag(out, fields, 0);
        }));
    }

    private static Map<?, ?> body(Map<String, Object> chunk) {
        Object value = chunk.get(MirrorFormat.ATTACHMENTS);
        if (value == null)
            return null;
        if (!(value instanceof Map<?, ?> fields))
            throw new IllegalArgumentException("Invalid attachment compound");
        Object receipt = fields.get(CaptureReceipt.ATTACHMENT);
        if (receipt == null)
            return null;
        if (!(receipt instanceof Map<?, ?> body))
            throw new IllegalArgumentException("Invalid legacy receipt compound");
        return body;
    }
}
