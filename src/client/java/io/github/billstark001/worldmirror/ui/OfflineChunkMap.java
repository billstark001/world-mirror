package io.github.billstark001.worldmirror.ui;

import io.github.billstark001.worldmirror.conflict.ConflictManager;
import io.github.billstark001.worldmirror.io.MirrorTarget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Reads a saved map and presents its dimension choices without joining the upstream world. */
public final class OfflineChunkMap {
    record SavedMap(MirrorTarget target, Map<ResourceKey<Level>, ChunkPos> focus) {}

    private OfflineChunkMap() {}

    static SavedMap read(String nodeId, Path folder) throws IOException {
        var target = MirrorTarget.at(folder)
                             .filter(value -> value.nodeId().equals(nodeId))
                             .orElseThrow(() -> new IOException("Saved mirror identity changed"));
        var focus = new LinkedHashMap<ResourceKey<Level>, ChunkPos>();
        var dimensions = ConflictManager.listDimensions(folder)
                                 .stream()
                                 .sorted(Comparator.comparing(key -> key.identifier().toString()))
                                 .toList();
        for (var dimension : dimensions) {
            var first = ConflictManager.listConflicts(folder, dimension)
                                .stream()
                                .min(Comparator.comparingInt((ChunkPos pos) -> pos.getMinBlockX() >> 4)
                                                .thenComparingInt(pos -> pos.getMinBlockZ() >> 4));
            first.ifPresent(pos -> focus.put(dimension, pos));
        }
        if (!target.matchesSavedIdentity())
            throw new IOException("Saved mirror identity changed while opening its map");
        return new SavedMap(target, Map.copyOf(focus));
    }

    public static void chooseDimension(Screen parent, List<ResourceKey<Level>> dimensions,
            ResourceKey<Level> selected, Consumer<ResourceKey<Level>> chosen) {
        var choices = dimensions.stream()
                              .map(key
                                      -> WorldSelectionScreen.Choice.action(
                                              key.identifier().toString(), dimensionName(key)))
                              .toList();
        StatusScreenApi.showScreen(new WorldSelectionScreen(parent,
                Component.translatable("screen.worldmirror.chunkmap.chooseDimension"), choices,
                selected.identifier().toString(), Component.translatable("gui.done"), choice -> {
                    dimensions.stream()
                            .filter(key -> key.identifier().toString().equals(choice.id()))
                            .findFirst()
                            .ifPresent(chosen);
                    return null;
                }));
    }

    public static Component dimensionName(ResourceKey<Level> dimension) {
        if (dimension.equals(Level.OVERWORLD))
            return Component.translatable("screen.worldmirror.chunkmap.dimension.overworld");
        if (dimension.equals(Level.NETHER))
            return Component.translatable("screen.worldmirror.chunkmap.dimension.nether");
        if (dimension.equals(Level.END))
            return Component.translatable("screen.worldmirror.chunkmap.dimension.end");
        return Component.literal(dimension.identifier().toString());
    }
}
