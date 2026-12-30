package io.github.billstark001.worldmirror.io;

import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.download.ChunkIndexFixtures;
import io.github.billstark001.worldmirror.download.MirrorMigrationCoordinator;
import io.github.billstark001.worldmirror.download.MirrorMigrationPlan;
import io.github.billstark001.worldmirror.download.WorldGraph;
import io.github.billstark001.worldmirror.download.WorldMetadata;
import io.github.billstark001.worldmirror.util.FileProof;
import io.github.billstark001.worldmirror.util.FileTransaction;
import io.github.billstark001.worldmirror.util.WorldRecovery;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.TagParser;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class MirrorWorldgenRepairTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void currentMetadataDoesNotHideOldGeneratorsAndRepairPreservesOtherData(@TempDir Path world)
            throws Exception {
        createOldWorld(world);
        CompoundTag root = read(world);
        root.putString("root_extension", "retain");
        CompoundTag settings = WorldStructureApi.worldgenData(root);
        settings.putLong("seed", 12345);
        settings.putString("extra_option", "retain");
        CompoundTag dimensions = settings.getCompoundOrEmpty("dimensions");
        CompoundTag custom = WorldStructureCreator.createMirrorWorldGenSettings()
                                     .getCompoundOrEmpty("dimensions")
                                     .getCompoundOrEmpty("minecraft:overworld")
                                     .copy();
        custom.putString("extra_dimension_option", "retain");
        dimensions.put("example:extra", custom);
        // A valid customized generator must survive repair of its obsolete neighbors.
        CompoundTag endGenerator = WorldStructureCreator.createMirrorWorldGenSettings()
                                           .getCompoundOrEmpty("dimensions")
                                           .getCompoundOrEmpty("minecraft:the_end")
                                           .getCompoundOrEmpty("generator");
        endGenerator.getCompoundOrEmpty("settings").putInt("sea_level", 47);
        dimensions.getCompoundOrEmpty("minecraft:the_end").put("generator", endGenerator);
        write(world, root);
        Path unrelated = Files.writeString(world.resolve("captured-terrain-fixture"), "retain captured data");
        byte[] original = Files.readAllBytes(WorldStructureApi.worldgenDataPath(world));
        byte[] originalMetadata = Files.readAllBytes(world.resolve(MirrorFormat.METADATA_FILE));

        var plan = MirrorMigrationCoordinator.inspect(world);
        assertEquals(MirrorMigrationPlan.State.OUTDATED, plan.state());
        assertEquals(MirrorMigrationPlan.WorldgenWork.REPAIR_VOID_GENERATOR, plan.worldgenWork());
        assertTrue(plan.requiresApproval());
        assertFalse(plan.mayCreateOrWriteWithoutMigration());
        // Inspection/cancelling at this point is entirely read-only.
        assertArrayEquals(original, Files.readAllBytes(WorldStructureApi.worldgenDataPath(world)));
        assertFalse(Files.exists(world.resolve("backups")));

        var result = MirrorMigrationCoordinator.migrateApproved(world);
        assertTrue(result.success(), result.failure());
        assertTrue(result.changed());
        assertEquals(MirrorMigrationPlan.State.CURRENT, MirrorMigrationCoordinator.inspect(world).state());
        CompoundTag updatedRoot = read(world);
        assertEquals("retain", updatedRoot.getStringOr("root_extension", ""));
        CompoundTag updated = WorldStructureApi.worldgenData(updatedRoot);
        assertEquals(12345L, updated.getLongOr("seed", 0));
        assertEquals("retain", updated.getStringOr("extra_option", ""));
        assertEquals(custom, updated.getCompoundOrEmpty("dimensions").get("example:extra"));
        assertEquals(endGenerator,
                updated.getCompoundOrEmpty("dimensions")
                        .getCompoundOrEmpty("minecraft:the_end")
                        .get("generator"));
        assertEquals("retain captured data", Files.readString(unrelated));
        try (var zip = new ZipFile(result.backup().toFile())) {
            String relative =
                    world.relativize(WorldStructureApi.worldgenDataPath(world)).toString().replace('\\', '/');
            try (var input = zip.getInputStream(zip.getEntry(relative))) {
                assertArrayEquals(original, input.readAllBytes());
            }
            try (var input = zip.getInputStream(zip.getEntry(MirrorFormat.METADATA_FILE))) {
                assertArrayEquals(originalMetadata, input.readAllBytes());
            }
        }
        Map<Path, byte[]> after = snapshot(world);
        var repeated = MirrorMigrationCoordinator.migrateApproved(world);
        assertTrue(repeated.success());
        assertFalse(repeated.changed());
        assertNull(repeated.backup());
        assertSnapshot(world, after);
        try (var backups = Files.list(world.resolve("backups"))) {
            assertEquals(1, backups.count());
        }
    }

    @Test
    void refusesUnknownAndUnreadableGeneratorsWithoutReplacingAnything(@TempDir Path world) throws Exception {
        createOldWorld(world);
        CompoundTag root = read(world);
        WorldStructureApi.worldgenData(root)
                .getCompoundOrEmpty("dimensions")
                .getCompoundOrEmpty("minecraft:overworld")
                .getCompoundOrEmpty("generator")
                .putString("type", "example:custom_generator");
        write(world, root);
        Map<Path, byte[]> original = snapshot(world);
        assertEquals(MirrorMigrationPlan.State.UNREADABLE, MirrorMigrationCoordinator.inspect(world).state());
        assertFalse(MirrorMigrationCoordinator.migrateApproved(world).success());
        assertSnapshot(world, original);
        assertFalse(Files.exists(world.resolve("backups")));

        Files.writeString(WorldStructureApi.worldgenDataPath(world), "broken gzip");
        original = snapshot(world);
        assertEquals(MirrorMigrationPlan.State.UNREADABLE, MirrorMigrationCoordinator.inspect(world).state());
        assertFalse(MirrorMigrationCoordinator.migrateApproved(world).success());
        assertSnapshot(world, original);
    }

    @Test
    void missingLevelDataCannotCauseAnExistingMirrorToBeRecreated(@TempDir Path world) throws Exception {
        createOldWorld(world);
        Files.delete(world.resolve("level.dat"));
        Map<Path, byte[]> original = snapshot(world);
        assertEquals(MirrorMigrationPlan.State.UNREADABLE, MirrorMigrationCoordinator.inspect(world).state());
        assertFalse(MirrorMigrationCoordinator.migrateApproved(world).success());
        assertSnapshot(world, original);
        assertFalse(Files.exists(world.resolve("level.dat")));
        assertFalse(Files.exists(world.resolve("backups")));
    }

    @Test
    void futureLevelDataCannotBePatchedByRepairingAnOlderGenerator(@TempDir Path world) throws Exception {
        createOldWorld(world);
        Path file = world.resolve("level.dat");
        CompoundTag root = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
        root.putInt("DataVersion", SharedConstants.getCurrentVersion().dataVersion().version());
        root.getCompoundOrEmpty("Data").putInt(
                "DataVersion", SharedConstants.getCurrentVersion().dataVersion().version() + 1);
        NbtIo.writeCompressed(root, file);
        Map<Path, byte[]> original = snapshot(world);
        assertFalse(MirrorMigrationCoordinator.migrateApproved(world).success());
        assertSnapshot(world, original);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Data", "DataPacks", "Enabled", "Disabled"})
    void malformedNativeLevelOrPackFieldsCannotBeReplacedWithDefaults(String key, @TempDir Path world)
            throws Exception {
        createOldWorld(world);
        Path file = world.resolve("level.dat");
        CompoundTag root = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
        var data = root.getCompoundOrEmpty("Data");
        var owner = switch (key) {
            case "Data" -> root;
            case "DataPacks" -> data;
            default -> data.getCompoundOrEmpty("DataPacks");
        };
        owner.putString(key, "unsupported");
        NbtIo.writeCompressed(root, file);
        Map<Path, byte[]> original = snapshot(world);
        assertFalse(MirrorMigrationCoordinator.migrateApproved(world).success());
        assertSnapshot(world, original);
    }

    @Test
    void currentGeneratorCannotAuthorizeWritesToNewerOrUnreadableLevelData(@TempDir Path world)
            throws Exception {
        var level = world.resolve("level.dat");
        org.junit.jupiter.api.Assumptions.assumeFalse(
                level.equals(WorldStructureApi.worldgenDataPath(world)));
        createOldWorld(world);
        assertTrue(MirrorMigrationCoordinator.migrateApproved(world).success());
        assertEquals(MirrorWorldgenCheck.State.CURRENT, MirrorWorldgenCheck.inspect(world).state());
        var root = NbtIo.readCompressed(level, NbtAccounter.unlimitedHeap());
        root.getCompoundOrEmpty("Data").putInt(
                "DataVersion", SharedConstants.getCurrentVersion().dataVersion().version() + 1);
        NbtIo.writeCompressed(root, level);
        assertEquals(
                MirrorMigrationPlan.State.FUTURE, MirrorMigrationCoordinator.inspectFresh(world).state());
        Files.writeString(level, "bad level");
        assertEquals(
                MirrorMigrationPlan.State.UNREADABLE, MirrorMigrationCoordinator.inspectFresh(world).state());
    }

    @Test
    void writerChecksCannotReuseAStaleCurrentGenerator(@TempDir Path world) throws Exception {
        createOldWorld(world);
        assertTrue(MirrorMigrationCoordinator.migrateApproved(world).success());
        var target = MirrorTarget.at(world).orElseThrow();
        var cached = MirrorWorldgenCheck.inspect(world);
        assertEquals(MirrorWorldgenCheck.State.CURRENT, cached.state());
        Path file = WorldStructureApi.worldgenDataPath(world);
        var before = FileProof.version(file);
        byte[] damaged = Files.readAllBytes(file);
        damaged[0] = 0;
        Files.write(file, damaged);
        Files.setLastModifiedTime(file, before.modified());
        assertEquals(before, FileProof.version(file));
        assertSame(cached, MirrorWorldgenCheck.inspect(world));
        try (var lease = WorldWriteLock.acquire(world)) {
            assertThrows(java.io.IOException.class, target::requireCurrent);
        }
        assertArrayEquals(damaged, Files.readAllBytes(file));
    }

    @Test
    void cachesOnlyStableResultsAndSerializesConcurrentInspections(@TempDir Path world) throws Exception {
        createOldWorld(world);
        MirrorWorldgenCheck.Result first;
        try (var executor = Executors.newFixedThreadPool(4)) {
            var tasks = java.util.stream.IntStream.range(0, 16)
                                .mapToObj(i -> executor.submit(() -> MirrorWorldgenCheck.inspect(world)))
                                .toList();
            first = tasks.getFirst().get();
            for (var task : tasks) assertSame(first, task.get());
        }
        assertTrue(MirrorMigrationCoordinator.migrateApproved(world).success());
        var updated = MirrorWorldgenCheck.inspect(world);
        assertNotSame(first, updated);
        assertEquals(MirrorWorldgenCheck.State.CURRENT, updated.state());
        assertSame(updated, MirrorWorldgenCheck.inspect(world));
    }

    @Test
    void approvedRepairRechecksBytesEvenWhenCheapCacheTokensHaveNotChanged(@TempDir Path world)
            throws Exception {
        createOldWorld(world);
        var cached = MirrorWorldgenCheck.inspect(world);
        Path file = WorldStructureApi.worldgenDataPath(world);
        var before = FileProof.version(file);
        byte[] damaged = Files.readAllBytes(file);
        damaged[0] = 0; // Same inode, size and timestamp; invalid gzip content.
        Files.write(file, damaged);
        Files.setLastModifiedTime(file, before.modified());
        assertEquals(before, FileProof.version(file));
        assertSame(cached, MirrorWorldgenCheck.inspect(world));
        assertFalse(MirrorMigrationCoordinator.migrateApproved(world).success());
        assertArrayEquals(damaged, Files.readAllBytes(file));
        assertFalse(Files.exists(world.resolve("backups")));
    }

    @Test
    void malformedNativeVersionsDoNotLookLikeAbsentVersions() {
        CompoundTag root = new CompoundTag();
        CompoundTag data = new CompoundTag();
        root.put("Data", data);
        data.putLong("DataVersion", 1L << 32);
        assertThrows(java.io.IOException.class, () -> MirrorWorldgenCheck.requireSupportedVersion(root));
        data.putInt("DataVersion", -1);
        assertThrows(java.io.IOException.class, () -> MirrorWorldgenCheck.requireSupportedVersion(root));
        data.remove("DataVersion");
        root.putString("DataVersion", "future");
        assertThrows(java.io.IOException.class, () -> MirrorWorldgenCheck.requireSupportedVersion(root));
    }

    @Test
    void futureNativeDataVersionIsProtectedEvenWithCurrentMetadata(@TempDir Path world) throws Exception {
        createOldWorld(world);
        CompoundTag root = read(world);
        root.putInt("DataVersion", SharedConstants.getCurrentVersion().dataVersion().version() + 1);
        write(world, root);
        Map<Path, byte[]> original = snapshot(world);
        assertEquals(MirrorMigrationPlan.State.FUTURE, MirrorMigrationCoordinator.inspect(world).state());
        assertFalse(MirrorMigrationCoordinator.migrateApproved(world).success());
        assertSnapshot(world, original);
        assertFalse(Files.exists(world.resolve("backups")));
    }

    @Test
    void invalidStagedGeneratorCannotPublishDataOrCurrentMetadata(@TempDir Path world) throws Exception {
        createOldWorld(world);
        Map<Path, byte[]> original = snapshot(world);
        var result = MirrorMigrationCoordinator.migrateApproved(world, (phase, complete, total) -> {
            if (phase == MirrorMigrationCoordinator.Phase.WRITING_WORLD_DATA && complete == total) {
                try (var paths = Files.list(world)) {
                    Path transaction =
                            paths.filter(p -> p.getFileName().toString().startsWith(FileTransaction.PREFIX))
                                    .findFirst()
                                    .orElseThrow();
                    Files.writeString(WorldStructureApi.worldgenDataPath(transaction.resolve("new")),
                            "damaged staged gzip");
                } catch (java.io.IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
            }
        });
        assertFalse(result.success());
        assertEquals("worldgen_verification_failed", result.failure());
        assertSnapshot(world, original);
        assertEquals(MirrorMigrationPlan.WorldgenWork.REPAIR_VOID_GENERATOR,
                MirrorMigrationCoordinator.inspect(world).worldgenWork());
        assertTrue(MirrorMigrationCoordinator.migrateApproved(world).success());
    }

    @Test
    void incompleteStagedAssetsCannotPublishTheNewRevision(@TempDir Path world) throws Exception {
        createOldWorld(world);
        var pack = Path.of("datapacks", MirrorWorldgenAssets.PACK_DIRECTORY);
        var extra = Files.writeString(world.resolve(pack).resolve("extra.json"), "{}");
        var original = snapshot(world);
        var result = MirrorMigrationCoordinator.migrateApproved(world, (phase, done, total) -> {
            if (phase != MirrorMigrationCoordinator.Phase.WRITING_WORLD_DATA || done != total)
                return;
            try (var paths = Files.list(world)) {
                Path transaction =
                        paths.filter(p -> p.getFileName().toString().startsWith(FileTransaction.PREFIX))
                                .findFirst()
                                .orElseThrow();
                Files.delete(transaction.resolve("new").resolve(pack).resolve("worldmirror_manifest.json"));
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        });
        assertFalse(result.success());
        assertEquals("worldgen_verification_failed", result.failure());
        assertSnapshot(world, original);
        assertTrue(MirrorMigrationCoordinator.migrateApproved(world).success());
        assertEquals("{}", Files.readString(extra));
        assertFalse(WorldStructureCreator.hasUnmodifiedVoidAssets(world));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void interruptedRepairRestoresOnlyCheckedImagesWithoutOverwritingUnknownEdits(
            boolean externalEdit, @TempDir Path world) throws Exception {
        createOldWorld(world);
        Map<Path, byte[]> original = snapshot(world);
        Path generator = WorldStructureApi.worldgenDataPath(world);
        byte[] oldGenerator = Files.readAllBytes(generator);
        CompoundTag root = read(world);
        CompoundTag current = WorldStructureCreator.createMirrorWorldGenSettings();
        if (generator.equals(world.resolve("level.dat"))) {
            root.getCompoundOrEmpty("Data").put("WorldGenSettings", current);
        } else
            root.put("data", current);
        write(world, root);
        byte[] replacement = Files.readAllBytes(generator);
        Files.write(generator, oldGenerator);
        Path metadata = world.resolve(MirrorFormat.METADATA_FILE);
        byte[] oldMetadata = Files.readAllBytes(metadata);
        byte[] newMetadata =
                (Files.readString(metadata) + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Path journal = Files.createDirectory(world.resolve(FileTransaction.PREFIX + "interrupted-upgrade"));
        Files.createDirectory(journal.resolve("old"));
        Properties manifest = new Properties();
        manifest.setProperty("schema", "2");
        manifest.setProperty("count", "2");
        Path[] files = {generator, metadata};
        byte[][] previous = {oldGenerator, oldMetadata}, next = {replacement, newMetadata};
        for (int i = 0; i < files.length; i++) {
            Path backup = Files.write(journal.resolve("old/" + i), previous[i]);
            manifest.setProperty("path." + i, world.relativize(files[i]).toString());
            manifest.setProperty("existed." + i, "true");
            manifest.setProperty("sha256." + i, FileProof.sha256(backup));
            manifest.setProperty(
                    "new." + i, java.util.HexFormat.of().formatHex(FileProof.sha256().digest(next[i])));
        }
        try (var output = Files.newOutputStream(journal.resolve("prepared"))) {
            manifest.store(output, "interrupted migration fixture");
        }
        Files.writeString(journal.resolve("manifest.sha256"), FileProof.sha256(journal.resolve("prepared")));
        if (externalEdit)
            Files.writeString(world.resolve(WorldRecovery.MARKER), "interrupted migration fixture");
        Files.write(generator, replacement); // Crash after the first replacement, before metadata.
        if (externalEdit) {
            String external = "{\"external_edit\":true}";
            Files.writeString(metadata, external);
            assertThrows(
                    java.io.IOException.class, () -> MirrorMigrationCoordinator.recoverAndInspect(world));
            assertArrayEquals(replacement, Files.readAllBytes(generator));
            assertEquals(external, Files.readString(metadata));
            assertArrayEquals(oldGenerator, Files.readAllBytes(journal.resolve("old/0")));
            assertArrayEquals(oldMetadata, Files.readAllBytes(journal.resolve("old/1")));
            assertTrue(WorldRecovery.required(world));
            return;
        }
        assertEquals(MirrorMigrationPlan.WorldgenWork.REPAIR_VOID_GENERATOR,
                MirrorMigrationCoordinator.recoverAndInspect(world).worldgenWork());
        assertSnapshot(world, original);
        assertFalse(Files.exists(journal));
        assertFalse(WorldRecovery.required(world));
        assertEquals(MirrorMigrationPlan.WorldgenWork.REPAIR_VOID_GENERATOR,
                MirrorMigrationCoordinator.inspect(world).worldgenWork());
        assertTrue(MirrorMigrationCoordinator.migrateApproved(world).success());
    }

    @Test
    void upgradesReleasedSettingsAndAcceptsVanillaResaves(@TempDir Path world) throws Exception {
        int version = SharedConstants.getCurrentVersion().dataVersion().version();
        org.junit.jupiter.api.Assumptions.assumeTrue(version >= TerrainChunkNbt.BLOCK_BIOMES_VERSION);
        createOldWorld(world);
        var root = read(world);
        var legacy = WorldStructureCreator.createMirrorWorldGenSettings(
                WorldStructureCreator.GeneratorEncoding.MC_26_3);
        var current = WorldStructureCreator.createMirrorWorldGenSettings();
        root.put("data", legacy);
        write(world, root);
        var metadata = WorldMetadata.loadIfPresent(world).orElseThrow();
        metadata.markWorldgenCurrent(version, 3);
        assertTrue(metadata.save(world));
        assertTrue(WorldStructureApi.matchesOwnedVoidSettings(legacy, current));
        assertEquals(MirrorMigrationPlan.State.OUTDATED, MirrorMigrationCoordinator.inspect(world).state());
        var result = MirrorMigrationCoordinator.migrateApproved(world);
        assertTrue(result.success(), result.failure());
        assertTrue(Files.isRegularFile(result.backup()));
        assertEquals(current, WorldStructureApi.worldgenData(read(world)));
        assertTrue(WorldStructureCreator.hasCanonicalVoidGeneration(world));
        assertFalse(MirrorMigrationCoordinator.migrateApproved(world).changed());
        for (var def : MirrorWorldgenDefinition.DIMENSIONS) {
            var settings = legacy.getCompoundOrEmpty("dimensions")
                                   .getCompoundOrEmpty(def.dimensionType())
                                   .getCompoundOrEmpty("generator")
                                   .getCompoundOrEmpty("settings");
            var codec = net.minecraft.world.level.levelgen.NoiseGeneratorSettings.DIRECT_CODEC;
            var ops = net.minecraft.nbt.NbtOps.INSTANCE;
            var saved = codec.encodeStart(ops, codec.parse(ops, settings).getOrThrow()).getOrThrow();
            legacy.getCompoundOrEmpty("dimensions")
                    .getCompoundOrEmpty(def.dimensionType())
                    .getCompoundOrEmpty("generator")
                    .put("settings", saved);
        }
        assertTrue(WorldStructureApi.matchesOwnedVoidSettings(legacy, current));
        var settings = legacy.getCompoundOrEmpty("dimensions")
                               .getCompoundOrEmpty("minecraft:overworld")
                               .getCompoundOrEmpty("generator")
                               .getCompoundOrEmpty("settings");
        settings.putString("default_block", "minecraft:stone");
        assertFalse(WorldStructureApi.matchesOwnedVoidSettings(legacy, current));
        settings.putString("default_block", "minecraft:air");
        settings.putInt("sea_level", 42);
        assertFalse(WorldStructureApi.matchesOwnedVoidSettings(legacy, current));
    }

    private static void createOldWorld(Path world) throws Exception {
        assertTrue(WorldStructureCreator.createVoidWorld(world, "test", WorldSettingsSnapshot.defaults()));
        WorldMetadata metadata = WorldMetadata.create("mirror:repair", WorldGraph.Kind.MIRROR, "local:repair",
                WorldGraph.Role.SYNC, "local:repair");
        metadata.markWorldgenCurrent(SharedConstants.getCurrentVersion().dataVersion().version(),
                MirrorWorldgenAssets.ASSET_REVISION);
        ChunkIndexFixtures.create(world, metadata.sourceId);
        assertTrue(metadata.save(world));
        CompoundTag root = read(world);
        CompoundTag flat = TagParser.parseCompoundFully(
                "{type:'minecraft:flat',settings:{layers:[{block:'minecraft:air',height:1}],structure_overrides:[],biome:'minecraft:the_void'}}");
        CompoundTag dimensions = WorldStructureApi.worldgenData(root).getCompoundOrEmpty("dimensions");
        for (var dimension : MirrorWorldgenDefinition.DIMENSIONS) {
            dimensions.getCompoundOrEmpty(dimension.dimensionType()).put("generator", flat.copy());
        }
        write(world, root);
    }

    private static CompoundTag read(Path world) throws Exception {
        return NbtIo.readCompressed(WorldStructureApi.worldgenDataPath(world), NbtAccounter.unlimitedHeap());
    }

    private static void write(Path world, CompoundTag root) throws Exception {
        NbtIo.writeCompressed(root, WorldStructureApi.worldgenDataPath(world));
    }

    private static Map<Path, byte[]> snapshot(Path world) throws Exception {
        Map<Path, byte[]> files = new LinkedHashMap<>();
        for (String relative : Arrays.asList("level.dat", MirrorFormat.METADATA_FILE,
                     "data/minecraft/world_gen_settings.dat", "data/minecraft/world_clocks.dat",
                     "datapacks/worldmirror_environment/pack.mcmeta",
                     "datapacks/worldmirror_environment/data/worldmirror/worldgen/biome/mirror_overworld.json")) {
            Path file = world.resolve(relative);
            if (Files.exists(file))
                files.put(file, Files.readAllBytes(file));
        }
        return files;
    }

    private static void assertSnapshot(Path world, Map<Path, byte[]> expected) throws Exception {
        for (var file : expected.entrySet())
            assertArrayEquals(file.getValue(), Files.readAllBytes(file.getKey()),
                    world.relativize(file.getKey()).toString());
    }
}
