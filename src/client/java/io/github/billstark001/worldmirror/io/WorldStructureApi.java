package io.github.billstark001.worldmirror.io;

import io.github.billstark001.worldmirror.util.FileProof;
import io.github.billstark001.worldmirror.legacy.LegacyWorldgen;
import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.packs.PackType;
import net.minecraft.world.level.Level;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Consumer;

#if MC_VERSION >= 260102
import com.mojang.serialization.Lifecycle;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.PrimaryLevelData;

#else
import net.minecraft.nbt.IntArrayTag;
#endif

/** Native level.dat and save layout for the selected Minecraft target. */
final class WorldStructureApi {
    enum MirrorPack { KEEP, ENABLE, REMOVE }

    private WorldStructureApi() {}

    static Path worldgenDataPath(Path worldFolder) {
#if MC_VERSION >= 260102
        return worldFolder.resolve("data/minecraft/world_gen_settings.dat");
#else
        return worldFolder.resolve("level.dat");
#endif
    }

    static CompoundTag worldgenData(CompoundTag root) {
#if MC_VERSION >= 260102
        return root.get("data") instanceof CompoundTag settings ? settings : null;
#else
        return root.getCompoundOrEmpty("Data").get("WorldGenSettings") instanceof CompoundTag settings
                ? settings
                : null;
#endif
    }

    static String structureGenerationKey() {
#if MC_VERSION >= 260102
        return "generate_structures";
#else
        return "generate_features";
#endif
    }

    static boolean matchesOwnedVoidSettings(CompoundTag observed, CompoundTag expected) {
        CompoundTag normalized = observed.copy();
        CompoundTag canonical = expected.copy();
        for (var definition : MirrorWorldgenDefinition.DIMENSIONS) {
            var generator = generator(normalized, definition);
            var current = generator(canonical, definition);
            LegacyWorldgen.normalizeConstants(generator);
            LegacyWorldgen.normalizeConstants(current);
            if (LegacyWorldgen.hasObsoleteAirBlock(generator, definition))
                generator.getCompoundOrEmpty("settings").remove("default_block");
        }
        return normalized.equals(canonical)
                || LegacyWorldgen.matchesVoidStructureOptions(
                        normalized, canonical, structureGenerationKey());
    }

    private static CompoundTag generator(
            CompoundTag settings, MirrorWorldgenDefinition.Dimension definition) {
        return settings.getCompoundOrEmpty("dimensions")
                .getCompoundOrEmpty(definition.dimensionType())
                .getCompoundOrEmpty("generator");
    }

    /** Writes native options and pack selection into a staged copy of the save. */
    static void replaceGeneration(Path worldFolder, CompoundTag settings, MirrorPack mirrorPack)
            throws IOException {
        Path level = worldFolder.resolve("level.dat");
        CompoundTag levelRoot = NbtReadSupport.readWorldData(level);
        MirrorWorldgenCheck.requireSupportedVersion(levelRoot);
        if (!(levelRoot.get("Data") instanceof CompoundTag levelData))
            throw new IOException("Missing native level data");
        if (mirrorPack != MirrorPack.KEEP)
            replacePackSelection(levelData, mirrorPack == MirrorPack.ENABLE);
#if MC_VERSION >= 260102
        Path generationFile = worldgenDataPath(worldFolder);
        CompoundTag generationRoot = NbtReadSupport.readWorldData(generationFile);
        MirrorWorldgenCheck.requireSupportedVersion(generationRoot);
        generationRoot.put("data", settings);
        NbtUtils.addCurrentDataVersion(generationRoot);
        WorldStructureCreator.writeVerifiedWorldData(generationFile, generationRoot);
        if (mirrorPack != MirrorPack.KEEP)
            WorldStructureCreator.writeVerifiedWorldData(level, levelRoot);
#else
        levelData.put("WorldGenSettings", settings);
        WorldStructureCreator.writeVerifiedWorldData(level, levelRoot);
#endif
    }

    private static CompoundTag packSelection(CompoundTag levelData) throws IOException {
        if (levelData.contains("DataPacks") && !(levelData.get("DataPacks") instanceof CompoundTag))
            throw new IOException("Malformed native data pack selection");
        CompoundTag packs = levelData.getCompoundOrEmpty("DataPacks");
        for (String key : java.util.List.of("Enabled", "Disabled")) {
            if (packs.contains(key) && !(packs.get(key) instanceof ListTag))
                throw new IOException("Malformed data pack list: " + key);
            for (var value : packs.getListOrEmpty(key)) {
                if (!(value instanceof StringTag))
                    throw new IOException("Malformed data pack reference: " + key);
            }
        }
        return packs;
    }

    private static void replacePackSelection(CompoundTag levelData, boolean enable) throws IOException {
        CompoundTag packs = packSelection(levelData);
        ListTag enabled = packs.getListOrEmpty("Enabled");
        ListTag disabled = packs.getListOrEmpty("Disabled");
        removeMirrorPackReferences(disabled);
        if (enable) {
            if (!containsMirrorPack(enabled))
                enabled.add(StringTag.valueOf(MirrorWorldgenAssets.PACK_ID));
        } else {
            removeMirrorPackReferences(enabled);
        }
        packs.put("Enabled", enabled);
        packs.put("Disabled", disabled);
        levelData.put("DataPacks", packs);
    }

    private static void removeMirrorPackReferences(ListTag packs) {
        for (int i = packs.size() - 1; i >= 0; i--) {
            if (MirrorWorldgenAssets.PACK_ID.equals(packs.getStringOr(i, "")))
                packs.remove(i);
        }
    }

    private static boolean containsMirrorPack(ListTag packs) {
        for (int i = 0; i < packs.size(); i++) {
            if (MirrorWorldgenAssets.PACK_ID.equals(packs.getStringOr(i, "")))
                return true;
        }
        return false;
    }

    static boolean hasMirrorDataPack(Path worldFolder) throws IOException {
        return containsMirrorPack(readPackSelection(worldFolder).getListOrEmpty("Enabled"));
    }

    static CompoundTag readPackSelection(Path worldFolder) throws IOException {
        Path level = worldFolder.resolve("level.dat");
        FileProof.requirePlainFile(level);
        CompoundTag root = NbtReadSupport.readWorldData(level);
        MirrorWorldgenCheck.requireSupportedVersion(root);
        if (!(root.get("Data") instanceof CompoundTag data))
            throw new IOException("Missing native level data");
        return packSelection(data);
    }

    static int dataPackFormat() {
        return SharedConstants.getCurrentVersion().packVersion(PackType.SERVER_DATA).major();
    }

    static String[] worldSubdirectories() {
        return new String[] {
#if MC_VERSION >= 260102
                "dimensions/minecraft/overworld/region", "dimensions/minecraft/overworld/entities",
                "dimensions/minecraft/overworld/poi", "dimensions/minecraft/overworld/data/minecraft",
                "dimensions/minecraft/the_nether/region", "dimensions/minecraft/the_nether/entities",
                "dimensions/minecraft/the_nether/poi", "dimensions/minecraft/the_nether/data/minecraft",
                "dimensions/minecraft/the_end/region", "dimensions/minecraft/the_end/entities",
                "dimensions/minecraft/the_end/poi", "dimensions/minecraft/the_end/data/minecraft",
                "players/advancements", "players/data", "players/stats", "data/minecraft", "datapacks",
                "resourcepacks"
#else
                "region", "entities", "poi", "DIM-1/region", "DIM-1/entities", "DIM-1/poi", "DIM1/region",
                "DIM1/entities", "DIM1/poi", "playerdata", "advancements", "stats", "data", "datapacks",
                "resourcepacks"
#endif
        };
    }

    static Path playerDataPath(Path worldFolder, UUID playerId) {
#if MC_VERSION >= 260102
        return worldFolder.resolve("players/data/" + playerId + ".dat");
#else
        return worldFolder.resolve("playerdata/" + playerId + ".dat");
#endif
    }

    static void createInitialWorld(Path worldFolder, String levelName, UUID playerId,
            CompoundTag worldGenSettings, WorldSettingsSnapshot settings) throws Exception {
#if MC_VERSION >= 260102
        var minecraftData = worldFolder.resolve("data/minecraft");
        FileProof.requirePlainPath(worldFolder, worldgenDataPath(worldFolder));
        FileProof.requirePlainPath(worldFolder, minecraftData.resolve("game_rules.dat"));
        FileProof.requirePlainPath(worldFolder, minecraftData.resolve("weather.dat"));
        FileProof.requirePlainPath(worldFolder, minecraftData.resolve("world_clocks.dat"));
        PrimaryLevelData data = createLevelData(levelName, 0, 80, 0, settings);
        writeSavedData(worldgenDataPath(worldFolder), worldGenSettings);
        LevelStorageSource.writeGameRules(data, worldFolder, createGameRules(data.getDataConfiguration()));
        writeSavedData(minecraftData.resolve("weather.dat"), createWeatherData(settings));
        writeSavedData(minecraftData.resolve("world_clocks.dat"),
                WorldClockData.createWorldClocksData(settings.dayTime()));
        writeLevelData(worldFolder.resolve("level.dat"), data, playerId);
#else
        writeLevelData(worldFolder.resolve("level.dat"),
                createLevelData(levelName, 0, 80, 0, worldGenSettings, settings));
#endif
    }

    static void writeSpawnedLevelData(Path worldFolder, String levelName, UUID playerId,
            ResourceKey<Level> spawnDimension, int spawnX, int spawnY, int spawnZ,
            CompoundTag worldGenSettings, WorldSettingsSnapshot settings) throws Exception {
#if MC_VERSION >= 260102
        PrimaryLevelData data = createLevelData(levelName, spawnX, spawnY, spawnZ, settings);
        data.setSpawn(
                LevelData.RespawnData.of(spawnDimension, new BlockPos(spawnX, spawnY, spawnZ), 0.0F, 0.0F));
        writeLevelData(worldFolder.resolve("level.dat"), data, playerId);
#else
        CompoundTag data = createLevelData(levelName, spawnX, spawnY, spawnZ, worldGenSettings, settings);
        data.put("spawn", createSpawnSettings(spawnDimension, spawnX, spawnY, spawnZ));
        data.put("Player", WorldStructureCreator.createPlayerData(spawnDimension, spawnX, spawnY, spawnZ));
        writeLevelData(worldFolder.resolve("level.dat"), data);
#endif
    }

    static void updateOwnedLevelData(Path worldFolder) throws Exception {
#if MC_VERSION >= 260102
        patchEnabledDataPack(worldFolder.resolve("level.dat"));
        Path file = worldgenDataPath(worldFolder);
        CompoundTag root = NbtReadSupport.readWorldData(file);
        root.put("data", MirrorWorldgenCheck.prepareUpdate(root));
        NbtUtils.addCurrentDataVersion(root);
        WorldStructureCreator.writeVerifiedWorldData(file, root);
#else
        Path levelDat = worldFolder.resolve("level.dat");
        CompoundTag root = NbtReadSupport.readWorldData(levelDat);
        CompoundTag data = root.getCompoundOrEmpty("Data");
        data.put("WorldGenSettings", MirrorWorldgenCheck.prepareUpdate(root));
        replacePackSelection(data, true);
        root.put("Data", data);
        WorldStructureCreator.writeVerifiedWorldData(levelDat, root);
#endif
    }

    static WorldSettingsSnapshot captureWorldSettings(ClientLevel world) {
#if MC_VERSION >= 260300
        long dayTime = world.dimensionType()
                               .defaultClock()
                               .map(clock -> world.clockManager().getInstance(clock).totalTicks())
                               .orElse(world.getGameTime());
        return new WorldSettingsSnapshot(world.getGameTime(), dayTime,
#elif MC_VERSION >= 260102
        long dayTime = world.dimensionType()
                               .defaultClock()
                               .map(clock -> world.clockManager().getTotalTicks(clock))
                               .orElse(world.getGameTime());
        return new WorldSettingsSnapshot(world.getGameTime(), dayTime,
#else
        return new WorldSettingsSnapshot(world.getGameTime(), world.getDayTime(),
#endif
                world.getRainLevel(1.0F) > 0.0F, world.getThunderLevel(1.0F) > 0.0F,
                world.getDifficulty().getId());
    }

    static void syncWorldSetting(Path worldFolder, WorldSettingsSnapshot settings,
            WorldStructureCreator.Setting setting) throws Exception {
#if MC_VERSION >= 260102
        switch (setting) {
            case TIME -> {
                patchLevelData(worldFolder, data -> data.putLong("Time", settings.gameTime()));
                writeSavedData(worldFolder.resolve("data/minecraft/world_clocks.dat"),
                        WorldClockData.createWorldClocksData(settings.dayTime()));
            }
            case WEATHER ->
                writeSavedData(
                        worldFolder.resolve("data/minecraft/weather.dat"), createWeatherData(settings));
            case DIFFICULTY ->
                patchLevelData(worldFolder, data -> {
                    CompoundTag difficultySettings = data.getCompoundOrEmpty("difficulty_settings");
                    difficultySettings.putString(
                            "difficulty", Difficulty.byId(settings.difficultyId()).getSerializedName());
                    data.put("difficulty_settings", difficultySettings);
                });
        }
#else
        // In 1.21.11 all settings are stored in level.dat.
        patchLevelData(worldFolder, data -> applyWorldSetting(data, settings, setting));
#endif
    }

#if MC_VERSION >= 260102

    private static PrimaryLevelData createLevelData(
            String levelName, int spawnX, int spawnY, int spawnZ, WorldSettingsSnapshot settings) {
        LevelSettings levelSettings = new LevelSettings(WorldStructureCreator.resolvedLevelName(levelName),
                GameType.CREATIVE,
                new LevelSettings.DifficultySettings(Difficulty.byId(settings.difficultyId()), false, false),
                true, WorldDataConfiguration.DEFAULT);
        PrimaryLevelData data = new PrimaryLevelData(
                levelSettings, PrimaryLevelData.SpecialWorldProperty.NONE, Lifecycle.stable());
        data.setInitialized(true);
        data.setGameTime(settings.gameTime());
        data.setSpawn(
                LevelData.RespawnData.of(Level.OVERWORLD, new BlockPos(spawnX, spawnY, spawnZ), 0.0F, 0.0F));
        return data;
    }

    private static GameRules createGameRules(WorldDataConfiguration configuration) {
        GameRules rules = new GameRules(configuration.enabledFeatures());
        rules.set(GameRules.ADVANCE_TIME, false, null);
        rules.set(GameRules.SPAWN_MOBS, false, null);
        rules.set(GameRules.RANDOM_TICK_SPEED, 0, null);
        return rules;
    }

    private static void writeLevelData(Path file, PrimaryLevelData data, UUID playerId) throws Exception {
        CompoundTag root = new CompoundTag();
        CompoundTag levelData = data.createTag(playerId);
        replacePackSelection(levelData, true);
        root.put("Data", levelData);
        WorldStructureCreator.writeVerifiedWorldData(file, root);
    }

    private static void patchEnabledDataPack(Path levelDat) throws Exception {
        CompoundTag root = NbtReadSupport.readWorldData(levelDat);
        MirrorWorldgenCheck.requireSupportedVersion(root);
        if (!(root.get("Data") instanceof CompoundTag levelData))
            throw new IOException("Missing native level data");
        replacePackSelection(levelData, true);
        WorldStructureCreator.writeVerifiedWorldData(levelDat, root);
    }

    private static void writeSavedData(Path file, CompoundTag data) throws Exception {
        CompoundTag root = new CompoundTag();
        root.put("data", data);
        NbtUtils.addCurrentDataVersion(root);
        WorldStructureCreator.writeVerifiedWorldData(file, root);
    }
#endif

    private static void patchLevelData(Path worldFolder, Consumer<CompoundTag> patch) throws Exception {
        Path levelDat = worldFolder.resolve("level.dat");
        CompoundTag root = NbtReadSupport.readWorldData(levelDat);
        CompoundTag data = root.getCompoundOrEmpty("Data");
        patch.accept(data);
        root.put("Data", data);
        WorldStructureCreator.writeVerifiedWorldData(levelDat, root);
    }

#if MC_VERSION >= 260102
    private static CompoundTag createWeatherData(WorldSettingsSnapshot settings) {
        CompoundTag weather = new CompoundTag();
        weather.putInt("clear_weather_time", settings.raining() ? 0 : 6_000);
        weather.putInt("rain_time", settings.raining() ? 6_000 : 0);
        weather.putInt("thunder_time", settings.thundering() ? 6_000 : 0);
        weather.putBoolean("raining", settings.raining());
        weather.putBoolean("thundering", settings.thundering());
        return weather;
    }

#else
    private static CompoundTag createLevelData(String levelName, int spawnX, int spawnY, int spawnZ,
            CompoundTag worldGenSettings, WorldSettingsSnapshot settings) {
        CompoundTag data = new CompoundTag();
        data.putInt("DataVersion", SharedConstants.getCurrentVersion().dataVersion().version());
        data.putString("LevelName", WorldStructureCreator.resolvedLevelName(levelName));
        data.putLong("RandomSeed", 0L);
        data.putInt("version", 19133);
        data.putBoolean("initialized", true);
        data.putInt("GameType", 1);
        data.putBoolean("allowCommands", true);
        data.putBoolean("hardcore", false);
        data.putByte("Difficulty", (byte) settings.difficultyId());
        data.putBoolean("DifficultyLocked", false);
        data.put("WorldGenSettings", worldGenSettings);
        data.put("DataPacks", createDataPacks());
        data.put("spawn", createSpawnSettings(spawnX, spawnY, spawnZ));
        data.putLong("Time", settings.gameTime());
        data.putLong("DayTime", settings.dayTime());
        applyWeather(data, settings);
        data.putLong("LastPlayed", System.currentTimeMillis());
        data.put("WorldBorder", createWorldBorder());
        data.put("game_rules", createGameRules());
        data.put("Player", WorldStructureCreator.createPlayerData(spawnX, spawnY, spawnZ));
        return data;
    }

    private static void applyWorldSetting(
            CompoundTag data, WorldSettingsSnapshot settings, WorldStructureCreator.Setting setting) {
        switch (setting) {
            case TIME -> {
                data.putLong("Time", settings.gameTime());
                data.putLong("DayTime", settings.dayTime());
            }
            case WEATHER -> applyWeather(data, settings);
            case DIFFICULTY -> data.putByte("Difficulty", (byte) settings.difficultyId());
        }
    }

    private static void applyWeather(CompoundTag data, WorldSettingsSnapshot settings) {
        data.putInt("clearWeatherTime", settings.raining() ? 0 : 6_000);
        data.putInt("rainTime", settings.raining() ? 6_000 : 0);
        data.putBoolean("raining", settings.raining());
        data.putInt("thunderTime", settings.thundering() ? 6_000 : 0);
        data.putBoolean("thundering", settings.thundering());
    }

    private static void writeLevelData(Path file, CompoundTag data) throws Exception {
        CompoundTag root = new CompoundTag();
        root.put("Data", data);
        WorldStructureCreator.writeVerifiedWorldData(file, root);
    }

    private static CompoundTag createDataPacks() {
        CompoundTag packs = new CompoundTag();
        ListTag enabled = new ListTag();
        enabled.add(StringTag.valueOf(MirrorWorldgenAssets.PACK_ID));
        packs.put("Enabled", enabled);
        packs.put("Disabled", new ListTag());
        return packs;
    }

    private static CompoundTag createSpawnSettings(int x, int y, int z) {
        return createSpawnSettings(Level.OVERWORLD, x, y, z);
    }

    private static CompoundTag createSpawnSettings(ResourceKey<Level> dimension, int x, int y, int z) {
        CompoundTag spawn = new CompoundTag();
        spawn.putString("dimension", dimension.identifier().toString());
        spawn.putFloat("pitch", 0.0F);
        spawn.putFloat("yaw", 0.0F);
        spawn.put("pos", new IntArrayTag(new int[] {x, y, z}));
        return spawn;
    }

    private static CompoundTag createWorldBorder() {
        CompoundTag border = new CompoundTag();
        border.putDouble("BorderCenterX", 0.0D);
        border.putDouble("BorderCenterZ", 0.0D);
        border.putDouble("BorderSize", 5.9999968E7D);
        border.putDouble("BorderSizeLerpTarget", 5.9999968E7D);
        border.putLong("BorderSizeLerpTime", 0L);
        border.putDouble("BorderSafeZone", 5.0D);
        border.putDouble("BorderDamagePerBlock", 0.2D);
        border.putInt("BorderWarningBlocks", 5);
        border.putInt("BorderWarningTime", 15);
        return border;
    }

    private static CompoundTag createGameRules() {
        CompoundTag rules = new CompoundTag();
        rules.putString("doDaylightCycle", "false");
        rules.putString("doMobSpawning", "false");
        rules.putString("randomTickSpeed", "0");
        return rules;
    }
#endif
}
