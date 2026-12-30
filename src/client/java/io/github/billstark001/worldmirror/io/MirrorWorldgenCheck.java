package io.github.billstark001.worldmirror.io;

import io.github.billstark001.worldmirror.legacy.LegacyWorldgen;
import io.github.billstark001.worldmirror.util.FileProof;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Bounded, read-only generator checks; cached entries never retain world NBT trees. */
public final class MirrorWorldgenCheck {
    public enum State { CURRENT, LEGACY, FUTURE, UNRECOGNIZED, UNREADABLE }
    public record Result(State state, String problem) {}
    private record Cached(FileProof.Version version, Result result) {}
    private static final int MAX_ENTRIES = 128;
    private static final Map<Path, Cached> CACHE = new LinkedHashMap<>(16, 0.75F, true);
    private static final Object[] LOCKS = new Object[32];
    static {
        Arrays.setAll(LOCKS, ignored -> new Object());
    }

    private static final class FutureData extends IOException {}

    private MirrorWorldgenCheck() {}

    public static Result inspect(Path world) {
        return inspect(world, false);
    }

    /** A migration must inspect the bytes again after acquiring its native world lease. */
    public static Result inspectFresh(Path world) {
        // A newer client can rewrite level.dat without touching the separate generator file.
        // Keep this check outside the cache keyed by the generator file alone.
        if (!world.resolve("level.dat").equals(WorldStructureApi.worldgenDataPath(world))) {
            try {
                WorldStructureApi.readPackSelection(world);
            } catch (FutureData future) {
                return new Result(State.FUTURE, "worldgen_future_data_version");
            } catch (IOException | RuntimeException invalid) {
                return new Result(State.UNREADABLE, "level_data_unreadable");
            }
        }
        return inspect(world, true);
    }

    private static Result inspect(Path world, boolean fresh) {
        Path file = WorldStructureApi.worldgenDataPath(world).toAbsolutePath().normalize();
        synchronized (LOCKS[Math.floorMod(file.hashCode(), LOCKS.length)]) {
            try {
                FileProof.requirePlainPath(world, file);
                FileProof.Version before = FileProof.version(file);
                if (!fresh) {
                    Cached cached = cached(file);
                    if (cached != null && cached.version().equals(before))
                        return cached.result();
                }
                Result result;
                try {
                    result = classify(readSettings(file));
                } catch (FutureData future) {
                    result = new Result(State.FUTURE, "worldgen_future_data_version");
                }
                if (!before.equals(FileProof.version(file))) {
                    return new Result(State.UNREADABLE, "worldgen_changed_during_read");
                }
                synchronized (CACHE) {
                    CACHE.put(file, new Cached(before, result));
                    while (CACHE.size() > MAX_ENTRIES) CACHE.remove(CACHE.keySet().iterator().next());
                }
                return result;
            } catch (IOException | RuntimeException failure) {
                io.github.billstark001.worldmirror.util.WMLogger.warnRateLimited("worldgen-read-" + file,
                        30_000L, "Cannot inspect mirror world generation: " + file, failure);
                return new Result(State.UNREADABLE, "worldgen_unreadable");
            }
        }
    }

    private static Cached cached(Path file) {
        synchronized (CACHE) {
            return CACHE.get(file);
        }
    }

    private static CompoundTag readSettings(Path file) throws IOException {
        return extractSettings(NbtReadSupport.readWorldData(file));
    }

    private static CompoundTag extractSettings(CompoundTag root) throws IOException {
        requireSupportedVersion(root);
        CompoundTag settings = WorldStructureApi.worldgenData(root);
        if (settings == null)
            throw new IOException("Missing world generation settings");
        return settings;
    }

    /** Applies to both the level.dat and saved-data wrappers touched by a generator repair. */
    static void requireSupportedVersion(CompoundTag root) throws IOException {
        checkVersionTag(root);
        checkVersionTag(root.getCompoundOrEmpty("Data"));
    }

    private static void checkVersionTag(CompoundTag tag) throws IOException {
        if (!tag.contains("DataVersion"))
            return;
        if (!(tag.get("DataVersion") instanceof IntTag version) || version.value() < 0)
            throw new IOException("Malformed native DataVersion");
        if (version.value() > net.minecraft.SharedConstants.getCurrentVersion().dataVersion().version())
            throw new FutureData();
    }

    private static Result classify(CompoundTag settings) {
        if (!(settings.get("dimensions") instanceof CompoundTag dimensions)) {
            return new Result(State.UNREADABLE, "worldgen_dimensions_missing");
        }
        boolean outdated = false;
        for (var definition : MirrorWorldgenDefinition.DIMENSIONS) {
            String id = definition.dimensionType();
            if (!(dimensions.get(id) instanceof CompoundTag dimension)
                    || !id.equals(dimension.getStringOr("type", ""))
                    || !(dimension.get("generator") instanceof CompoundTag generator)) {
                return new Result(State.UNRECOGNIZED, "worldgen_unrecognized_dimension:" + id);
            }
            if (LegacyWorldgen.hasObsoleteAirBlock(generator, definition)) {
                outdated = true;
                continue;
            }
            if (decodes(generator, definition.biome()))
                continue;
            if (LegacyWorldgen.recognizes(generator, definition)) {
                outdated = true;
            } else {
                return new Result(State.UNRECOGNIZED, "worldgen_unrecognized_generator:" + id);
            }
        }
        return new Result(outdated ? State.LEGACY : State.CURRENT, null);
    }

    private static boolean decodes(CompoundTag generator, String biome) {
        if (!"minecraft:noise".equals(generator.getStringOr("type", ""))
                || !(generator.get("biome_source") instanceof CompoundTag source)
                || !"minecraft:fixed".equals(source.getStringOr("type", ""))
                || !biome.equals(source.getStringOr("biome", ""))
                || !(generator.get("settings") instanceof CompoundTag settings))
            return false;
        return NoiseGeneratorSettings.DIRECT_CODEC.parse(NbtOps.INSTANCE, settings).isSuccess();
    }

    /** Replaces only recognized obsolete generators, retaining other dimensions and world options. */
    static CompoundTag prepareUpdate(CompoundTag root) throws IOException {
        CompoundTag settings = extractSettings(root);
        Result result = classify(settings);
        if (result.state() != State.CURRENT && result.state() != State.LEGACY) {
            throw new IOException("Refusing to replace unknown world generation: " + result.problem());
        }
        if (result.state() == State.CURRENT)
            return settings;
        LegacyWorldgen.upgrade(
                settings, WorldStructureCreator.createMirrorWorldGenSettings(), MirrorWorldgenCheck::decodes);
        if (classify(settings).state() != State.CURRENT)
            throw new IOException("Invalid replacement world generation");
        return settings;
    }
}
