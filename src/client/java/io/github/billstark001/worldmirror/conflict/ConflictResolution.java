package io.github.billstark001.worldmirror.conflict;

import io.github.billstark001.worldmirror.download.ChunkDatabase;
import io.github.billstark001.worldmirror.format.CaptureReceipt;
import io.github.billstark001.worldmirror.io.AnvilReader;
import io.github.billstark001.worldmirror.io.ChunkCaptureReceipt;
import io.github.billstark001.worldmirror.io.MirrorTarget;
import io.github.billstark001.worldmirror.io.WorldSaveLayout;
import io.github.billstark001.worldmirror.io.WorldWriteLock;
import io.github.billstark001.worldmirror.util.WMLogger;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Holds no NBT in the review model; media is loaded in bounded batches under the save lease. */
final class ConflictResolution {
    private ConflictResolution() {}

    static Map<ChunkPos, ConflictManager.ReviewedChunk> preview(
            MirrorTarget target, ResourceKey<Level> dimension, Set<ChunkPos> selected) throws IOException {
        Map<ChunkPos, ConflictManager.ReviewedChunk> result = new HashMap<>();
        try (var lease = WorldWriteLock.acquire(target.folder())) {
            target.requireCurrent();
            try (var db = ChunkDatabase.open(target.folder(), target.sourceId())) {
                for (var region : group(target, dimension, selected).entrySet())
                    previewRegion(target, region.getKey(), region.getValue(), db, result);
            } catch (SQLException failure) {
                throw new IOException("Cannot read the conflict review index", failure);
            }
        }
        return Map.copyOf(result);
    }

    private static void previewRegion(MirrorTarget target, ConflictManager.ConflictRegion region,
            Set<ChunkPos> selected, ChunkDatabase db, Map<ChunkPos, ConflictManager.ReviewedChunk> result)
            throws IOException, SQLException {
        var pending = new HashSet<>(selected);
        while (!pending.isEmpty()) {
            var batch = ConflictManager.readSnapshot(region, pending);
            if (batch.isEmpty()) {
                return;
            }
            try (var local = AnvilReader.open(localFile(target, region), region.x(), region.z())) {
                for (var entry : batch.entrySet()) {
                    var pos = entry.getKey();
                    var saved = local.read(pos);
                    CaptureReceipt receipt = null;
                    try {
                        receipt = ConflictPublication.readReceipt(
                                entry.getValue(), ConflictPublication.scope(target, region.dimension(), pos));
                    } catch (IOException | IllegalArgumentException invalid) {
                        WMLogger.warnRateLimited("conflict-preview:" + region.file(), 30_000L,
                                "Invalid candidate retained for retry chunk=" + pos, invalid);
                    }
                    result.put(pos,
                            new ConflictManager.ReviewedChunk(
                                    db.queryChunk(region.dimension().identifier().toString(), pos),
                                    saved == null ? null : ChunkCaptureReceipt.payloadDigest(saved),
                                    ChunkCaptureReceipt.payloadDigest(entry.getValue()), receipt));
                }
            }
            pending.removeAll(batch.keySet());
        }
    }

    static Map<ChunkPos, ConflictManager.Outcome> resolve(MirrorTarget target, ResourceKey<Level> dimension,
            Map<ChunkPos, ConflictManager.ReviewedChunk> reviewed, boolean overwrite) {
        Map<ChunkPos, ConflictManager.Outcome> result = new HashMap<>();
        reviewed.keySet().forEach(pos -> result.put(pos, ConflictManager.Outcome.RETRY));
        for (var selected : group(target, dimension, reviewed.keySet()).entrySet()) {
            var region = selected.getKey();
            synchronized (ConflictManager.resolutionLock(region)) {
                try (var lease = WorldWriteLock.acquire(target.folder())) {
                    target.requireCurrent();
                    try (var db = ChunkDatabase.open(target.folder(), target.sourceId())) {
                        resolveRegion(target, region, selected.getValue(), reviewed, overwrite, db, result);
                    }
                } catch (Exception failure) {
                    WMLogger.warn("Conflict decisions retained for retry file=" + region.file(), failure);
                }
            }
        }
        ConflictManager.deleteEmptyDirectories(target.folder().resolve(ConflictManager.CONFLICT_ROOT));
        return Map.copyOf(result);
    }

    private static void resolveRegion(MirrorTarget target, ConflictManager.ConflictRegion region,
            Set<ChunkPos> selected, Map<ChunkPos, ConflictManager.ReviewedChunk> reviewed, boolean overwrite,
            ChunkDatabase db, Map<ChunkPos, ConflictManager.Outcome> results) throws IOException {
        var pending = new HashSet<>(selected);
        while (!pending.isEmpty()) {
            var batch = ConflictManager.readSnapshot(region, pending);
            if (batch.isEmpty()) {
                pending.forEach(pos -> results.put(pos, ConflictManager.Outcome.CHANGED_SINCE_PREVIEW));
                return;
            }
            Map<ChunkPos, ConflictPublication.Prepared> prepared = new HashMap<>();
            try (var local = AnvilReader.open(localFile(target, region), region.x(), region.z())) {
                for (var entry : batch.entrySet()) {
                    var pos = entry.getKey();
                    try {
                        var row = db.queryChunk(region.dimension().identifier().toString(), pos);
                        prepared.put(pos,
                                ConflictPublication.prepare(target, region.dimension(), pos,
                                        reviewed.get(pos), entry.getValue(), local.read(pos), row,
                                        overwrite));
                    } catch (Exception failure) {
                        WMLogger.warnRateLimited("conflict-decision:" + region.file(), 30_000L,
                                "Conflict decision retained chunk=" + pos, failure);
                    }
                }
            }
            try {
                results.putAll(ConflictPublication.publish(target, region, prepared, db));
            } catch (java.sql.SQLException failure) {
                throw new IOException("Conflict index publication failed", failure);
            }
            Set<ChunkPos> retired = new HashSet<>();
            prepared.keySet().forEach(pos -> {
                if (results.get(pos) == ConflictManager.Outcome.APPLIED
                        || results.get(pos) == ConflictManager.Outcome.KEPT_LOCAL)
                    retired.add(pos);
            });
            try {
                ConflictManager.removeEntries(region, retired, batch);
            } catch (IOException failure) {
                retired.forEach(pos -> results.put(pos, ConflictManager.Outcome.RETRY));
                throw failure;
            }
            pending.removeAll(batch.keySet());
        }
    }

    private static Path localFile(MirrorTarget target, ConflictManager.ConflictRegion region) {
        return WorldSaveLayout.regionDirectory(target.folder(), region.dimension())
                .resolve(region.file().getFileName());
    }

    private static Map<ConflictManager.ConflictRegion, Set<ChunkPos>> group(
            MirrorTarget target, ResourceKey<Level> dimension, Set<ChunkPos> selected) {
        Map<ConflictManager.ConflictRegion, Set<ChunkPos>> result = new HashMap<>();
        for (var pos : selected)
            result.computeIfAbsent(ConflictManager.regionFor(target.folder(), pos, dimension),
                          ignored -> new HashSet<>())
                    .add(pos);
        return result;
    }
}
