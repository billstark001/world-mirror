package io.github.billstark001.worldmirror.gametest;

import com.mojang.blaze3d.platform.InputConstants;
import io.github.billstark001.worldmirror.WorldMirrorClient;
import io.github.billstark001.worldmirror.core.EntityTracker;
import io.github.billstark001.worldmirror.download.ChunkDatabase;
import io.github.billstark001.worldmirror.download.NearbyExporter;
import io.github.billstark001.worldmirror.download.WorldMetadata;
import io.github.billstark001.worldmirror.ui.StatusScreen;
import io.github.billstark001.worldmirror.util.WMLogger;
import io.github.billstark001.worldmirror.xaero.XaeroBridgeOverlay;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import net.minecraft.client.gui.screens.BackupConfirmScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ChunkPos;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;

@SuppressWarnings("UnstableApiUsage")
public final class PackagedClientTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext test) {
        String identity = verifyOrigin();
        Path save = FabricLoader.getInstance().getGameDir().resolve("saves/PackagedTest");
        try (var world = test.worldBuilder().setUseConsistentSettings(true).create()) {
            test.waitFor(mc -> mc.level != null && mc.player != null && mc.player.onGround(), 600);
            test.getInput().pressKey(InputConstants.KEY_I);
            test.waitForScreen(StatusScreen.class);
            test.waitTicks(5);
            capture(test, "status");
            test.runOnClient(mc -> mc.gui.setScreen(null));
            test.waitTicks(10);
            if (Boolean.getBoolean("worldmirror.test.withEntity")) {
                world.getServer().runCommand("execute at @p run summon minecraft:pig ~ ~1 ~ {NoAI:1b}");
                test.waitFor(mc
                        -> !EntityTracker.snapshotVisibleEntities(mc.level, Set.of(mc.player.chunkPosition()))
                                .isEmpty(),
                        120);
            }
            test.runOnClient(mc -> {
                Set<ChunkPos> area = new HashSet<>();
                for (int x = -1; x <= 1; x++)
                    for (int z = -1; z <= 1; z++)
                        area.add(new ChunkPos(
                                (mc.player.getBlockX() >> 4) + x, (mc.player.getBlockZ() >> 4) + z));
                int entityChunks = EntityTracker.snapshotVisibleEntities(mc.level, area).size();
                if ((entityChunks > 0) != Boolean.getBoolean("worldmirror.test.withEntity"))
                    throw new AssertionError("Unexpected number of chunks with entities: " + entityChunks);
                WMLogger.info("Exporting test area with entities in " + entityChunks + " chunks");
                NearbyExporter.export(mc, "PackagedTest", 1, NearbyExporter.Choice.INDEPENDENT);
            });
            test.waitFor(mc
                    -> Files.isRegularFile(save.resolve("level.dat"))
                            && WorldMetadata.loadIfPresent(save)
                                    .filter(data -> data.lastSyncTime > 0)
                                    .isPresent(),
                    300);
            var metadata = WorldMetadata.loadIfPresent(save).orElseThrow();
            int count = ChunkDatabase.countVisibleReadOnly(save, metadata.sourceId);
            if (count != 9)
                throw new AssertionError("Expected 9 indexed chunks in " + save + ", got " + count);
            WMLogger.info("Verified nearby export with " + count + " indexed chunks");
            test.waitTicks(10);
            capture(test, "exported");
        }
        test.waitFor(mc -> mc.level == null, 300);
        test.runOnClient(mc -> mc.createWorldOpenFlows().openWorld(save.getFileName().toString(), () -> {
            throw new AssertionError("Opening the exported save was cancelled");
        }));
        waitForSnapshot(test);
        test.waitFor(mc -> mc.gui.screen() == null, 300);
        test.waitTicks(20);
        capture(test, "reopened");
        var server = test.computeOnClient(mc -> mc.getSingleplayerServer().getRunningThread());
        test.runOnClient(mc -> mc.disconnectWithSavingScreen());
        test.waitFor(mc -> mc.level == null && !server.isAlive(), 1200);
        test.waitTicks(2);
        test.setScreen(TitleScreen::new);
        WMLogger.info("Reopened the exported snapshot in Minecraft");
        WMLogger.info("World Mirror packaged client PASS " + identity);
    }

    private static void capture(ClientGameTestContext test, String name) {
        WMLogger.info("Packaged test screenshot " + test.takeScreenshot(name).toAbsolutePath());
    }

    private static void waitForSnapshot(ClientGameTestContext test) {
        // The generated void-world data pack can trigger vanilla's experimental-world prompt.
        // Only continue those prompts for the disposable save just created by this test.
        String lastScreen = "";
        for (int tick = 0; tick < 900; tick++) {
            if (test.computeOnClient(mc -> mc.level != null && mc.player != null && mc.player.onGround()))
                return;
            var screen = test.computeOnClient(mc -> mc.gui.screen());
            if (screen != null && !lastScreen.equals(screen.getClass().getName())) {
                lastScreen = screen.getClass().getName();
                WMLogger.info(
                        "Opening exported snapshot: " + lastScreen + " " + screen.getTitle().getString());
            }
            if (screen instanceof BackupConfirmScreen)
                test.tryClickScreenButton("selectWorld.backupJoinSkipButton");
            if (screen instanceof ConfirmScreen
                    && screen.getTitle().getString().equals(
                            Component.translatable("selectWorld.warning.experimental.title").getString()))
                test.tryClickScreenButton("gui.yes");
            test.waitTick();
        }
        throw new AssertionError("Could not enter exported save. Last screen: " + lastScreen);
    }

    private static String verifyOrigin() {
        var loader = FabricLoader.getInstance();
        var runtime = SharedConstants.getCurrentVersion().name();
        if (!runtime.equals(System.getProperty("worldmirror.test.minecraft")))
            throw new AssertionError("Unexpected Minecraft version " + runtime);
        boolean xaero = Boolean.getBoolean("worldmirror.test.xaero");
        if (xaero != loader.isModLoaded("xaero_world_map_bridge")
                || xaero != loader.isModLoaded("xaeroworldmap"))
            throw new AssertionError("Incorrect Xaero integration classpath");
        if (xaero)
            XaeroBridgeOverlay.install();
        try {
            var paths = loader.getModContainer("worldmirror").orElseThrow().getOrigin().getPaths();
            Path expected = Path.of(System.getProperty("worldmirror.test.binary")).toRealPath();
            var location = WorldMirrorClient.class.getProtectionDomain().getCodeSource().getLocation();
            if (paths.size() != 1 || !Files.isSameFile(expected, paths.getFirst())
                    || !Files.isSameFile(expected, Path.of(location.toURI())))
                throw new AssertionError("Unexpected World Mirror origin " + paths + " / " + location);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(expected));
            return "minecraft=" + runtime + " xaero=" + xaero
                    + " withEntity=" + Boolean.getBoolean("worldmirror.test.withEntity")
                    + " sha256=" + HexFormat.of().formatHex(digest);
        } catch (Exception failure) {
            throw new AssertionError("Cannot verify World Mirror binary", failure);
        }
    }
}
