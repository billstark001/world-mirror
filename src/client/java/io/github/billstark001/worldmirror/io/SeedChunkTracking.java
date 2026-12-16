package io.github.billstark001.worldmirror.io;

import io.github.billstark001.worldmirror.format.CaptureReceipt;

import com.mojang.serialization.Codec;
import io.github.billstark001.worldmirror.download.ChunkDatabase;
import io.github.billstark001.worldmirror.download.WorldMetadata;
import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.format.SeedTerrainDigest;
import io.github.billstark001.worldmirror.util.WMLogger;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentTarget;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Integrated server provenance and the derived index of durably saved seed terrain. */
public final class SeedChunkTracking {
    private record Session(MinecraftServer server, Path worldFolder, String sourceId, UUID epoch,
            boolean blendTerrain, Set<TrackedChunk> hidden, Set<TrackedChunk> ownedBlending) {}

    private record TrackedChunk(ResourceKey<Level> dimension, ChunkPos pos) {}

    private static AttachmentType<SeedChunkProvenance.Entry> PROVENANCE;
    private static AttachmentType<Boolean> ABSENT;
    private static AttachmentType<Boolean> FRESH;
    private static AttachmentType<Boolean> POSTPROCESSING;
    private static AttachmentType<String> BLENDING;
    private static AttachmentType<CompoundTag> CAPTURE_RECEIPT;

    private static volatile Session current;

    private SeedChunkTracking() {}

    /** Attachment registration belongs to the explicit Fabric client initialization lifecycle. */
    private static void registerAttachments() {
        PROVENANCE = AttachmentRegistry.<SeedChunkProvenance.Entry>builder()
                             .persistent(SeedChunkProvenance.CODEC)
                             .buildAndRegister(Identifier.parse(SeedTerrainDigest.ATTACHMENT));
        ABSENT = AttachmentRegistry.<Boolean>builder().buildAndRegister(
                Identifier.fromNamespaceAndPath("worldmirror", "seed_origin_absent"));
        FRESH = AttachmentRegistry.<Boolean>builder().buildAndRegister(
                Identifier.fromNamespaceAndPath("worldmirror", "seed_awaiting_postprocess"));
        POSTPROCESSING = AttachmentRegistry.<Boolean>builder().buildAndRegister(
                Identifier.fromNamespaceAndPath("worldmirror", "seed_postprocessing"));
        BLENDING = AttachmentRegistry.<String>builder()
                           .persistent(Codec.STRING)
                           .buildAndRegister(Identifier.parse(SeedTerrainDigest.BLENDING_ATTACHMENT));
        CAPTURE_RECEIPT = AttachmentRegistry.<CompoundTag>builder()
                                  .persistent(CompoundTag.CODEC)
                                  .buildAndRegister(Identifier.parse(CaptureReceipt.ATTACHMENT));
    }

    public static void register() {
        registerAttachments();
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            Path folder = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
            var metadata = WorldMetadata.loadIfPresent(folder).orElse(null);
            if (metadata == null)
                return;
            UUID epoch = null;
            if (metadata.generation.mode() == WorldMetadata.GenerationMode.SEEDED) {
                try {
                    if (WorldStructureCreator.matchesSeededGeneration(
                                folder, metadata.generation.settingsDigest())) {
                        epoch = metadata.generation.seedEpoch();
                        WMLogger.info("Verified seed terrain tracking started world=" + folder);
                    } else {
                        WMLogger.warn("Seed terrain tracking disabled because the generator settings changed"
                                + " world=" + folder);
                    }
                } catch (IOException | RuntimeException failure) {
                    WMLogger.warn("Seed terrain tracking disabled because the generator could not be verified"
                                    + " world=" + folder,
                            failure);
                }
            }
            current =
                    new Session(server, folder, metadata.sourceId, epoch, metadata.generation.blendTerrain(),
                            ConcurrentHashMap.newKeySet(), ConcurrentHashMap.newKeySet());
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            var session = current;
            if (session != null && session.server() == server)
                current = null;
        });
        ServerChunkEvents.CHUNK_GENERATE.register(SeedChunkTracking::generated);
#if MC_VERSION >= 260102
        ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> loaded(level, chunk));
#else
        ServerChunkEvents.CHUNK_LOAD.register(SeedChunkTracking::loaded);
#endif
        ServerChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
            var session = current;
            if (session != null && session.server() == level.getServer()) {
                var key = new TrackedChunk(level.dimension(), chunk.getPos());
                session.hidden().remove(key);
                session.ownedBlending().remove(key);
            }
        });
    }

    public static boolean tracks(ServerLevel level) {
        var session = current;
        return session != null && session.server() == level.getServer();
    }

    /** A persisted receipt still needs its original payload for index recovery. */
    public static boolean canCleanSavedBlockEntities(ServerLevel level, LevelChunk chunk) {
        return tracks(level) && !((AttachmentTarget) chunk).hasAttached(CAPTURE_RECEIPT);
    }

    public static boolean recordsFreshGeneration(ServerLevel level) {
        var session = current;
        return session != null && session.epoch() != null && session.server() == level.getServer();
    }

    /** Native DataFixer blending markers can reappear when older chunks are loaded in a seeded mirror. */
    public static boolean disablesTerrainBlending(ServerLevel level) {
        var session = current;
        return session != null && session.epoch() != null && session.server() == level.getServer()
                && level.dimension().equals(Level.OVERWORLD) && !session.blendTerrain();
    }

    public static void markAbsent(ChunkAccess chunk) {
        ((AttachmentTarget) chunk).setAttached(ABSENT, true);
    }

    private static void generated(ServerLevel level, LevelChunk chunk) {
        var session = current;
        var attachments = (AttachmentTarget) chunk;
        if (session == null || session.epoch() == null || session.server() != level.getServer()
                || attachments.removeAttached(ABSENT) == null)
            return;
        if (recordBaseline(level, chunk, session, session.epoch()))
            attachments.setAttached(FRESH, true);
    }

    private static boolean recordBaseline(ServerLevel level, LevelChunk chunk, Session session, UUID epoch) {
        try {
            int version = SharedConstants.getCurrentVersion().dataVersion().version();
            var entry = SeedChunkProvenance.baseline(
                    SerializableChunkData.copyOf(level, chunk).write(), epoch, version);
            var attachments = (AttachmentTarget) chunk;
            attachments.setAttached(PROVENANCE, entry);
            session.hidden().add(new TrackedChunk(level.dimension(), chunk.getPos()));
            return true;
        } catch (RuntimeException failure) {
            WMLogger.warnRateLimited("seed-chunk-baseline", 30_000L,
                    "Could not verify generated chunk baseline " + chunk.getPos(), failure);
            return false;
        }
    }

    private static void loaded(ServerLevel level, LevelChunk chunk) {
        var session = current;
        if (session == null || session.server() != level.getServer())
            return;
        var attachments = (AttachmentTarget) chunk;
        var key = new TrackedChunk(level.dimension(), chunk.getPos());
        if (attachments.hasAttached(BLENDING))
            session.ownedBlending().add(key);
        var entry = attachments.getAttached(PROVENANCE);
        if (entry == null || entry.edited())
            return;
        if (matches(level, chunk, entry))
            session.hidden().add(key);
        else
            changed(chunk);
    }

    public static boolean beforePostprocess(ServerLevel level, LevelChunk chunk) {
        var target = (AttachmentTarget) chunk;
        if (target.removeAttached(FRESH) == null)
            return false;
        var entry = target.getAttached(PROVENANCE);
        if (entry != null && matches(level, chunk, entry)) {
            target.setAttached(POSTPROCESSING, true);
            return true;
        }
        changed(chunk);
        return false;
    }

    public static void afterPostprocess(ServerLevel level, LevelChunk chunk, boolean completed) {
        var target = (AttachmentTarget) chunk;
        target.removeAttached(POSTPROCESSING);
        var entry = target.getAttached(PROVENANCE);
        var session = current;
        if (!completed || entry == null || session == null || session.server() != level.getServer()
                || !recordBaseline(level, chunk, session, entry.epoch()))
            changed(chunk);
    }

    private static boolean matches(ServerLevel level, ChunkAccess chunk, SeedChunkProvenance.Entry entry) {
        try {
            return SeedChunkProvenance.isUnmodified(
                    SerializableChunkData.copyOf(level, chunk).write(), entry);
        } catch (RuntimeException failure) {
            WMLogger.warnRateLimited("seed-chunk-verification", 30_000L,
                    "Could not verify seed terrain at " + chunk.getPos(), failure);
            return false;
        }
    }

    public static void changed(LevelChunk chunk) {
        var session = current;
        if (!(chunk.getLevel() instanceof ServerLevel level) || session == null
                || session.server() != level.getServer())
            return;
        var attachments = (AttachmentTarget) chunk;
        var entry = attachments.getAttached(PROVENANCE);
        if (entry != null && !entry.edited() && !attachments.hasAttached(POSTPROCESSING)) {
            attachments.setAttached(PROVENANCE, entry.markEdited());
            attachments.removeAttached(FRESH);
            session.hidden().remove(new TrackedChunk(level.dimension(), chunk.getPos()));
        }
    }

    /** Suppresses passive capture of seed terrain but allows chunks promoted by server edits. */
    public static boolean hidden(ClientLevel level, ChunkAccess chunk) {
        return hidden(level, chunk.getPos());
    }

    public static boolean hidden(ClientLevel level, ChunkPos pos) {
        var session = clientSession(level);
        return session != null && session.hidden().contains(new TrackedChunk(level.dimension(), pos));
    }

    /** Owned blending metadata is scoped to the source world. */
    public static void stripCaptured(ClientLevel level, ChunkAccess source, CompoundTag captured) {
        var session = clientSession(level);
        if (session != null
                && session.ownedBlending().contains(new TrackedChunk(level.dimension(), source.getPos())))
            captured.remove(SeedTerrainDigest.BLENDING_DATA);
        SeedChunkProvenance.strip(captured);
    }

    private static Session clientSession(ClientLevel level) {
        var session = current;
        if (session == null)
            return null;
        var client = Minecraft.getInstance();
        return level == client.level && session.server() == client.getSingleplayerServer() ? session : null;
    }

    /** Reconciles the last native read or write per position after successful storage flush. */
    public static final class IndexWrites {
        @FunctionalInterface
        public interface SavedChunkReader {
            CompoundTag read(ChunkPos pos) throws IOException;
        }

        @FunctionalInterface
        private interface SavedVerification {
            void verify(Set<ChunkPos> generated, Set<ChunkPos> other) throws IOException;
        }

        private final Path folder;
        private final Set<ChunkPos> pending = new HashSet<>();
        private final Set<ChunkPos> uncertainWrites = new HashSet<>();
        private Session pendingOwner;

        public IndexWrites(Path folder) {
            this.folder = folder.toAbsolutePath().normalize();
        }

        /** A successful read must not clear uncertainty left by an incomplete native write. */
        public void observedRead(ResourceKey<Level> dimension, ChunkPos pos) {
            track(dimension, pos);
        }

        public void beforeWrite(ResourceKey<Level> dimension, ChunkPos pos) {
            if (track(dimension, pos))
                uncertainWrites.add(pos);
        }

        public void written(ResourceKey<Level> dimension, ChunkPos pos) {
            if (track(dimension, pos))
                uncertainWrites.remove(pos);
        }

        private boolean track(ResourceKey<Level> dimension, ChunkPos pos) {
            var session = owner(dimension);
            if (session == null || SharedConstants.DEBUG_DONT_SAVE_WORLD)
                return false;
            if (pendingOwner == null)
                pendingOwner = session;
            pending.add(pos);
            return true;
        }

        /** Native flush forces bytes before close pads the final sector; read through that open storage. */
        public void flushed(ResourceKey<Level> dimension, SavedChunkReader reader) {
            var positions = new HashSet<>(pending);
            positions.removeAll(uncertainWrites);
            reconcile(dimension, (generated, other) -> verifySaved(reader, positions, generated, other));
        }

        /** Native close has padded and forced each file; verify through fresh strict offline readers. */
        public void closed(ResourceKey<Level> dimension) {
            reconcile(dimension, this::verifyClosed);
        }

        private void reconcile(ResourceKey<Level> dimension, SavedVerification verification) {
            var session = owner(dimension);
            if (session == null || session != pendingOwner) {
                pending.clear();
                uncertainWrites.clear();
                return;
            }
            if (pending.isEmpty())
                return;
            var generated = new HashSet<ChunkPos>();
            var other = new HashSet<ChunkPos>();
            try {
                verification.verify(generated, other);
                if (owner(dimension) != session) {
                    pending.clear();
                    uncertainWrites.clear();
                    return;
                }
                if (generated.isEmpty() && other.isEmpty())
                    return;
                try (var db = ChunkDatabase.open(session.worldFolder(), session.sourceId())) {
                    var id = dimension.identifier().toString();
                    db.recordSeedGeneratedIfMissing(id, generated);
                    db.removeSeedGenerated(id, other);
                }
                pending.removeAll(generated);
                pending.removeAll(other);
                uncertainWrites.removeAll(generated);
                uncertainWrites.removeAll(other);
            } catch (IOException | SQLException | RuntimeException failure) {
                WMLogger.warnRateLimited("seed-chunk-index:" + folder, 30_000L,
                        "Could not verify the saved seed terrain index for " + folder, failure);
            }
        }

        private static void verifySaved(SavedChunkReader reader, Set<ChunkPos> positions,
                Set<ChunkPos> generated, Set<ChunkPos> other) throws IOException {
            for (var pos : positions) {
                var nbt = reader.read(pos);
                if (nbt != null)
                    TerrainChunkNbt.requireCoordinates(nbt, pos);
                var entry = nbt == null ? null : SeedChunkProvenance.read(nbt);
                (entry != null && SeedChunkProvenance.isUnmodified(nbt, entry) ? generated : other).add(pos);
            }
        }

        private void verifyClosed(Set<ChunkPos> generated, Set<ChunkPos> other) throws IOException {
            Map<AnvilReader.RegionCoordinates, Set<ChunkPos>> regions = new HashMap<>();
            for (var pos : pending)
                regions.computeIfAbsent(new AnvilReader.RegionCoordinates(pos.getRegionX(), pos.getRegionZ()),
                               ignored -> new HashSet<>())
                        .add(pos);
            for (var region : regions.entrySet()) {
                var coordinate = region.getKey();
                var file = folder.resolve("r." + coordinate.x() + "." + coordinate.z() + ".mca");
                try (var reader = AnvilReader.open(file, coordinate.x(), coordinate.z())) {
                    verifySaved(reader::read, region.getValue(), generated, other);
                }
            }
        }

        private Session owner(ResourceKey<Level> dimension) {
            var session = current;
            if (session == null || (pendingOwner != null && pendingOwner != session))
                return null;
            try {
                return WorldSaveLayout.regionDirectory(session.worldFolder(), dimension).equals(folder)
                        ? session
                        : null;
            } catch (RuntimeException unsupportedLayout) {
                WMLogger.warnRateLimited("seed-chunk-layout:" + folder, 30_000L,
                        "Could not identify seed chunk storage in " + folder, unsupportedLayout);
                return null;
            }
        }
    }
}
