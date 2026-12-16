package io.github.billstark001.worldmirror.conflict;

import io.github.billstark001.worldmirror.download.ChunkDatabase;
import io.github.billstark001.worldmirror.download.WorldMetadata;
import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import io.github.billstark001.worldmirror.io.ChunkCaptureReceipt;
import io.github.billstark001.worldmirror.io.McaWriteSupport;
import io.github.billstark001.worldmirror.io.MirrorTarget;
import io.github.billstark001.worldmirror.io.TerrainChunkNbt;
import io.github.billstark001.worldmirror.io.WorldSaveLayout;
import io.github.billstark001.worldmirror.legacy.LegacyBlockEntityRepair;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.io.IOException;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Applies the exact reviewed candidate and recovers only its persisted before/after states. */
final class ConflictPublication {
    private ConflictPublication() {}

    record Prepared(ConflictManager.Outcome outcome, CompoundTag physical, CaptureReceipt receipt,
            ChunkRecord expected, ChunkRecord next, boolean publish) {}

    private static Prepared decision(ConflictManager.Outcome outcome) {
        return new Prepared(outcome, null, null, null, null, false);
    }

    static CaptureReceipt.Scope scope(MirrorTarget mirror, ResourceKey<Level> dimension, ChunkPos pos) {
        return new CaptureReceipt.Scope(mirror.nodeId(), mirror.sourceId(), dimension.identifier().toString(),
                pos.getRegionX() * 32 + pos.getRegionLocalX(), pos.getRegionZ() * 32 + pos.getRegionLocalZ());
    }

    static CaptureReceipt readReceipt(CompoundTag raw, CaptureReceipt.Scope scope) throws IOException {
        TerrainChunkNbt.requireCoordinates(raw, new ChunkPos(scope.x(), scope.z()));
        if ((ChunkCaptureReceipt.hasReceipt(raw) || raw.contains("DataVersion"))
                && !TerrainChunkNbt.hasSupportedDataVersion(raw))
            throw new IOException("Pending terrain has an unsupported data version");
        if (!ChunkCaptureReceipt.hasReceipt(raw))
            return null;
        if (!ChunkCaptureReceipt.hasLegacyReceipt(raw))
            return ChunkCaptureReceipt.read(raw, scope);
        var legacy = ChunkCaptureReceipt.readLegacy(raw, scope.node());
        return new CaptureReceipt(scope, legacy.source(), legacy.time(), null, null, null);
    }

    static Prepared prepare(MirrorTarget mirror, ResourceKey<Level> dimension, ChunkPos pos,
            ConflictManager.ReviewedChunk reviewed, CompoundTag incoming, CompoundTag local, ChunkRecord row,
            boolean overwrite) throws IOException {
        var scope = scope(mirror, dimension, pos);
        if (local != null
                && local.getIntOr("DataVersion", 0)
                        > net.minecraft.SharedConstants.getCurrentVersion().dataVersion().version())
            throw new IOException("Local terrain belongs to a newer Minecraft version");
        var receipt = readReceipt(incoming, scope);
        if (!Objects.equals(reviewed.incomingDigest(), ChunkCaptureReceipt.payloadDigest(incoming))
                || !Objects.equals(reviewed.receipt(), receipt))
            return decision(ConflictManager.Outcome.CHANGED_SINCE_PREVIEW);
        if (receipt != null && receipt.approvedBefore() != null)
            throw new IOException("Pending input contains an installation approval");
        var sanitized = LegacyBlockEntityRepair.sanitizedSavedCapture(incoming, pos);
        // The batch already owns this detached payload. Only receipt replacement needs another copy.
        var plain = receipt == null ? sanitized : ChunkCaptureReceipt.withoutReceipt(sanitized);
        if (receipt != null)
            ChunkCaptureReceipt.write(plain, receipt);
        if (overwrite && installedMatches(local, plain, scope, receipt)) {
            var recovered = recover(pos, local, row, receipt, reviewed);
            if (recovered != null)
                return recovered;
        }
        String localDigest = local == null ? null : ChunkCaptureReceipt.payloadDigest(local);
        if (!Objects.equals(reviewed.previousIndex(), row)
                || !Objects.equals(reviewed.targetDigest(), localDigest))
            return decision(ConflictManager.Outcome.CHANGED_SINCE_PREVIEW);
        if (!overwrite)
            return decision(ConflictManager.Outcome.KEPT_LOCAL);
        if (receipt != null) {
            var approved = new CaptureReceipt(scope, receipt.source(), receipt.time(), receipt.editRevision(),
                    receipt.input(), new CaptureReceipt.Approval(row, localDigest));
            ChunkCaptureReceipt.write(plain, approved);
        }
        var next =
                receipt == null ? null : receipt.indexRecord(ChunkCaptureReceipt.payloadDigest(plain), null);
        return new Prepared(ConflictManager.Outcome.APPLIED, plain, receipt, row, next, true);
    }

    private static boolean installedMatches(
            CompoundTag local, CompoundTag plain, CaptureReceipt.Scope scope, CaptureReceipt receipt) {
        if (local == null)
            return false;
        if (receipt == null)
            return !ChunkCaptureReceipt.hasReceipt(local) && local.equals(plain);
        if (ChunkCaptureReceipt.hasLegacyReceipt(local))
            return false;
        try {
            return ChunkCaptureReceipt.sameAttachment(local, plain, scope);
        } catch (IllegalArgumentException differentProof) {
            return false;
        }
    }

    private static Prepared recover(ChunkPos pos, CompoundTag local, ChunkRecord row, CaptureReceipt pending,
            ConflictManager.ReviewedChunk reviewed) {
        if (pending == null) {
            if (!Objects.equals(row, reviewed.previousIndex()))
                return decision(ConflictManager.Outcome.CHANGED_SINCE_PREVIEW);
            return new Prepared(ConflictManager.Outcome.APPLIED, null, null, row, null, true);
        }
        var installed = ChunkCaptureReceipt.read(local, pending.scope());
        String actualProof = ChunkCaptureReceipt.payloadDigest(local);
        if (installed.represents(row, actualProof))
            return new Prepared(ConflictManager.Outcome.APPLIED, null, pending, row, row, true);
        if (installed.approvedBefore() == null)
            return null;
        if (!Objects.equals(row, installed.approvedBefore().previousIndex())) {
            // A fresh exact preview may grant new authority; the interrupted approval cannot.
            return Objects.equals(reviewed.previousIndex(), row)
                            && Objects.equals(reviewed.targetDigest(), actualProof)
                    ? null
                    : decision(ConflictManager.Outcome.CHANGED_SINCE_PREVIEW);
        }
        return new Prepared(ConflictManager.Outcome.APPLIED, null, pending, row,
                installed.indexRecord(actualProof, null), true);
    }

    static Map<ChunkPos, ConflictManager.Outcome> publish(MirrorTarget mirror,
            ConflictManager.ConflictRegion region, Map<ChunkPos, Prepared> prepared, ChunkDatabase db)
            throws IOException, SQLException {
        Map<ChunkPos, CompoundTag> physical = new HashMap<>();
        prepared.forEach((pos, action) -> {
            if (action.physical() != null)
                physical.put(pos, action.physical());
        });
        var file = WorldSaveLayout.regionDirectory(mirror.folder(), region.dimension())
                           .resolve(region.file().getFileName());
        McaWriteSupport.writeChunks(file, region.dimension(), physical);
        long completedAt = System.currentTimeMillis();
        Map<ChunkPos, ChunkRecord> expected = new HashMap<>();
        Map<ChunkPos, ChunkRecord> saved = new HashMap<>();
        Map<ChunkPos, ConflictManager.Outcome> results = new HashMap<>();
        prepared.forEach((pos, action) -> {
            results.put(pos, action.outcome());
            if (!action.publish())
                return;
            if (action.expected() != null)
                expected.put(pos, action.expected());
            saved.put(pos,
                    action.physical() != null && action.next() != null
                            ? completion(action.next(), completedAt)
                            : action.next());
        });
        if (!saved.isEmpty()) {
            var failed = db.publishVerified(region.dimension().identifier().toString(), expected, saved);
            failed.forEach(pos -> results.put(pos, ConflictManager.Outcome.CHANGED_SINCE_PREVIEW));
        }
        CaptureReceipt latest = null;
        for (var entry : prepared.entrySet()) {
            var receipt = entry.getValue().receipt();
            if (results.get(entry.getKey()) == ConflictManager.Outcome.APPLIED && receipt != null
                    && "world_mirror".equals(receipt.source())
                    && (latest == null || receipt.time() > latest.time()))
                latest = receipt;
        }
        syncTime(mirror, latest);
        return results;
    }

    private static ChunkRecord completion(ChunkRecord row, long completedAt) {
        return new ChunkRecord(row.x(), row.z(), row.updateTime(), row.updateSource(), row.editRevision(),
                row.payloadDigest(), completedAt, row.baseOrigin(), row.baseSource(), row.baseTime(),
                row.baseDigest());
    }

    private static void syncTime(MirrorTarget mirror, CaptureReceipt receipt) throws IOException {
        if (receipt == null || !"world_mirror".equals(receipt.source()))
            return;
        var metadata =
                WorldMetadata.loadIfPresent(mirror.folder())
                        .filter(mirror::matches)
                        .orElseThrow(
                                () -> new IOException("Mirror metadata changed during conflict publication"));
        if (receipt.time() > metadata.lastSyncTime
                && !metadata.markSyncComplete(mirror.folder(), receipt.time()))
            throw new IOException("Cannot record the installed conflict capture time");
    }
}
