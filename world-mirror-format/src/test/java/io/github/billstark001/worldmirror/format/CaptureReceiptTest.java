package io.github.billstark001.worldmirror.format;

import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkCoordinate;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import io.github.billstark001.worldmirror.legacy.LegacyCaptureReceipt;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CaptureReceiptTest {
    private static final String HASH = "a".repeat(64);
    private static final CaptureReceipt.Scope SCOPE =
            new CaptureReceipt.Scope("mirror:fixture", "physical:namespace", "minecraft:overworld", 0, 0);

    @Test
    void canonicalRowCodecBindsAllFieldsAndDistinctAbsence() {
        var old = new ChunkRecord(0, 0, 1, "player", null, null, null, null, null, null, null);
        assertEquals(old, ChunkRecordCodec.decode(ChunkRecordCodec.encode(old)));
        var current = new ChunkRecord(0, 0, 10, "player", UUID.randomUUID().toString(), HASH, 11L,
                "remote:world", "replay_import", 2L, "v1:" + HASH);
        assertEquals(current, ChunkRecordCodec.decode(ChunkRecordCodec.encode(current)));
        assertNull(ChunkRecordCodec.decode(ChunkRecordCodec.encode(null)));
        assertFalse(java.util.Arrays.equals(ChunkRecordCodec.encode(old), ChunkRecordCodec.encode(null)));
        byte[] trailing = java.util.Arrays.copyOf(
                ChunkRecordCodec.encode(old), ChunkRecordCodec.encode(old).length + 1);
        assertThrows(IllegalArgumentException.class, () -> ChunkRecordCodec.decode(trailing));
        assertThrows(IllegalArgumentException.class, () -> ChunkRecordCodec.decode(new byte[] {99, 0}));
    }

    @Test
    void writerRejectsMissingOrMismatchedNativeCoordinates() {
        var receipt = new CaptureReceipt(SCOPE, "world_mirror", 2, null, null, null);
        var missing = chunk();
        missing.remove("xPos");
        assertThrows(IllegalArgumentException.class, () -> CaptureReceipt.write(missing, receipt));
        var mismatched = chunk();
        mismatched.put("zPos", 1);
        assertThrows(IllegalArgumentException.class, () -> CaptureReceipt.write(mismatched, receipt));
        var wrongType = chunk();
        wrongType.put("xPos", 0L);
        assertThrows(IllegalArgumentException.class, () -> CaptureReceipt.write(wrongType, receipt));
        assertEquals(receipt, CaptureReceipt.read(CaptureReceipt.write(chunk(), receipt), SCOPE));
    }

    @Test
    void payloadProofBindsScopeInputAndBothApprovalPresenceStates() {
        var previous = new ChunkRecord(0, 0, 1, "player", null, null, null, null, null, null, null);
        var input = new CaptureReceipt.Input(
                "remote:world", "world_mirror", 2, ChunkDigests.inputDigest(chunk()));
        var receipt = new CaptureReceipt(
                SCOPE, "world_mirror", 2, null, input, new CaptureReceipt.Approval(previous, HASH));
        var sealed = CaptureReceipt.write(chunk(), receipt);
        assertEquals(receipt, CaptureReceipt.read(sealed, SCOPE));
        assertEquals(
                "remote:world", receipt.indexRecord(ChunkDigests.payloadDigest(sealed), null).baseOrigin());
        assertThrows(IllegalArgumentException.class,
                ()
                        -> CaptureReceipt.read(sealed,
                                new CaptureReceipt.Scope(
                                        "mirror:other", SCOPE.namespace(), SCOPE.dimension(), 0, 0)));
        var changed = new HashMap<>(sealed);
        changed.put("InhabitedTime", 99L);
        assertThrows(IllegalArgumentException.class, () -> CaptureReceipt.read(changed, SCOPE));
        var absent = new CaptureReceipt(
                SCOPE, "world_mirror", 2, null, null, new CaptureReceipt.Approval(null, null));
        assertEquals(absent, CaptureReceipt.read(CaptureReceipt.write(chunk(), absent), SCOPE));
        var body = new HashMap<>(receipt.encode());
        var invalid = ChunkDigests.stringMap((Map<?, ?>) body.get("approved_before"));
        invalid.put("terrain_present", (byte) 0);
        body.put("approved_before", invalid);
        assertThrows(IllegalArgumentException.class, () -> CaptureReceipt.decode(body));
        var attachments = ChunkDigests.stringMap((Map<?, ?>) sealed.get(MirrorFormat.ATTACHMENTS));
        var modifiedBody = ChunkDigests.stringMap((Map<?, ?>) attachments.get(CaptureReceipt.ATTACHMENT));
        modifiedBody.put("source", "replay_import");
        attachments.put(CaptureReceipt.ATTACHMENT, modifiedBody);
        var tampered = new HashMap<>(sealed);
        tampered.put(MirrorFormat.ATTACHMENTS, attachments);
        assertThrows(IllegalArgumentException.class, () -> CaptureReceipt.read(tampered, SCOPE));
    }

    @Test
    void playerRevisionIsUuidAndNoCompletionTimeIsInvented() {
        String revision = UUID.randomUUID().toString();
        var receipt = new CaptureReceipt(SCOPE, "player", 3, revision, null, null);
        var sealed = CaptureReceipt.write(chunk(), receipt);
        var row = CaptureReceipt.read(sealed, SCOPE).indexRecord(ChunkDigests.payloadDigest(sealed), null);
        assertEquals(revision, row.editRevision());
        assertNull(row.completedAt());
        assertThrows(IllegalArgumentException.class,
                () -> new CaptureReceipt(SCOPE, "player", 3, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new CaptureReceipt(SCOPE, "world_mirror", 3, revision, null, null));
    }

    @Test
    void verifiedEquivalentObservationMayAdvanceWithoutResavingReceipt() {
        var input = new CaptureReceipt.Input("remote:world", "world_mirror", 2, "v1:" + HASH);
        var receipt = new CaptureReceipt(SCOPE, "world_mirror", 2, null, input, null);
        assertTrue(receipt.represents(receipt.indexRecord(HASH, 3L), HASH));
        var advanced =
                new ChunkRecord(0, 0, 5, "world_mirror", null, HASH, 3L, "remote:world", "world_mirror", 5L,
                        "v1:"
                                + "b".repeat(64));
        assertTrue(receipt.represents(advanced, HASH));
        assertFalse(receipt.represents(advanced, "c".repeat(64)));
        var changedSameEvent =
                new ChunkRecord(0, 0, 2, "world_mirror", null, HASH, 3L, "remote:world", "world_mirror", 2L,
                        "v1:"
                                + "b".repeat(64));
        assertFalse(receipt.represents(changedSameEvent, HASH));
        var player = new CaptureReceipt(SCOPE, "player", 5, UUID.randomUUID().toString(), input, null);
        assertTrue(player.represents(player.indexRecord(HASH, null), HASH));
        var wrongPlayerTime = new ChunkRecord(0, 0, 6, "player", player.editRevision(), HASH, null,
                input.origin(), input.source(), input.time(), input.digest());
        assertFalse(player.represents(wrongPlayerTime, HASH));
    }

    @Test
    void inputDigestExcludesOnlyDocumentedCaptureMetadataAndKeepsTerrainChanges() {
        var first = chunk();
        var later = new HashMap<>(first);
        later.put("LastUpdate", 99L);
        later.put("ReplayRecovered", Map.of("CaptureTimestampMillis", 999L));
        assertEquals(ChunkDigests.inputDigest(first), ChunkDigests.inputDigest(later));
        later.put("block_entities", List.of(Map.of("id", "minecraft:chest", "Items", List.of())));
        assertNotEquals(ChunkDigests.inputDigest(first), ChunkDigests.inputDigest(later));
        assertTrue(ChunkDigests.inputDigest(first).matches("v1:[0-9a-f]{64}"));
        var missingStatus = new HashMap<>(first);
        missingStatus.remove("Status");
        assertEquals(ChunkDigests.inputDigest(missingStatus),
                ChunkDigests.inputDigest(new HashMap<>(missingStatus)));
    }

    @Test
    void explicitLegacyDecoderNeverSynthesizesCurrentReceiptFields() {
        var terrain = chunk();
        var body = Map.of("node", SCOPE.node(), "source", "world_mirror", "time", 1L, "digest",
                io.github.billstark001.worldmirror.legacy.LegacyCaptureReceipt.payloadDigest(terrain));
        var legacy = new HashMap<>(terrain);
        legacy.put(MirrorFormat.ATTACHMENTS, Map.of(CaptureReceipt.ATTACHMENT, body));
        assertTrue(LegacyCaptureReceipt.isLegacy(legacy));
        assertEquals(new LegacyCaptureReceipt.Receipt("world_mirror", 1),
                LegacyCaptureReceipt.read(legacy, SCOPE.node()));
        assertThrows(IllegalArgumentException.class, () -> CaptureReceipt.read(legacy, SCOPE));
        var current =
                CaptureReceipt.write(terrain, new CaptureReceipt(SCOPE, "world_mirror", 2, null, null, null));
        assertFalse(LegacyCaptureReceipt.isLegacy(current));
        assertNull(LegacyCaptureReceipt.read(current, SCOPE.node()));
    }

    @Test
    void assessmentSeparatesStalePriorityAndUnknownBaseline() {
        var priorities = Map.of("player", 0, "world_mirror", 10, "replay_import", 10);
        var unknown = new ChunkRecord(0, 0, 100, "player", null, null, null, null, null, null, null);
        var known = new ChunkRecord(
                0, 0, 100, "player", null, null, null, "remote:world", "world_mirror", 10L, "v1:" + HASH);
        var changed = new ChunkUpdate(SCOPE.dimension(), new ChunkCoordinate(0, 0), 20, "world_mirror",
                "remote:world",
                "v1:"
                        + "b".repeat(64));
        assertEquals(ChunkUpdatePolicy.Reason.BASE_UNKNOWN,
                ChunkUpdatePolicy.assess(changed, unknown, priorities).reason());
        assertEquals(ChunkUpdatePolicy.Reason.PRIORITY_BLOCKED,
                ChunkUpdatePolicy.assess(changed, known, priorities).reason());
        assertEquals(ChunkUpdatePolicy.Reason.UNCHANGED_INPUT,
                ChunkUpdatePolicy
                        .assess(new ChunkUpdate(SCOPE.dimension(), changed.coordinate(), 20, "world_mirror",
                                        "remote:world", "v1:" + HASH),
                                known, priorities)
                        .reason());
        assertEquals(ChunkUpdatePolicy.Reason.STALE,
                ChunkUpdatePolicy
                        .assess(new ChunkUpdate(SCOPE.dimension(), changed.coordinate(), 9, "world_mirror",
                                        "remote:world", changed.inputDigest()),
                                known, priorities)
                        .reason());
        assertThrows(IllegalArgumentException.class,
                ()
                        -> new ChunkUpdate(SCOPE.dimension(), changed.coordinate(), 20, "world_mirror",
                                "remote:world", null));
    }

    private static Map<String, Object> chunk() {
        return new HashMap<>(Map.of("xPos", 0, "zPos", 0, "DataVersion", 1, "Status", "minecraft:full",
                "LastUpdate", 1L, "sections", List.of(), "block_entities", List.of(), "block_ticks",
                List.of(), "fluid_ticks", List.of()));
    }
}
