package io.github.billstark001.worldmirror.io;

import io.github.billstark001.worldmirror.download.ChunkDatabase;
import io.github.billstark001.worldmirror.download.WorldMetadata;
import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.format.ChunkIndexStore;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import io.github.billstark001.worldmirror.format.ChunkUpdate;
import io.github.billstark001.worldmirror.format.ChunkUpdatePolicy;
import io.github.billstark001.worldmirror.legacy.LegacyCaptureReceipt;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import java.io.IOException;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Reconciles already-saved receipt proofs before another capture can replace their terrain. */
final class TerrainIndexRecovery {
    private final ChunkDatabase database;
    private final WorldMetadata metadata;
    private final String dimension;
    private boolean changed;
    private long captureTime;

    TerrainIndexRecovery(ChunkDatabase database, WorldMetadata metadata, String dimension) {
        this.database = database;
        this.metadata = metadata;
        this.dimension = dimension;
    }

    boolean changed() {
        return changed;
    }
    long captureTime() {
        return captureTime;
    }

    ChunkRecord reconcile(ChunkPos pos, CompoundTag terrain, ChunkRecord previous)
            throws IOException, SQLException {
        if (metadata == null || terrain == null || !ChunkCaptureReceipt.hasReceipt(terrain))
            return previous;
        if (!TerrainChunkNbt.coordinatesMatch(terrain, pos))
            throw new IOException("Saved receipt lacks its terrain coordinates");
        if (ChunkCaptureReceipt.hasLegacyReceipt(terrain))
            return reconcileLegacy(pos, terrain, previous);
        var scope = ChunkCaptureReceipt.scope(metadata, dimension, pos);
        CaptureReceipt receipt;
        try {
            receipt = ChunkCaptureReceipt.read(terrain, scope);
        } catch (IllegalArgumentException unusableProof) {
            // Native resaves and copied mirrors can retain obsolete local attachments.
            // They cannot authorize recovery; fresh captures still use the configured conflict policy.
            return previous;
        }
        String digest = ChunkCaptureReceipt.payloadDigest(terrain);
        if (receipt.represents(previous, digest))
            return previous;
        // This migration does not introduce the future player-save recovery producer.
        if ("player".equals(receipt.source()))
            return previous;
        if (!mayPublish(receipt, previous))
            return previous;
        return publish(pos, previous, receipt.indexRecord(digest, null));
    }

    private boolean mayPublish(CaptureReceipt receipt, ChunkRecord previous) throws SQLException {
        if (receipt.approvedBefore() != null)
            return Objects.equals(previous, receipt.approvedBefore().previousIndex());
        if (previous == null || ChunkIndexStore.SEED_GENERATED.equals(previous.updateSource()))
            return true;
        if (previous.updateTime() == receipt.time() && previous.updateSource().equals(receipt.source())
                && previous.editRevision() == null && previous.payloadDigest() == null)
            return true;
        var update = new ChunkUpdate(dimension,
                new ChunkIndexStore.ChunkCoordinate(receipt.scope().x(), receipt.scope().z()), receipt.time(),
                receipt.source(), null, null);
        return ChunkUpdatePolicy.assess(update, previous, database.sourcePriorities(dimension)).reason()
                == ChunkUpdatePolicy.Reason.ELIGIBLE;
    }

    private ChunkRecord reconcileLegacy(ChunkPos pos, CompoundTag terrain, ChunkRecord previous)
            throws IOException, SQLException {
        LegacyCaptureReceipt.Receipt receipt;
        try {
            receipt = ChunkCaptureReceipt.readLegacy(terrain, metadata.nodeId);
        } catch (IllegalArgumentException unusableProof) {
            return previous;
        }
        if (receipt == null)
            return previous;
        if (previous != null && !ChunkIndexStore.SEED_GENERATED.equals(previous.updateSource()))
            return previous;
        return publish(pos, previous,
                new ChunkRecord(pos.getRegionX() * 32 + pos.getRegionLocalX(),
                        pos.getRegionZ() * 32 + pos.getRegionLocalZ(), receipt.time(), receipt.source(), null,
                        ChunkCaptureReceipt.payloadDigest(terrain), null, null, null, null, null));
    }

    private ChunkRecord publish(ChunkPos pos, ChunkRecord previous, ChunkRecord saved)
            throws IOException, SQLException {
        Map<ChunkPos, ChunkRecord> expected = new HashMap<>();
        if (previous != null)
            expected.put(pos, previous);
        if (!database.publishVerified(dimension, expected, Map.of(pos, saved)).isEmpty())
            throw new IOException("Saved capture index changed during recovery");
        changed = true;
        if ("world_mirror".equals(saved.updateSource()))
            captureTime = Math.max(captureTime, saved.updateTime());
        return saved;
    }
}
