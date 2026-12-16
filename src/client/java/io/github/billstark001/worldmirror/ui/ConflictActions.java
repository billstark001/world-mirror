package io.github.billstark001.worldmirror.ui;

import io.github.billstark001.worldmirror.conflict.ConflictManager;
import io.github.billstark001.worldmirror.download.OperationFailures;
import io.github.billstark001.worldmirror.download.MirrorWorldContext;
import io.github.billstark001.worldmirror.download.WorldGraphService;
import io.github.billstark001.worldmirror.io.MirrorTarget;
import io.github.billstark001.worldmirror.ui.map.ChunkStatusCache;
import io.github.billstark001.worldmirror.util.OfflineTasks;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import java.io.IOException;
import java.util.Objects;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** One background boundary for both map-cell and bulk conflict decisions. */
public final class ConflictActions {
    public enum Availability {
        READY,
        NO_TARGET,
        OPEN_WORLD,
        ROUTING_UNAVAILABLE,
        AMBIGUOUS_TARGET,
        TARGET_MOVED;

        public Component reason() {
            return this == READY ? Component.empty()
                                 : Component.translatable("screen.worldmirror.chunkmap.unavailable."
                                           + name().toLowerCase(java.util.Locale.ROOT));
        }
    }

    private ConflictActions() {}

    public static Availability availability(MirrorTarget target) {
        if (target == null)
            return Availability.NO_TARGET;
        var opened = MirrorWorldContext.current();
        if (Objects.equals(target.folder(), opened.worldFolder()))
            return Availability.OPEN_WORLD;
        var graph = WorldGraphService.instance();
        var view = graph.graph();
        var node = view.nodes().get(target.nodeId());
        if (!graph.available() || node == null || node.location() == null)
            return Availability.ROUTING_UNAVAILABLE;
        if (!view.isUnambiguous(target.nodeId()))
            return Availability.AMBIGUOUS_TARGET;
        return graph.worlds().path(node.location()).equals(target.folder()) ? Availability.READY
                                                                            : Availability.TARGET_MOVED;
    }

    public static void preview(MirrorTarget target, ResourceKey<Level> dimension, Set<ChunkPos> chunks,
            Consumer<Map<ChunkPos, ConflictManager.ReviewedChunk>> completed) {
        prepare(target, () -> ConflictManager.preview(target, dimension, chunks), Map.of(), completed);
    }

    public static void previewAll(MirrorTarget target,
            Consumer<Map<ResourceKey<Level>, Map<ChunkPos, ConflictManager.ReviewedChunk>>> completed) {
        prepare(target, () -> ConflictManager.previewAll(target), Map.of(), completed);
    }

    public static void resolve(MirrorTarget target, ResourceKey<Level> dimension,
            Map<ChunkPos, ConflictManager.ReviewedChunk> reviewed, boolean overwrite, Runnable completed) {
        resolveAll(target, Map.of(dimension, reviewed), overwrite, completed);
    }

    public static void resolveAll(MirrorTarget target,
            Map<ResourceKey<Level>, Map<ChunkPos, ConflictManager.ReviewedChunk>> reviewed, boolean overwrite,
            Runnable completed) {
        submit(target, () -> {
            boolean success = true;
            for (var dimension : reviewed.entrySet()) {
                var results =
                        ConflictManager.resolve(target, dimension.getKey(), dimension.getValue(), overwrite);
                success &= results.values().stream().allMatch(result
                        -> result == ConflictManager.Outcome.APPLIED
                                || result == ConflictManager.Outcome.KEPT_LOCAL);
            }
            return success;
        }, completed);
    }

    private static <T> void prepare(
            MirrorTarget target, OfflineTasks.Work<T> work, T failed, Consumer<T> completed) {
        OfflineTasks.start("WM-PreviewConflicts",
                ()
                        -> {
                    var availability = availability(target);
                    if (availability != Availability.READY)
                        throw new IOException(availability.reason().getString());
                    return work.run();
                },
                failure
                -> {
                    OperationFailures.report(
                            target.nodeId(), "conflict_resolution", target.folder(), failure);
                    return failed;
                },
                Minecraft.getInstance()::execute, completed, () -> {});
    }

    private static void submit(MirrorTarget target, OfflineTasks.Work<Boolean> work, Runnable completed) {
        OfflineTasks.start("WM-ResolveConflicts",
                ()
                        -> {
                    var availability = availability(target);
                    if (availability != Availability.READY)
                        throw new IOException(availability.reason().getString());
                    boolean success = work.run();
                    if (!success)
                        throw new IOException("Some conflict decisions failed; pending entries retained");
                    OperationFailures.recovered(target.nodeId(), "conflict_resolution");
                    return true;
                },
                failure
                -> {
                    OperationFailures.report(
                            target.nodeId(), "conflict_resolution", target.folder(), failure);
                    return false;
                },
                Minecraft.getInstance()::execute,
                result
                -> {
                    ChunkStatusCache.invalidateSaved(target.folder(), target.nodeId(), target.sourceId());
                    completed.run();
                },
                () -> {});
    }
}
