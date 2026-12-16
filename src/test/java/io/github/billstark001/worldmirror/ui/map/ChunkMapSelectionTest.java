package io.github.billstark001.worldmirror.ui.map;

import io.github.billstark001.worldmirror.io.MirrorTarget;
import io.github.billstark001.worldmirror.ui.map.ChunkStatusCache.StatusTarget;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkMapSelectionTest {
    @TempDir Path worlds;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void liveMapUsesTheOpenedMirrorAndCanSwitchToItsDownloadDestination() {
        var opened = target("opened", true);
        var download = target("download", false);
        var selection = ChunkMapSelection.live(true);

        assertSame(opened, selection.target(opened, download));
        assertEquals(Level.NETHER, selection.dimension(Level.NETHER));
        assertTrue(selection.viewOpenedSave());
        assertTrue(selection.showsPlayerMarker(opened, download, Level.NETHER));

        selection.toggleView();
        assertSame(download, selection.target(opened, download));
        assertFalse(selection.viewOpenedSave());
        assertNull(selection.target(opened, null));
        assertFalse(selection.showsPlayerMarker(opened, null, Level.NETHER));

        selection.toggleView();
        assertSame(opened, selection.target(opened, download));
        assertEquals(Level.END, selection.dimension(Level.END));
    }

    @Test
    void liveMapHandlesAnOrdinarySourceAndTheDisconnectedTitleScreen() {
        var download = target("download", false);
        var selection = ChunkMapSelection.live(true);

        assertSame(download, selection.target(null, download));
        assertTrue(selection.showsPlayerMarker(null, download, Level.OVERWORLD));
        assertNull(selection.target(null, null));
        assertEquals(Level.OVERWORLD, selection.dimension(null));
        assertFalse(selection.showsPlayerMarker(null, null, null));
        assertFalse(selection.showsPlayerMarker(null, download, null));
    }

    @Test
    void offlineSelectionSurvivesJoiningAnotherSourceAndChangingItsDimension() {
        var saved = target("saved", false);
        var anotherOpened = target("another-opened", true);
        var anotherDownload = target("another-download", false);
        var selection = ChunkMapSelection.fixed(saved, Level.NETHER);
        var custom =
                ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath("example", "moon"));

        assertTrue(selection.fixed());
        assertSame(saved, selection.target(null, null));
        assertSame(saved, selection.target(anotherOpened, anotherDownload));
        assertEquals(Level.NETHER, selection.dimension(Level.OVERWORLD));
        assertEquals(Level.NETHER, selection.dimension(Level.END));
        assertFalse(selection.showsPlayerMarker(anotherOpened, anotherDownload, Level.NETHER));

        selection.selectDimension(custom);
        selection.toggleView();
        assertSame(saved, selection.target(anotherOpened, anotherDownload));
        assertEquals(custom, selection.dimension(Level.OVERWORLD));
        assertEquals(custom, selection.dimension(null));
    }

    @Test
    void offlineSavedDataDoesNotProjectAPlayerEvenWhenTheLiveRouteMatches() {
        var saved = target("saved", false);
        var opened = new StatusTarget(saved.mirror(), true);
        var selection = ChunkMapSelection.fixed(saved, Level.OVERWORLD);

        assertFalse(selection.showsPlayerMarker(opened, saved, Level.OVERWORLD));
        selection.selectDimension(Level.END);
        assertFalse(selection.showsPlayerMarker(opened, saved, Level.OVERWORLD));
        assertEquals(Level.END, selection.dimension(Level.OVERWORLD));
    }

    private StatusTarget target(String name, boolean opened) {
        return new StatusTarget(
                new MirrorTarget(worlds.resolve(name), "mirror:" + name, "remote:" + name), opened);
    }
}
