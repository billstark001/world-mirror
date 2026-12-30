package io.github.billstark001.worldmirror.io;

import io.github.billstark001.worldmirror.download.ChunkIndexFixtures;
import io.github.billstark001.worldmirror.download.WorldGraph;
import io.github.billstark001.worldmirror.download.WorldMetadata;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.Level;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldSettingsCreationTest {
    @BeforeAll
    static void bootstrapMinecraftRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void voidGeneratorsDecodeWithTheCurrentMinecraftCodec() {
        CompoundTag dimensions =
                WorldStructureCreator.createMirrorWorldGenSettings().getCompoundOrEmpty("dimensions");
        for (MirrorWorldgenDefinition.Dimension definition : MirrorWorldgenDefinition.DIMENSIONS) {
            CompoundTag settings = dimensions.getCompoundOrEmpty(definition.dimensionType())
                                           .getCompoundOrEmpty("generator")
                                           .getCompoundOrEmpty("settings");
            var codec = NoiseGeneratorSettings.DIRECT_CODEC;
            var decoded = codec.parse(NbtOps.INSTANCE, settings).getOrThrow();
            assertEquals(SharedConstants.getCurrentVersion().dataVersion().version()
                            < TerrainChunkNbt.BLOCK_BIOMES_VERSION,
                    settings.contains("default_block"));
            if (SharedConstants.getCurrentVersion().dataVersion().version()
                    >= TerrainChunkNbt.BLOCK_BIOMES_VERSION)
                assertEquals(settings, codec.encodeStart(NbtOps.INSTANCE, decoded).getOrThrow());
        }
    }

    @Test
    void creationUsesTheCapturedSourceSettings(@TempDir Path world) throws Exception {
        WorldSettingsSnapshot settings = new WorldSettingsSnapshot(12_345L, 6_789L, true, true, 3);

        assertTrue(WorldStructureCreator.createVoidWorld(world, "test", settings));

        CompoundTag data = readLevelData(world);
        assertEquals(12_345L, data.getLongOr("Time", -1L));
        assertEquals(3, difficultyId(data));
        if (data.contains("DayTime")) {
            assertEquals(6_789L, data.getLongOr("DayTime", -1L));
            assertTrue(data.getBooleanOr("raining", false));
            assertTrue(data.getBooleanOr("thundering", false));
        } else {
            CompoundTag weather = readSavedData(world.resolve("data/minecraft/weather.dat"));
            assertTrue(weather.getBooleanOr("raining", false));
            assertTrue(weather.getBooleanOr("thundering", false));
        }
    }

    @Test
    void manualActionsChangeOnlyTheSelectedSetting(@TempDir Path world) throws Exception {
        assertTrue(WorldStructureCreator.createVoidWorld(world, "test", WorldSettingsSnapshot.defaults()));
        var metadata = WorldMetadata.create("mirror:settings", WorldGraph.Kind.MIRROR, "local:settings",
                WorldGraph.Role.SYNC, "local:settings");
        metadata.markWorldgenCurrent(SharedConstants.getCurrentVersion().dataVersion().version(),
                MirrorWorldgenAssets.ASSET_REVISION);
        ChunkIndexFixtures.create(world, metadata.sourceId);
        assertTrue(metadata.save(world));
        WorldSettingsSnapshot changed = new WorldSettingsSnapshot(22_222L, 9_999L, true, false, 2);

        assertTrue(WorldStructureCreator.syncWorldSetting(
                new MirrorTarget(world, "mirror:settings", "local:settings"), changed,
                WorldStructureCreator.Setting.DIFFICULTY));
        CompoundTag afterDifficulty = readLevelData(world);
        assertEquals(2, difficultyId(afterDifficulty));
        assertEquals(WorldSettingsSnapshot.DEFAULT_TIME, afterDifficulty.getLongOr("Time", -1L));

        assertTrue(WorldStructureCreator.syncWorldSetting(
                new MirrorTarget(world, "mirror:settings", "local:settings"), changed,
                WorldStructureCreator.Setting.TIME));
        CompoundTag afterTime = readLevelData(world);
        assertEquals(22_222L, afterTime.getLongOr("Time", -1L));
        assertEquals(2, difficultyId(afterTime));

        assertTrue(WorldStructureCreator.syncWorldSetting(
                new MirrorTarget(world, "mirror:settings", "local:settings"), changed,
                WorldStructureCreator.Setting.WEATHER));
        if (afterTime.contains("DayTime")) {
            CompoundTag weather = readLevelData(world);
            assertTrue(weather.getBooleanOr("raining", false));
            assertFalse(weather.getBooleanOr("thundering", true));
        } else {
            CompoundTag weather = readSavedData(world.resolve("data/minecraft/weather.dat"));
            assertTrue(weather.getBooleanOr("raining", false));
            assertFalse(weather.getBooleanOr("thundering", true));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"})
    void nearbyWorldSpawnAndPlayerStayInTheCapturedDimension(String id, @TempDir Path world)
            throws Exception {
        ResourceKey<Level> dimension = ResourceKey.create(Registries.DIMENSION, Identifier.parse(id));
        assertTrue(WorldStructureCreator.createLoadableWorldWithSpawn(
                world, "test", dimension, 123, 72, -456, WorldSettingsSnapshot.defaults()));

        CompoundTag data = readLevelData(world);
        assertEquals(id, data.getCompoundOrEmpty("spawn").getStringOr("dimension", ""));
        UUID playerId = UUID.nameUUIDFromBytes("worldmirror:test".getBytes(StandardCharsets.UTF_8));
        CompoundTag player = NbtIo.readCompressed(
                WorldStructureApi.playerDataPath(world, playerId), NbtAccounter.unlimitedHeap());
        assertEquals(id, player.getStringOr("Dimension", ""));
        assertEquals(123.5D, player.getListOrEmpty("Pos").getDoubleOr(0, Double.NaN));
        if (data.contains("Player")) {
            assertEquals(id, data.getCompoundOrEmpty("Player").getStringOr("Dimension", ""));
        }
    }

    private static CompoundTag readLevelData(Path world) throws Exception {
        return NbtIo.readCompressed(world.resolve("level.dat"), NbtAccounter.unlimitedHeap())
                .getCompoundOrEmpty("Data");
    }

    private static CompoundTag readSavedData(Path file) throws Exception {
        assertTrue(Files.isRegularFile(file));
        return NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap()).getCompoundOrEmpty("data");
    }

    private static int difficultyId(CompoundTag data) {
        if (data.contains("difficulty_settings")) {
            String name = data.getCompoundOrEmpty("difficulty_settings").getStringOr("difficulty", "");
            return switch (name.toLowerCase(Locale.ROOT)) {
                case "peaceful" -> 0;
                case "easy" -> 1;
                case "normal" -> 2;
                case "hard" -> 3;
                default -> -1;
            };
        }
        return data.getByteOr("Difficulty", (byte) -1);
    }
}
