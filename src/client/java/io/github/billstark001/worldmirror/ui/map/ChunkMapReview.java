package io.github.billstark001.worldmirror.ui.map;

import io.github.billstark001.worldmirror.conflict.ConflictManager;
import io.github.billstark001.worldmirror.ui.ConflictActions;
import io.github.billstark001.worldmirror.ui.WidgetVisibility;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.Font;
#if MC_VERSION >= 260102
import net.minecraft.client.gui.GuiGraphicsExtractor;
#else
import net.minecraft.client.gui.GuiGraphics;
#endif
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

/** Owns one map dialog and its frozen approval while target selection changes. */
final class ChunkMapReview {
    private final BiPredicate<ChunkStatusCache.StatusTarget, ResourceKey<Level>> stillSelected;
    private final Runnable changed;
    private ChunkStatusCache.StatusTarget target;
    private ResourceKey<Level> dimension;
    private ChunkPos chunk;
    private Map<ChunkPos, ConflictManager.ReviewedChunk> reviewed = Map.of();
    private long generation;
    private boolean busy;
    private boolean loading;
    private Button cancel;
    private Button overwrite;
    private Button discard;

    ChunkMapReview(
            BiPredicate<ChunkStatusCache.StatusTarget, ResourceKey<Level>> stillSelected, Runnable changed) {
        this.stillSelected = stillSelected;
        this.changed = changed;
    }

    void init(int width, int height, Consumer<Button> add) {
        int left = (width - 208) / 2;
        int top = (height - 90) / 2 + 62;
        cancel = Button.builder(Component.translatable("gui.cancel"), ignored -> close())
                         .bounds(left, top, 64, 20)
                         .build();
        overwrite = Button.builder(Component.translatable("screen.worldmirror.chunkmap.dialog.overwrite"),
                                  ignored -> apply(true))
                            .bounds(left + 72, top, 64, 20)
                            .build();
        discard = Button.builder(Component.translatable("screen.worldmirror.chunkmap.dialog.discard"),
                                ignored -> apply(false))
                          .bounds(left + 144, top, 64, 20)
                          .build();
        add.accept(cancel);
        add.accept(overwrite);
        add.accept(discard);
        updateButtons();
    }

    void open(ChunkStatusCache.StatusTarget selected, ResourceKey<Level> selectedDimension, ChunkPos pos) {
        if (busy)
            return;
        target = selected;
        dimension = selectedDimension;
        chunk = pos;
        reviewed = Map.of();
        loading = true;
        long expected = ++generation;
        updateButtons();
        ConflictActions.preview(selected.mirror(), selectedDimension, Set.of(pos), result -> {
            if (expected != generation || !stillSelected.test(selected, selectedDimension))
                return;
            reviewed = result;
            loading = false;
            updateButtons();
        });
    }

    private void apply(boolean useIncoming) {
        var selected = target;
        var selectedDimension = dimension;
        var snapshot = reviewed;
        if (busy || snapshot.isEmpty() || !stillSelected.test(selected, selectedDimension))
            return;
        busy = true;
        close();
        ConflictActions.resolve(selected.mirror(), selectedDimension, snapshot, useIncoming, () -> {
            busy = false;
            if (stillSelected.test(selected, selectedDimension))
                changed.run();
        });
    }

    void close() {
        generation++;
        chunk = null;
        target = null;
        dimension = null;
        reviewed = Map.of();
        loading = false;
        updateButtons();
    }

    boolean open() {
        return chunk != null;
    }

    boolean busy() {
        return busy;
    }

    private Component prompt() {
        String key = loading ? "loading" : reviewed.isEmpty() ? "changed" : "prompt";
        return Component.translatable("screen.worldmirror.chunkmap.dialog." + key);
    }

#if MC_VERSION >= 260102
    void draw(GuiGraphicsExtractor ctx, Font font, int width, int height) {
        ChunkMapView.DialogBounds bounds = ChunkMapView.drawDialogFrame(ctx::fill, width, height);
        ctx.centeredText(font,
#else
    void draw(GuiGraphics ctx, Font font, int width, int height) {
        ChunkMapView.DialogBounds bounds = ChunkMapView.drawDialogFrame(ctx::fill, width, height);
        ctx.drawCenteredString(font,
#endif
                Component.translatable("screen.worldmirror.chunkmap.dialog.title"), bounds.centerX(),
                bounds.top() + 8, 0xFFFFFFFF);
        if (chunk != null) {
            int chunkX = chunk.getMinBlockX() >> 4;
            int chunkZ = chunk.getMinBlockZ() >> 4;
#if MC_VERSION >= 260102
            ctx.centeredText(font,
#else
            ctx.drawCenteredString(font,
#endif
                    Component.literal("(" + chunkX + ", " + chunkZ + ")"), bounds.centerX(),
                    bounds.top() + 22, 0xFFAAAAAA);
        }
#if MC_VERSION >= 260102
        ctx.centeredText(font,
#else
        ctx.drawCenteredString(font,
#endif
                prompt(), bounds.centerX(), bounds.top() + 36, 0xFFCCCCCC);
    }

    private void updateButtons() {
        if (cancel == null)
            return;
        WidgetVisibility.set(cancel, open());
        WidgetVisibility.set(overwrite, open());
        WidgetVisibility.set(discard, open());
        overwrite.active = !loading && !reviewed.isEmpty();
        discard.active = overwrite.active;
    }
}
