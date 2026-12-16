package io.github.billstark001.worldmirror.download;

import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import io.github.billstark001.worldmirror.io.ChunkCaptureReceipt;
import io.github.billstark001.worldmirror.io.RegionWriteTransaction;
import io.github.billstark001.worldmirror.legacy.LegacySeedTerrainRepair;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;

/** Reseals changed capture payloads and stages their matching complete index records. */
final class SeedTerrainReceipts {
    private final WorldMetadata metadata;
    private final Path indexRoot;
    private final Map<ChunkPos, ChunkRecord> rows = new HashMap<>();
    private String rowDimension;
    private int rowRegionX;
    private int rowRegionZ;
    private final Map<String, Map<ChunkPos, ChunkRecord>> expected = new HashMap<>();
    private final Map<String, Map<ChunkPos, ChunkRecord>> saved = new HashMap<>();

    SeedTerrainReceipts(WorldMetadata metadata, Path indexRoot) {
        this.metadata = metadata;
        this.indexRoot = indexRoot;
    }

    CompoundTag transform(ResourceKey<Level> dimension, ChunkPos pos, CompoundTag chunk,
            RegionWriteTransaction.Transform transform) throws IOException {
        if (chunk == null)
            return transform.apply(pos, chunk);
        String dimensionId = dimension.identifier().toString();
        var row = row(dimensionId, pos);
        boolean hasReceipt = ChunkCaptureReceipt.hasReceipt(chunk);
        if (!hasReceipt && (row == null || row.payloadDigest() == null))
            return transform.apply(pos, chunk);
        String before = ChunkCaptureReceipt.payloadDigest(chunk);
        CaptureReceipt receipt = null;
        boolean legacy = false;
        if (hasReceipt) {
            var scope = ChunkCaptureReceipt.scope(metadata, dimensionId, pos);
            if (ChunkCaptureReceipt.isUnsettled(chunk, scope, row))
                throw new IOException("Capture proof must be committed before changing seed terrain: " + pos);
            legacy = ChunkCaptureReceipt.hasLegacyReceipt(chunk);
            receipt = legacy ? LegacySeedTerrainRepair.upgradeCaptureReceipt(chunk, scope)
                             : ChunkCaptureReceipt.read(chunk, scope);
        } else if (!before.equals(row.payloadDigest())) {
            throw new IOException("Indexed terrain proof differs before seed conversion: " + pos);
        }
        var replacement = transform.apply(pos, chunk);
        if (replacement == null)
            throw new IOException("Seed conversion cannot delete captured terrain: " + pos);
        if (before.equals(ChunkCaptureReceipt.payloadDigest(replacement)))
            return replacement;
        if (legacy) {
            replacement.putInt("xPos", receipt.scope().x());
            replacement.putInt("zPos", receipt.scope().z());
        }
        if (receipt != null) {
            // The seed operation authorizes this transform; the old overwrite approval does not.
            var resealed = new CaptureReceipt(receipt.scope(), receipt.source(), receipt.time(),
                    receipt.editRevision(), receipt.input(), null);
            ChunkCaptureReceipt.write(replacement, resealed);
        }
        String digest = ChunkCaptureReceipt.payloadDigest(replacement);
        var updated =
                new ChunkRecord(row.x(), row.z(), row.updateTime(), row.updateSource(), row.editRevision(),
                        digest, null, row.baseOrigin(), row.baseSource(), row.baseTime(), row.baseDigest());
        expected.computeIfAbsent(dimensionId, ignored -> new HashMap<>()).put(pos, row);
        saved.computeIfAbsent(dimensionId, ignored -> new HashMap<>()).put(pos, updated);
        return replacement;
    }

    private ChunkRecord row(String dimension, ChunkPos pos) throws IOException {
        int regionX = pos.getRegionX(), regionZ = pos.getRegionZ();
        if (!dimension.equals(rowDimension) || regionX != rowRegionX || regionZ != rowRegionZ) {
            rows.clear();
            if (indexRoot != null) {
                try {
                    for (var row : ChunkDatabase.queryRegionReadOnly(
                                 indexRoot, metadata.sourceId, dimension, regionX, regionZ))
                        rows.put(new ChunkPos(row.x(), row.z()), row);
                } catch (SQLException failure) {
                    throw new IOException("Cannot inspect capture index before seed conversion", failure);
                }
            }
            rowDimension = dimension;
            rowRegionX = regionX;
            rowRegionZ = regionZ;
        }
        return rows.get(pos);
    }

    /** The closed index joins the same FileTransaction as the verified region files. */
    boolean stageIndex(Path staged) throws IOException, SQLException {
        if (saved.isEmpty())
            return false;
        if (Files.notExists(staged.resolve(SeedIndexSnapshot.DATABASE))) {
            if (indexRoot == null || !ChunkDatabase.snapshot(indexRoot, staged))
                throw new IOException("Capture index disappeared before seed conversion");
            ChunkDatabase.upgradeExisting(staged);
        }
        try (var database = ChunkDatabase.open(staged, metadata.sourceId)) {
            for (var dimension : saved.entrySet()) {
                if (!database.publishVerified(dimension.getKey(), expected.get(dimension.getKey()),
                                     dimension.getValue())
                                .isEmpty())
                    throw new IOException("Capture index changed while staging seed conversion");
            }
        }
        return true;
    }
}
