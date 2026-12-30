package io.github.billstark001.worldmirror.download;

import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.io.MirrorWorldgenAssets;
import io.github.billstark001.worldmirror.io.MirrorWorldgenCheck;
import io.github.billstark001.worldmirror.io.WorldStructureCreator;
import io.github.billstark001.worldmirror.util.JsonSupport;
import io.github.billstark001.worldmirror.legacy.LegacyWorldMetadata;
import io.github.billstark001.worldmirror.legacy.WorldMetadataUpgrade;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MirrorWorldContextTest {
    @org.junit.jupiter.api.BeforeAll
    static void bootstrap() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
    }

    private static void createWorld(Path world) {
        assertTrue(io.github.billstark001.worldmirror.io.WorldStructureCreator.createVoidWorld(
                world, "test", io.github.billstark001.worldmirror.io.WorldSettingsSnapshot.defaults()));
        try {
            ChunkDatabase.initialize(world, "server:example.test");
        } catch (java.sql.SQLException failure) {
            throw new AssertionError(failure);
        }
    }

    @Test
    void classifiesUnversionedMetadataBeforeAndAfterExplicitUpgrade(@TempDir Path world) throws Exception {
        createWorld(world);
        Files.writeString(world.resolve(MirrorFormat.METADATA_FILE),
                JsonSupport.toPrettyJson(new LegacyMetadata("server:example.test", "server")));

        assertTrue(LegacyWorldMetadata.hasLegacyHeader(world));
        assertEquals(WorldMetadata.Schema.UNMANAGED, WorldMetadata.inspectSchema(world));
        assertFalse(MirrorMigrationPlan.inspect(world, 100).mayCreateOrWriteWithoutMigration());
        WorldMetadataUpgrade.upgrade(world, "mirror:test", "remote:test");
        assertEquals(MirrorWorldContext.State.OUTDATED, MirrorWorldContext.inspect(world, 100).state());
    }

    @Test
    void rejectsNewerSchemasInsteadOfDowngradingThem(@TempDir Path world) {
        WorldMetadata metadata = metadata();
        metadata.generation = new WorldMetadata.Generation(WorldMetadata.GenerationMode.VOID,
                MirrorFormat.WORLDGEN_SCHEMA + 1, MirrorWorldgenAssets.ASSET_REVISION + 1, 101, 0);
        metadata.save(world);

        assertEquals(MirrorWorldContext.State.FUTURE, MirrorWorldContext.inspect(world, 100).state());
        assertTrue(metadata.hasFutureGeneration(100, MirrorWorldgenAssets.ASSET_REVISION));
        assertFalse(metadata.needsWorldgenAssetRefresh(100, MirrorWorldgenAssets.ASSET_REVISION));
    }

    @Test
    void protectsEachModesCleanupRevisionDuringAnAssetRefresh(@TempDir Path world) throws Exception {
        createWorld(world);
        var metadata = metadata();
        metadata.markWorldgenCurrent(100, MirrorWorldgenAssets.ASSET_REVISION - 1);
        for (var mode :
                java.util.List.of(WorldMetadata.GenerationMode.VOID, WorldMetadata.GenerationMode.SEEDED)) {
            if (mode == WorldMetadata.GenerationMode.SEEDED)
                metadata.markSeededGeneration(100, "a".repeat(64), java.util.UUID.randomUUID(), false);
            var g = metadata.generation;
            assertFalse(metadata.hasFutureGeneration(100, MirrorWorldgenAssets.ASSET_REVISION));
            metadata.generation = new WorldMetadata.Generation(mode, g.revision(), g.assetRevision(),
                    g.dataVersion(), g.cleanupRevision() + 1, g.preset(), g.settingsDigest(), g.seedEpoch(),
                    g.blendTerrain());
            assertTrue(metadata.save(world));
            assertEquals(MirrorMigrationPlan.State.FUTURE, MirrorMigrationPlan.inspect(world, 100).state());
            assertEquals(metadata.generation, WorldMetadata.loadIfPresent(world).orElseThrow().generation);
        }
    }

    @Test
    void protectsFutureMetadataEvenWhenWorldgenIsCurrent(@TempDir Path world) throws Exception {
        WorldMetadata metadata = metadata();
        metadata.markWorldgenCurrent(100, MirrorWorldgenAssets.ASSET_REVISION);
        var document =
                com.google.gson.JsonParser.parseString(JsonSupport.toPrettyJson(metadata)).getAsJsonObject();
        document.addProperty("metadataSchema", MirrorFormat.METADATA_SCHEMA + 1);
        JsonSupport.writeDocument(world.resolve(MirrorFormat.METADATA_FILE), document);

        assertEquals(MirrorWorldContext.State.FUTURE, MirrorWorldContext.inspect(world, 100).state());
        assertFalse(MirrorMigrationPlan.inspect(world, 100).mayCreateOrWriteWithoutMigration());
    }

    @Test
    void doesNotAdoptMetadataFromAnotherFormat(@TempDir Path world) throws Exception {
        WorldMetadata metadata = metadata();
        metadata.markWorldgenCurrent(100, MirrorWorldgenAssets.ASSET_REVISION);
        var document =
                com.google.gson.JsonParser.parseString(JsonSupport.toPrettyJson(metadata)).getAsJsonObject();
        document.addProperty("format", "another-tool");
        JsonSupport.writeDocument(world.resolve(MirrorFormat.METADATA_FILE), document);

        assertEquals(MirrorMigrationPlan.State.UNMANAGED, MirrorMigrationPlan.inspect(world, 100).state());
        assertTrue(WorldMetadata.loadIfPresent(world).isEmpty());
        assertFalse(MirrorWorldContext.inspect(world, 100).isMirror());
    }

    @Test
    void aNonFileMetadataPathIsUnreadableInsteadOfANewSave(@TempDir Path world) throws Exception {
        Files.createDirectory(world.resolve(MirrorFormat.METADATA_FILE));
        assertEquals(MirrorMigrationPlan.State.UNREADABLE, MirrorMigrationPlan.inspect(world, 100).state());
    }

    @Test
    void classifiesFreshAndUnmanagedFoldersSeparately(@TempDir Path root) throws Exception {
        Path fresh = root.resolve("fresh");
        Files.createDirectories(fresh);
        assertEquals(MirrorMigrationPlan.State.NEW, MirrorMigrationPlan.inspect(fresh, 100).state());

        Path unmanaged = root.resolve("unmanaged");
        Files.createDirectories(unmanaged);
        Files.writeString(unmanaged.resolve("level.dat"), "not a real level file");
        assertEquals(
                MirrorMigrationPlan.State.UNMANAGED, MirrorMigrationPlan.inspect(unmanaged, 100).state());
    }

    @Test
    void copiedReservationDoesNotAuthorizeUnrelatedWorldData(@TempDir Path root) throws Exception {
        Path world = Files.createDirectory(root.resolve("original"));
        MirrorClaim.create(world, "mirror:test", "remote:test", "remote:test");
        Files.writeString(world.resolve("level.dat"), "unrelated data");
        assertEquals(MirrorMigrationPlan.State.UNMANAGED, MirrorMigrationCoordinator.inspect(world).state());
        Files.move(world.resolve("level.dat"), world.resolve("level.dat_old"));
        assertEquals(MirrorMigrationPlan.State.UNMANAGED, MirrorMigrationCoordinator.inspect(world).state());
    }

    @Test
    void reservationCanResumeMaterializedMirrorBeforeMetadataCommit(@TempDir Path world) throws Exception {
        MirrorClaim.create(world, "mirror:test", "remote:test", "remote:test");
        createWorld(world);
        assertEquals(MirrorMigrationPlan.State.NEW, MirrorMigrationCoordinator.inspect(world).state());
    }

    @Test
    void copiedClaimCannotAdoptCustomGeneratorsAssetsOrLocalIdentities(@TempDir Path world) throws Exception {
        MirrorClaim.create(world, "mirror:test", "remote:test", "remote:test");
        createWorld(world);
        var file = world.resolve(WorldStructureCreator.generationFiles(world).getLast());
        var original = Files.readAllBytes(file);
        var root = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
        var settings = root.contains("data")
                ? root.getCompoundOrEmpty("data")
                : root.getCompoundOrEmpty("Data").getCompoundOrEmpty("WorldGenSettings");
        settings.getCompoundOrEmpty("dimensions")
                .getCompoundOrEmpty("minecraft:overworld")
                .getCompoundOrEmpty("generator")
                .getCompoundOrEmpty("settings")
                .putInt("sea_level", 42);
        NbtIo.writeCompressed(root, file);
        assertEquals(MirrorWorldgenCheck.State.CURRENT, MirrorWorldgenCheck.inspectFresh(world).state());
        assertEquals(MirrorMigrationPlan.State.UNMANAGED, MirrorMigrationCoordinator.inspect(world).state());
        Files.write(file, original);
        assertEquals(MirrorMigrationPlan.State.NEW, MirrorMigrationCoordinator.inspect(world).state());
        var extra = Files.writeString(world.resolve("datapacks")
                                              .resolve(MirrorWorldgenAssets.PACK_DIRECTORY)
                                              .resolve("custom.json"),
                "{}");
        assertEquals(
                MirrorMigrationPlan.State.UNMANAGED, MirrorMigrationCoordinator.inspectFresh(world).state());
        Files.delete(extra);
        Files.writeString(world.resolve(LocalWorldIdentity.FILE_NAME), "{}");
        assertEquals(MirrorMigrationPlan.State.UNMANAGED, MirrorMigrationCoordinator.inspect(world).state());
    }

    @Test
    void schedulesTheOneTimeVoidCleanupWithoutChangingSchemaOne(@TempDir Path world) {
        createWorld(world);
        WorldMetadata metadata = metadata();
        metadata.generation = new WorldMetadata.Generation(WorldMetadata.GenerationMode.VOID,
                MirrorFormat.WORLDGEN_SCHEMA, MirrorWorldgenAssets.ASSET_REVISION, 100, 0);
        metadata.save(world);

        MirrorMigrationPlan.Inspection pending = MirrorMigrationPlan.inspect(world, 100);
        assertEquals(MirrorMigrationPlan.State.OUTDATED, pending.state());
        assertEquals(MirrorMigrationPlan.TerrainWork.REMOVE_LEGACY_VOID_CHUNKS, pending.terrainWork());

        metadata.markWorldgenCurrent(100, MirrorWorldgenAssets.ASSET_REVISION);
        metadata.save(world);
        assertEquals(MirrorMigrationPlan.State.CURRENT, MirrorMigrationPlan.inspect(world, 100).state());
    }

    @Test
    void treatsRevisionThreeAsOutdatedOnEveryTarget(@TempDir Path world) {
        createWorld(world);
        WorldMetadata metadata = metadata();
        metadata.markWorldgenCurrent(100, 3);
        metadata.save(world);

        MirrorMigrationPlan.Inspection inspection = MirrorMigrationPlan.inspect(world, 100);
        assertEquals(4, MirrorWorldgenAssets.ASSET_REVISION);
        assertEquals(MirrorMigrationPlan.State.OUTDATED, inspection.state());
        assertEquals(MirrorMigrationPlan.WorldgenWork.REFRESH_VOID_ASSETS, inspection.worldgenWork());
    }

    private static WorldMetadata metadata() {
        return WorldMetadata.create("mirror:test", WorldGraph.Kind.MIRROR, "remote:test",
                WorldGraph.Role.SYNC, "server:example.test");
    }

    private record LegacyMetadata(String sourceId, String sourceType) {}
}
