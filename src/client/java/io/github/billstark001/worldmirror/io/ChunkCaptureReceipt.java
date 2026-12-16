package io.github.billstark001.worldmirror.io;

import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.download.WorldMetadata;
import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.format.ChunkDigests;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import io.github.billstark001.worldmirror.format.SeedTerrainDigest;
import io.github.billstark001.worldmirror.legacy.LegacyCaptureReceipt;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;

import java.util.Objects;

/** Native NBT adapter for scoped receipts; released receipt decoding remains in the legacy package. */
public final class ChunkCaptureReceipt {
    private ChunkCaptureReceipt() {}

    public static CaptureReceipt.Scope scope(WorldMetadata metadata, String dimension, ChunkPos pos) {
        return new CaptureReceipt.Scope(metadata.nodeId, metadata.sourceId, dimension,
                pos.getRegionX() * 32 + pos.getRegionLocalX(), pos.getRegionZ() * 32 + pos.getRegionLocalZ());
    }

    /** Seals the final native payload without sharing a mutable receipt with its producer. */
    public static void write(CompoundTag chunk, CaptureReceipt receipt) {
        var sealed = ChunkNbtFields.write(CaptureReceipt.write(ChunkNbtFields.read(chunk), receipt));
        chunk.put(MirrorFormat.ATTACHMENTS, sealed.getCompoundOrEmpty(MirrorFormat.ATTACHMENTS));
    }

    public static CaptureReceipt read(CompoundTag chunk, CaptureReceipt.Scope scope) {
        return CaptureReceipt.read(ChunkNbtFields.read(chunk), scope);
    }

    public static LegacyCaptureReceipt.Receipt readLegacy(CompoundTag chunk, String node) {
        return LegacyCaptureReceipt.read(ChunkNbtFields.read(chunk), node);
    }

    public static boolean hasReceipt(CompoundTag chunk) {
        return chunk.getCompoundOrEmpty(MirrorFormat.ATTACHMENTS).contains(CaptureReceipt.ATTACHMENT);
    }

    public static boolean hasLegacyReceipt(CompoundTag chunk) {
        var receipt = chunk.getCompoundOrEmpty(MirrorFormat.ATTACHMENTS)
                              .getCompound(CaptureReceipt.ATTACHMENT)
                              .orElse(null);
        return receipt != null && !receipt.contains("schema");
    }

    public static String payloadDigest(CompoundTag chunk) {
        return ChunkDigests.payloadDigest(ChunkNbtFields.read(chunk));
    }

    public static String inputDigest(CompoundTag chunk) {
        return ChunkDigests.inputDigest(ChunkNbtFields.read(chunk));
    }

    /** A detached comparison view; callers cannot mutate the source chunk through this result. */
    public static CompoundTag withoutReceipt(CompoundTag chunk) {
        var result = chunk.copy();
        var attachments = result.getCompoundOrEmpty(MirrorFormat.ATTACHMENTS);
        attachments.remove(CaptureReceipt.ATTACHMENT);
        if (attachments.isEmpty())
            result.remove(MirrorFormat.ATTACHMENTS);
        return result;
    }

    /** Validate both originals before comparing the one permitted installation-only receipt difference. */
    public static boolean sameAttachment(
            CompoundTag saved, CompoundTag candidate, CaptureReceipt.Scope scope) {
        var installed = read(saved, scope);
        var pending = read(candidate, scope);
        if (installed == null || pending == null || pending.approvedBefore() != null)
            return false;
        var normalized = saved.copy();
        normalized.getCompoundOrEmpty(MirrorFormat.ATTACHMENTS)
                .getCompoundOrEmpty(CaptureReceipt.ATTACHMENT)
                .remove("approved_before");
        return payloadDigest(normalized).equals(payloadDigest(candidate));
    }

    /** Unrecognized proof must also protect a payload from destructive cleanup. */
    public static boolean isUnsettled(CompoundTag chunk, CaptureReceipt.Scope scope, ChunkRecord row) {
        if (!hasReceipt(chunk))
            return false;
        try {
            if (hasLegacyReceipt(chunk)) {
                var legacy = readLegacy(chunk, scope.node());
                return legacy == null || row == null || row.updateTime() != legacy.time()
                        || !row.updateSource().equals(legacy.source());
            }
            var receipt = read(chunk, scope);
            if (receipt == null || row == null)
                return true;
            return !receipt.represents(row, payloadDigest(chunk));
        } catch (IllegalArgumentException invalid) {
            return true;
        }
    }
}
