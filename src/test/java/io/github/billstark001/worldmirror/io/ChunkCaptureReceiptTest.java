package io.github.billstark001.worldmirror.io;

import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.format.SeedTerrainDigest;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ChunkCaptureReceiptTest {
    private static final CaptureReceipt.Scope SCOPE =
            new CaptureReceipt.Scope("mirror:receipt", "server:receipt", "minecraft:the_nether", -3, 7);

    @Test
    void nativeRoundTripBindsScopeAndPayload() {
        var chunk = chunk();
        var receipt = capture(chunk);
        ChunkCaptureReceipt.write(chunk, receipt);
        assertEquals(receipt, ChunkCaptureReceipt.read(chunk, SCOPE));
        assertThrows(IllegalArgumentException.class,
                ()
                        -> ChunkCaptureReceipt.read(chunk,
                                new CaptureReceipt.Scope(
                                        SCOPE.node(), SCOPE.namespace(), "minecraft:overworld", -3, 7)));
        chunk.putInt("marker", 2);
        assertThrows(IllegalArgumentException.class, () -> ChunkCaptureReceipt.read(chunk, SCOPE));
    }

    @Test
    void approvalIsSealedAndCandidateComparisonRemovesOnlyThatInstallationField() {
        var candidate = chunk();
        var pending = capture(candidate);
        ChunkCaptureReceipt.write(candidate, pending);
        var installed = ChunkCaptureReceipt.withoutReceipt(candidate);
        var approved =
                new CaptureReceipt(pending.scope(), pending.source(), pending.time(), null, pending.input(),
                        new CaptureReceipt.Approval(null, ChunkCaptureReceipt.payloadDigest(chunk())));
        ChunkCaptureReceipt.write(installed, approved);
        assertTrue(ChunkCaptureReceipt.sameAttachment(installed, candidate, SCOPE));
        receipt(installed).remove("approved_before");
        assertThrows(IllegalArgumentException.class, () -> ChunkCaptureReceipt.read(installed, SCOPE));
    }

    @Test
    void playerRevisionAndBaselineSurviveNativeEncodingWithoutAliasing() {
        var chunk = chunk();
        var input = capture(chunk).input();
        var revision = UUID.randomUUID().toString();
        var saved = new CaptureReceipt(SCOPE, "player", 41L, revision, input, null);
        ChunkCaptureReceipt.write(chunk, saved);
        var detached = ChunkCaptureReceipt.withoutReceipt(chunk);
        detached.getListOrEmpty("sections").add(new CompoundTag());
        assertTrue(chunk.getListOrEmpty("sections").isEmpty());
        var decoded = ChunkCaptureReceipt.read(chunk, SCOPE);
        assertEquals(revision, decoded.editRevision());
        assertEquals(input, decoded.input());
        var indexed = decoded.indexRecord(ChunkCaptureReceipt.payloadDigest(chunk), null);
        assertFalse(ChunkCaptureReceipt.isUnsettled(chunk, SCOPE, indexed));
        assertNull(indexed.completedAt());
    }

    @Test
    void releasedReceiptUsesOnlyTheExplicitLegacyDecoder() {
        var chunk = chunk();
        var proof = new CompoundTag();
        proof.putString("node", SCOPE.node());
        proof.putString("source", "world_mirror");
        proof.putLong("time", 19L);
        proof.putString("digest",
                io.github.billstark001.worldmirror.legacy.LegacyCaptureReceipt.payloadDigest(
                        io.github.billstark001.worldmirror.io.ChunkNbtFields.read(chunk)));
        var attachments = new CompoundTag();
        attachments.put(CaptureReceipt.ATTACHMENT, proof);
        chunk.put(MirrorFormat.ATTACHMENTS, attachments);
        assertEquals(19L, ChunkCaptureReceipt.readLegacy(chunk, SCOPE.node()).time());
        assertThrows(IllegalArgumentException.class, () -> ChunkCaptureReceipt.read(chunk, SCOPE));
        proof.putInt("schema", 99);
        assertThrows(IllegalArgumentException.class, () -> ChunkCaptureReceipt.read(chunk, SCOPE));
        assertNull(ChunkCaptureReceipt.readLegacy(chunk, SCOPE.node()));
        assertTrue(ChunkCaptureReceipt.isUnsettled(chunk, SCOPE, null));
    }

    private static CaptureReceipt capture(CompoundTag chunk) {
        return new CaptureReceipt(SCOPE, "world_mirror", 19L, null,
                new CaptureReceipt.Input(
                        "remote:receipt", "world_mirror", 19L, ChunkCaptureReceipt.inputDigest(chunk)),
                null);
    }

    private static CompoundTag chunk() {
        var chunk = new CompoundTag();
        chunk.putInt("xPos", -3);
        chunk.putInt("zPos", 7);
        chunk.putInt("marker", 1);
        chunk.put("sections", new ListTag());
        return chunk;
    }

    private static CompoundTag receipt(CompoundTag chunk) {
        return chunk.getCompoundOrEmpty(MirrorFormat.ATTACHMENTS)
                .getCompoundOrEmpty(CaptureReceipt.ATTACHMENT);
    }
}
