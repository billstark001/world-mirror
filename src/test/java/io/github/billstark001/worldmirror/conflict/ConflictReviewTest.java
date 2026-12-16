package io.github.billstark001.worldmirror.conflict;

import io.github.billstark001.worldmirror.download.ChunkDatabase;
import io.github.billstark001.worldmirror.download.ChunkIndexFixtures;
import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import io.github.billstark001.worldmirror.io.ChunkCaptureReceipt;
import io.github.billstark001.worldmirror.io.McaWriteSupport;
import io.github.billstark001.worldmirror.io.WorldSaveLayout;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ConflictReviewTest extends ConflictTestFixture {
    private static final ChunkPos POS = new ChunkPos(0, 0);
    private static final String DIMENSION = "minecraft:overworld";

    @Test
    void aLocalEditAfterPreviewCannotBeOverwrittenOrDiscarded(@TempDir Path world) throws Exception {
        prepare(world);
        var reviewed = ConflictManager.preview(target(world), Level.OVERWORLD, Set.of(POS));
        McaWriteSupport.writeChunks(region(world), Level.OVERWORLD, Map.of(POS, chunk(POS, 3)));
        for (boolean overwrite : new boolean[] {true, false}) {
            assertEquals(ConflictManager.Outcome.CHANGED_SINCE_PREVIEW,
                    ConflictManager.resolve(target(world), Level.OVERWORLD, reviewed, overwrite).get(POS));
            assertTrue(ConflictManager.hasConflict(world, POS, Level.OVERWORLD));
            assertEquals(3, readWorldChunk(world, POS).getIntOr("marker", -1));
        }
    }

    @Test
    void aChangedIndexOrIncomingVersionRequiresAnotherPreview(@TempDir Path world) throws Exception {
        prepare(world);
        var reviewed = ConflictManager.preview(target(world), Level.OVERWORLD, Set.of(POS));
        try (var db = ChunkDatabase.open(world, target(world).sourceId())) {
            writePlayer(db, world, 11L);
        }
        assertEquals(ConflictManager.Outcome.CHANGED_SINCE_PREVIEW,
                ConflictManager.resolve(target(world), Level.OVERWORLD, reviewed, true).get(POS));
        var nextReview = ConflictManager.preview(target(world), Level.OVERWORLD, Set.of(POS));
        assertTrue(ConflictManager.saveConflicts(world, Level.OVERWORLD,
                Map.of(POS, receiptedChunk(target(world), POS, 4, 200L)), target(world).nodeId()));
        assertEquals(ConflictManager.Outcome.CHANGED_SINCE_PREVIEW,
                ConflictManager.resolve(target(world), Level.OVERWORLD, nextReview, false).get(POS));
        assertTrue(ConflictManager.hasConflict(world, POS, Level.OVERWORLD));
    }

    @Test
    void exactApprovalReplacesHigherPriorityTerrainAndPublishesItsRealSource(@TempDir Path world)
            throws Exception {
        prepare(world);
        var reviewed = ConflictManager.preview(target(world), Level.OVERWORLD, Set.of(POS));
        assertEquals("player", reviewed.get(POS).previousIndex().updateSource());
        assertEquals(ConflictManager.Outcome.APPLIED,
                ConflictManager.resolve(target(world), Level.OVERWORLD, reviewed, true).get(POS));
        assertEquals(2, readWorldChunk(world, POS).getIntOr("marker", -1));
        try (var db = ChunkDatabase.open(world, target(world).sourceId())) {
            var row = db.queryChunk(DIMENSION, POS);
            assertEquals("world_mirror", row.updateSource());
            assertEquals(100L, row.updateTime());
            assertNotNull(row.payloadDigest());
            assertNotNull(row.completedAt());
            assertEquals("remote:conflict-test", row.baseOrigin());
        }
        assertFalse(ConflictManager.hasConflict(world, POS, Level.OVERWORLD));
    }

    @Test
    void keepLocalRemovesOnlyTheReviewedCandidateAndDoesNotCreateAStandingRejection(@TempDir Path world)
            throws Exception {
        prepare(world);
        var review = ConflictManager.preview(target(world), Level.OVERWORLD, Set.of(POS));
        assertEquals(ConflictManager.Outcome.KEPT_LOCAL,
                ConflictManager.resolve(target(world), Level.OVERWORLD, review, false).get(POS));
        assertEquals(1, readWorldChunk(world, POS).getIntOr("marker", -1));
        try (var db = ChunkDatabase.open(world, target(world).sourceId())) {
            assertEquals(review.get(POS).previousIndex(), db.queryChunk(DIMENSION, POS));
        }
        assertTrue(ConflictManager.saveConflicts(world, Level.OVERWORLD,
                Map.of(POS, receiptedChunk(target(world), POS, 2, 100L)), target(world).nodeId()));
        assertTrue(ConflictManager.hasConflict(world, POS, Level.OVERWORLD));
    }

    @Test
    void interruptedIndexPublicationRecoversWithoutRewritingTerrainOrInventingACompletionTime(
            @TempDir Path world) throws Exception {
        prepare(world);
        var before = ConflictManager.preview(target(world), Level.OVERWORLD, Set.of(POS)).get(POS);
        installOnly(world, before);
        byte[] unchanged = Files.readAllBytes(region(world));
        var reopened = ConflictManager.preview(target(world), Level.OVERWORLD, Set.of(POS));
        assertEquals(ConflictManager.Outcome.APPLIED,
                ConflictManager.resolve(target(world), Level.OVERWORLD, reopened, true).get(POS));
        assertArrayEquals(unchanged, Files.readAllBytes(region(world)));
        try (var db = ChunkDatabase.open(world, target(world).sourceId())) {
            var row = db.queryChunk(DIMENSION, POS);
            assertEquals("world_mirror", row.updateSource());
            assertNull(row.completedAt());
        }
        assertFalse(ConflictManager.hasConflict(world, POS, Level.OVERWORLD));
    }

    @Test
    void aThirdIndexStateRequiresFreshExplicitApproval(@TempDir Path world) throws Exception {
        prepare(world);
        var oldReview = ConflictManager.preview(target(world), Level.OVERWORLD, Set.of(POS));
        installOnly(world, oldReview.get(POS));
        ChunkRecord third;
        try (var db = ChunkDatabase.open(world, target(world).sourceId())) {
            writePlayer(db, world, 999L);
            third = db.queryChunk(DIMENSION, POS);
        }
        byte[] terrain = Files.readAllBytes(region(world));
        assertEquals(ConflictManager.Outcome.CHANGED_SINCE_PREVIEW,
                ConflictManager.resolve(target(world), Level.OVERWORLD, oldReview, true).get(POS));
        assertArrayEquals(terrain, Files.readAllBytes(region(world)));
        assertTrue(ConflictManager.hasConflict(world, POS, Level.OVERWORLD));

        var freshReview = ConflictManager.preview(target(world), Level.OVERWORLD, Set.of(POS));
        assertEquals(ConflictManager.Outcome.APPLIED,
                ConflictManager.resolve(target(world), Level.OVERWORLD, freshReview, true).get(POS));
        var installed = readWorldChunk(world, POS);
        var approved = ChunkCaptureReceipt.read(installed, scope(world)).approvedBefore();
        assertEquals(third, approved.previousIndex());
        assertEquals(freshReview.get(POS).targetDigest(), approved.localDigest());
        try (var db = ChunkDatabase.open(world, target(world).sourceId())) {
            assertEquals("world_mirror", db.queryChunk(DIMENSION, POS).updateSource());
            assertNotNull(db.queryChunk(DIMENSION, POS).completedAt());
        }
        assertFalse(ConflictManager.hasConflict(world, POS, Level.OVERWORLD));
    }

    @Test
    void aCommittedIndexAllowsOnlyCandidateCleanupAndPreservesKnownCompletion(@TempDir Path world)
            throws Exception {
        prepare(world);
        var before = ConflictManager.preview(target(world), Level.OVERWORLD, Set.of(POS)).get(POS);
        var installed = installOnly(world, before);
        var receipt = ChunkCaptureReceipt.read(installed, scope(world));
        try (var db = ChunkDatabase.open(world, target(world).sourceId())) {
            assertTrue(
                    db.publishVerified(DIMENSION, Map.of(POS, before.previousIndex()),
                              Map.of(POS,
                                      receipt.indexRecord(ChunkCaptureReceipt.payloadDigest(installed), 44L)))
                            .isEmpty());
        }
        byte[] bytes = Files.readAllBytes(region(world));
        assertTrue(resolveSingle(target(world), POS, Level.OVERWORLD, true));
        assertArrayEquals(bytes, Files.readAllBytes(region(world)));
        try (var db = ChunkDatabase.open(world, target(world).sourceId())) {
            assertEquals(44L, db.queryChunk(DIMENSION, POS).completedAt());
        }
    }

    @Test
    void anEquivalentObservationAdvancesTheIndexWithoutBlockingCandidateCleanup(@TempDir Path world)
            throws Exception {
        prepare(world);
        var before = ConflictManager.preview(target(world), Level.OVERWORLD, Set.of(POS)).get(POS);
        var installed = installOnly(world, before);
        var receipt = ChunkCaptureReceipt.read(installed, scope(world));
        String proof = ChunkCaptureReceipt.payloadDigest(installed);
        var advanced =
                new ChunkRecord(0, 0, 200L, "world_mirror", null, proof, 44L, "remote:advanced-observation",
                        "world_mirror", 200L, ChunkCaptureReceipt.inputDigest(installed));
        assertTrue(receipt.represents(advanced, proof));
        try (var db = ChunkDatabase.open(world, target(world).sourceId())) {
            assertTrue(
                    db.publishVerified(DIMENSION, Map.of(POS, before.previousIndex()), Map.of(POS, advanced))
                            .isEmpty());
        }
        byte[] bytes = Files.readAllBytes(region(world));
        assertTrue(resolveSingle(target(world), POS, Level.OVERWORLD, true));
        assertArrayEquals(bytes, Files.readAllBytes(region(world)));
        try (var db = ChunkDatabase.open(world, target(world).sourceId())) {
            assertEquals(advanced, db.queryChunk(DIMENSION, POS));
        }
        assertFalse(ConflictManager.hasConflict(world, POS, Level.OVERWORLD));
    }

    @Test
    void receiptlessLegacyApprovalClearsTheOldProvenanceAfterNativeVerification(@TempDir Path world)
            throws Exception {
        seedMetadata(world);
        McaWriteSupport.writeChunks(region(world), Level.OVERWORLD, Map.of(POS, chunk(POS, 1)));
        try (var db = ChunkDatabase.open(world, target(world).sourceId())) {
            writePlayer(db, world, 10L);
        }
        assertTrue(savePending(world, POS, chunk(POS, 2), Level.OVERWORLD));
        assertTrue(resolveSingle(target(world), POS, Level.OVERWORLD, true));
        assertEquals(2, readWorldChunk(world, POS).getIntOr("marker", -1));
        assertFalse(ChunkCaptureReceipt.hasReceipt(readWorldChunk(world, POS)));
        try (var db = ChunkDatabase.open(world, target(world).sourceId())) {
            assertNull(db.queryChunk(DIMENSION, POS));
        }
    }

    private static void prepare(Path world) throws Exception {
        seedMetadata(world);
        McaWriteSupport.writeChunks(region(world), Level.OVERWORLD, Map.of(POS, chunk(POS, 1)));
        try (var db = ChunkDatabase.open(world, target(world).sourceId())) {
            writePlayer(db, world, 10L);
        }
        assertTrue(ConflictManager.saveConflicts(world, Level.OVERWORLD,
                Map.of(POS, receiptedChunk(target(world), POS, 2, 100L)), target(world).nodeId()));
    }

    private static CompoundTag installOnly(Path world, ConflictManager.ReviewedChunk before)
            throws Exception {
        var incoming = receiptedChunk(target(world), POS, 2, 100L);
        var receipt = ChunkCaptureReceipt.read(incoming, scope(world));
        var applied = new CaptureReceipt(receipt.scope(), receipt.source(), receipt.time(), null,
                receipt.input(), new CaptureReceipt.Approval(before.previousIndex(), before.targetDigest()));
        ChunkCaptureReceipt.write(incoming, applied);
        McaWriteSupport.writeChunks(region(world), Level.OVERWORLD, Map.of(POS, incoming));
        return incoming;
    }

    private static void writePlayer(ChunkDatabase db, Path world, long time) throws Exception {
        var previous = db.queryChunk(DIMENSION, POS);
        var row = new ChunkRecord(0, 0, time, "player", java.util.UUID.randomUUID().toString(),
                ChunkCaptureReceipt.payloadDigest(readWorldChunk(world, POS)), null, null, null, null, null);
        assertTrue(db.publishVerified(
                             DIMENSION, previous == null ? Map.of() : Map.of(POS, previous), Map.of(POS, row))
                        .isEmpty());
    }

    private static CaptureReceipt.Scope scope(Path world) {
        var mirror = target(world);
        return new CaptureReceipt.Scope(mirror.nodeId(), mirror.sourceId(), DIMENSION, 0, 0);
    }

    private static Path region(Path world) {
        return WorldSaveLayout.regionDirectory(world, Level.OVERWORLD).resolve("r.0.0.mca");
    }
}
