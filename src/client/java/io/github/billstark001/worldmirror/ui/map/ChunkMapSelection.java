package io.github.billstark001.worldmirror.ui.map;

import io.github.billstark001.worldmirror.ui.map.ChunkStatusCache.StatusTarget;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.Objects;

/** Selects map facts without granting permission to mutate the selected save. */
final class ChunkMapSelection {
    private final StatusTarget fixedTarget;
    private boolean viewOpenedSave;
    private ResourceKey<Level> selectedDimension;

    private ChunkMapSelection(
            StatusTarget fixedTarget, boolean viewOpenedSave, ResourceKey<Level> selectedDimension) {
        this.fixedTarget = fixedTarget;
        this.viewOpenedSave = viewOpenedSave;
        this.selectedDimension = selectedDimension;
    }

    static ChunkMapSelection live(boolean viewOpenedSave) {
        return new ChunkMapSelection(null, viewOpenedSave, null);
    }

    static ChunkMapSelection fixed(StatusTarget target, ResourceKey<Level> dimension) {
        return new ChunkMapSelection(
                Objects.requireNonNull(target), false, Objects.requireNonNull(dimension));
    }

    boolean fixed() {
        return fixedTarget != null;
    }

    boolean viewOpenedSave() {
        return viewOpenedSave;
    }

    StatusTarget target(StatusTarget opened, StatusTarget download) {
        if (fixed())
            return fixedTarget;
        return viewOpenedSave && opened != null ? opened : download;
    }

    ResourceKey<Level> dimension(ResourceKey<Level> liveDimension) {
        if (fixed())
            return selectedDimension;
        return liveDimension == null ? Level.OVERWORLD : liveDimension;
    }

    void selectDimension(ResourceKey<Level> dimension) {
        if (!fixed())
            throw new IllegalStateException("The live map follows the active world's dimension");
        selectedDimension = Objects.requireNonNull(dimension);
    }

    void toggleView() {
        if (!fixed())
            viewOpenedSave = !viewOpenedSave;
    }

    /** An offline saved-data view never projects a player from another live context. */
    boolean showsPlayerMarker(StatusTarget opened, StatusTarget download, ResourceKey<Level> liveDimension) {
        return !fixed() && liveDimension != null && target(opened, download) != null;
    }
}
