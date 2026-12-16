package io.github.billstark001.worldmirror.format;

import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Schema-two native receipt body; its outer payload proof is stamped by write(). */
public record CaptureReceipt(CaptureReceipt.Scope scope, String source, long time, String editRevision,
        CaptureReceipt.Input input, CaptureReceipt.Approval approvedBefore) {
    public static final int SCHEMA_VERSION = 2;
    public static final String ATTACHMENT = "worldmirror:capture_receipt";
    private static final Set<String> FIELDS = Set.of("schema", "node", "namespace", "dimension", "x", "z",
            "source", "time", "player_revision", "input", "approved_before", "digest");

    public record Scope(String node, String namespace, String dimension, int x, int z) {
        public Scope {
            var kind = WorldLineage.kindOfId(node);
            if (kind != WorldLineage.Kind.MIRROR && kind != WorldLineage.Kind.SNAPSHOT)
                throw new IllegalArgumentException("Receipt requires a mirror or snapshot node");
            ChunkValues.text(namespace, "index namespace");
            ChunkValues.text(dimension, "dimension");
        }
    }

    public record Input(String origin, String source, long time, String digest) {
        public Input {
            ChunkValues.origin(origin);
            ChunkValues.text(source, "input source");
            ChunkValues.time(time);
            ChunkValues.inputDigest(digest);
        }
    }

    public record Approval(ChunkRecord previousIndex, String localDigest) {
        public Approval {
            if (localDigest != null)
                ChunkValues.payloadDigest(localDigest);
        }
    }

    public CaptureReceipt {
        Objects.requireNonNull(scope, "scope");
        ChunkValues.text(source, "receipt source");
        ChunkValues.time(time);
        if ("player".equals(source)) {
            ChunkValues.revision(editRevision);
        } else if (editRevision != null) {
            throw new IllegalArgumentException("Only player receipts carry an edit revision");
        }
        if (approvedBefore != null && approvedBefore.previousIndex() != null
                && (scope.x() != approvedBefore.previousIndex().x()
                        || scope.z() != approvedBefore.previousIndex().z()))
            throw new IllegalArgumentException("Approval row has different chunk coordinates");
        if (ChunkIndexStore.SEED_GENERATED.equals(source))
            throw new IllegalArgumentException("Seed provenance uses its own attachment");
    }

    /** The exact mapping used by native and standalone publishers after media verification. */
    public ChunkRecord indexRecord(String payloadDigest, Long completedAt) {
        return new ChunkRecord(scope.x(), scope.z(), time, source, editRevision, payloadDigest, completedAt,
                input == null ? null : input.origin(), input == null ? null : input.source(),
                input == null ? null : input.time(), input == null ? null : input.digest());
    }

    /**
     * A verified payload can remain installed while a newer equivalent nonplayer
     * observation advances its index time and baseline. Same-event rows and
     * player revisions still require the receipt's complete provenance.
     */
    public boolean represents(ChunkRecord row, String actualPayloadDigest) {
        ChunkValues.payloadDigest(actualPayloadDigest);
        if (row == null || row.x() != scope.x() || row.z() != scope.z() || !source.equals(row.updateSource())
                || !Objects.equals(editRevision, row.editRevision())
                || !actualPayloadDigest.equals(row.payloadDigest()) || row.updateTime() < time)
            return false;
        if ("player".equals(source) || row.updateTime() == time)
            return row.equals(indexRecord(actualPayloadDigest, row.completedAt()));
        return true;
    }

    /** Receipt compound without the self-referential outer digest. Numeric wrappers preserve NBT types. */
    public Map<String, Object> encode() {
        var body = new HashMap<String, Object>();
        body.put("schema", SCHEMA_VERSION);
        body.put("node", scope.node());
        body.put("namespace", scope.namespace());
        body.put("dimension", scope.dimension());
        body.put("x", scope.x());
        body.put("z", scope.z());
        body.put("source", source);
        body.put("time", time);
        if (editRevision != null)
            body.put("player_revision", editRevision);
        if (input != null)
            body.put("input",
                    Map.of("origin", input.origin(), "source", input.source(), "time", input.time(), "digest",
                            input.digest()));
        if (approvedBefore != null) {
            var approval = new HashMap<String, Object>();
            approval.put("index_present", (byte) (approvedBefore.previousIndex() == null ? 0 : 1));
            if (approvedBefore.previousIndex() != null)
                approval.put("index", ChunkRecordCodec.encode(approvedBefore.previousIndex()));
            approval.put("terrain_present", (byte) (approvedBefore.localDigest() == null ? 0 : 1));
            if (approvedBefore.localDigest() != null)
                approval.put("terrain_digest", approvedBefore.localDigest());
            body.put("approved_before", approval);
        }
        return Map.copyOf(body);
    }

    public static CaptureReceipt decode(Map<String, Object> body) {
        if (!FIELDS.containsAll(body.keySet()) || integer(body, "schema") != SCHEMA_VERSION)
            throw new IllegalArgumentException("Unsupported capture receipt schema or fields");
        Scope scope = new Scope(text(body, "node"), text(body, "namespace"), text(body, "dimension"),
                integer(body, "x"), integer(body, "z"));
        Input input = null;
        if (body.containsKey("input")) {
            var fields = compound(body.get("input"));
            if (!fields.keySet().equals(Set.of("origin", "source", "time", "digest")))
                throw new IllegalArgumentException("Invalid receipt input fields");
            input = new Input(text(fields, "origin"), text(fields, "source"), number(fields, "time"),
                    text(fields, "digest"));
        }
        Approval approval = null;
        if (body.containsKey("approved_before")) {
            var fields = compound(body.get("approved_before"));
            if (!Set.of("index_present", "index", "terrain_present", "terrain_digest")
                            .containsAll(fields.keySet()))
                throw new IllegalArgumentException("Invalid approval fields");
            boolean indexed = presence(fields, "index_present");
            boolean terrain = presence(fields, "terrain_present");
            if (indexed != fields.containsKey("index") || terrain != fields.containsKey("terrain_digest"))
                throw new IllegalArgumentException("Approval presence does not match evidence");
            ChunkRecord previous = null;
            if (indexed) {
                if (!(fields.get("index") instanceof byte[] bytes))
                    throw new IllegalArgumentException("Approval index must be a byte array");
                previous = ChunkRecordCodec.decode(bytes);
                if (previous == null)
                    throw new IllegalArgumentException("Present approval index cannot encode absence");
            }
            approval = new Approval(previous, terrain ? text(fields, "terrain_digest") : null);
        }
        return new CaptureReceipt(scope, text(body, "source"), number(body, "time"),
                body.containsKey("player_revision") ? text(body, "player_revision") : null, input, approval);
    }

    /** Shallow-copies containers on the attachment path; never mutates the supplied terrain. */
    public static Map<String, Object> write(Map<String, Object> chunk, CaptureReceipt receipt) {
        requireCoordinates(chunk, Objects.requireNonNull(receipt, "receipt").scope());
        var result = new HashMap<>(chunk);
        var attachments = chunk.containsKey(MirrorFormat.ATTACHMENTS)
                ? compound(chunk.get(MirrorFormat.ATTACHMENTS))
                : new HashMap<String, Object>();
        var body = new HashMap<>(receipt.encode());
        attachments.put(CaptureReceipt.ATTACHMENT, body);
        result.put(MirrorFormat.ATTACHMENTS, attachments);
        body.put("digest", ChunkDigests.payloadDigest(result));
        return result;
    }

    public static CaptureReceipt read(Map<String, Object> chunk, Scope expected) {
        Object raw = chunk.get(MirrorFormat.ATTACHMENTS);
        if (raw == null)
            return null;
        var attachments = compound(raw);
        if (!attachments.containsKey(CaptureReceipt.ATTACHMENT))
            return null;
        var body = compound(attachments.get(CaptureReceipt.ATTACHMENT));
        var receipt = decode(body);
        if (!receipt.scope().equals(Objects.requireNonNull(expected, "expected")))
            throw new IllegalArgumentException("Capture receipt scope does not match destination");
        if (!ChunkValues.payloadDigest(text(body, "digest")).equals(ChunkDigests.payloadDigest(chunk)))
            throw new IllegalArgumentException("Capture receipt payload proof does not match terrain");
        requireCoordinates(chunk, expected);
        return receipt;
    }

    private static void requireCoordinates(Map<String, Object> chunk, Scope scope) {
        if (!(chunk.get("xPos") instanceof Integer x) || !(chunk.get("zPos") instanceof Integer z)
                || x != scope.x() || z != scope.z())
            throw new IllegalArgumentException("Capture receipt requires matching terrain coordinates");
    }

    private static Map<String, Object> compound(Object value) {
        if (!(value instanceof Map<?, ?> fields))
            throw new IllegalArgumentException("Expected receipt compound");
        return ChunkDigests.stringMap(fields);
    }

    private static String text(Map<String, Object> fields, String key) {
        if (!(fields.get(key) instanceof String value))
            throw new IllegalArgumentException("Invalid receipt string " + key);
        return value;
    }

    private static int integer(Map<String, Object> fields, String key) {
        if (!(fields.get(key) instanceof Integer value))
            throw new IllegalArgumentException("Invalid receipt integer " + key);
        return value;
    }

    private static long number(Map<String, Object> fields, String key) {
        if (!(fields.get(key) instanceof Long value))
            throw new IllegalArgumentException("Invalid receipt long " + key);
        return value;
    }

    private static boolean presence(Map<String, Object> fields, String key) {
        if (!(fields.get(key) instanceof Byte value) || (value != 0 && value != 1))
            throw new IllegalArgumentException("Invalid approval presence " + key);
        return value == 1;
    }
}
