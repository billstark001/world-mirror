package io.github.billstark001.worldmirror.io;

import io.github.billstark001.worldmirror.download.ChunkDatabase;
import io.github.billstark001.worldmirror.download.ChunkIndexFixtures;
import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.format.SeedTerrainDigest;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SeedChunkStorageReadTest {
    private static ChunkPos POS;
    private static final String SOURCE = "local:native-save-test";
    private static final String DIMENSION = "minecraft:overworld";
    @TempDir Path world;
    private Object previousSession;
    private Field currentSession;
    private Path folder;
    private SeedChunkTracking.IndexWrites writes;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        POS = new ChunkPos(0, 0);
    }

    @BeforeEach
    void activateIsolatedSession() throws Exception {
        ChunkIndexFixtures.create(world, SOURCE);
        folder = WorldSaveLayout.regionDirectory(world, Level.OVERWORLD);
        var sessionType = Class.forName(SeedChunkTracking.class.getName() + "$Session");
        var constructor = sessionType.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        currentSession = SeedChunkTracking.class.getDeclaredField("current");
        currentSession.setAccessible(true);
        previousSession = currentSession.get(null);
        currentSession.set(null,
                constructor.newInstance(null, world.toAbsolutePath().normalize(), SOURCE, UUID.randomUUID(),
                        false, new HashSet<>(), new HashSet<>()));
        writes = new SeedChunkTracking.IndexWrites(folder);
    }

    @AfterEach
    void restoreSession() throws Exception {
        if (currentSession != null)
            currentSession.set(null, previousSession);
    }

    @Test
    void nativeFlushReadsForcedPayloadBeforeClosePadsItsFinalSector() throws Exception {
        var expected = generated(POS);
        try (var storage = storage()) {
            write(storage, POS, expected);
            writes.beforeWrite(Level.OVERWORLD, POS);
            writes.written(Level.OVERWORLD, POS);
            storage.flush();
            assertNotEquals(0L, Files.size(region()) % 4096,
                    "The fixture must exercise vanilla's unpadded open region");
            assertThrows(IOException.class, () -> AnvilReader.readChunk(region(), POS));
            Set<ChunkPos> read = new HashSet<>();
            writes.flushed(Level.OVERWORLD, pos -> {
                read.add(pos);
                writes.observedRead(Level.OVERWORLD, pos);
                return storage.read(pos);
            });
            assertEquals(Set.of(POS), read);
            assertEquals(expected, storage.read(POS));
            storage.read(POS).putString("fixture", "mutated detached result");
            assertEquals(expected, storage.read(POS));
            assertSeedRow(POS);
        }
        assertEquals(0L, Files.size(region()) % 4096);
        assertEquals(expected, AnvilReader.readChunk(region(), POS));
        writes.closed(Level.OVERWORLD);
        assertSeedRow(POS);
    }

    @Test
    void failedLaterWriteWaitsForClosedHeaderWhileReadOnlyChunksStillRepairOnFlush() throws Exception {
        var failed = new ChunkPos(1, 0);
        var readOnly = new ChunkPos(2, 0);
        try (var storage = storage()) {
            for (var pos : Set.of(POS, failed, readOnly)) write(storage, pos, generated(pos));
            storage.flush();
            writes.beforeWrite(Level.OVERWORLD, POS);
            writes.written(Level.OVERWORLD, POS);
            writes.beforeWrite(Level.OVERWORLD, failed);
            writes.written(Level.OVERWORLD, failed);
            writes.beforeWrite(Level.OVERWORLD, failed); // Native failure: no matching RETURN.
            writes.observedRead(Level.OVERWORLD, failed); // A cached-header read cannot clear that failure.
            writes.observedRead(Level.OVERWORLD, readOnly);
            Set<ChunkPos> read = new HashSet<>();
            writes.flushed(Level.OVERWORLD, pos -> {
                read.add(pos);
                writes.observedRead(Level.OVERWORLD, pos);
                return storage.read(pos);
            });
            assertEquals(Set.of(POS, readOnly), read);
            assertSeedRow(POS);
            assertMissing(failed);
            assertSeedRow(readOnly);
        }
        writes.closed(Level.OVERWORLD);
        assertSeedRow(failed);
        assertSeedRow(readOnly);
    }

    @Test
    void failedNativeReadRetainsItsPendingSuccessfulWriteForRetry() throws Exception {
        try (var storage = storage()) {
            write(storage, POS, generated(POS));
            storage.flush();
            writes.beforeWrite(Level.OVERWORLD, POS);
            writes.written(Level.OVERWORLD, POS);
            writes.flushed(Level.OVERWORLD, pos -> { throw new IOException("read failed"); });
            assertMissing(POS);
            writes.flushed(Level.OVERWORLD, storage::read);
            assertSeedRow(POS);
        }
    }

    @Test
    void sessionChangeDuringPhysicalVerificationCannotPublishTheOldSessionsIndex() throws Exception {
        try (var storage = storage()) {
            write(storage, POS, generated(POS));
            storage.flush();
            writes.beforeWrite(Level.OVERWORLD, POS);
            writes.written(Level.OVERWORLD, POS);
            writes.flushed(Level.OVERWORLD, pos -> {
                try {
                    currentSession.set(null, null);
                } catch (IllegalAccessException failure) {
                    throw new IOException(failure);
                }
                return storage.read(pos);
            });
            assertMissing(POS);
        }
    }

    private RegionFileStorage storage() throws Exception {
        Files.createDirectories(folder);
        var constructor = RegionFileStorage.class.getDeclaredConstructor(
                RegionStorageInfo.class, Path.class, boolean.class);
        constructor.setAccessible(true);
        return constructor.newInstance(
                new RegionStorageInfo("test", Level.OVERWORLD, "chunk"), folder, false);
    }

    private static void write(RegionFileStorage storage, ChunkPos pos, CompoundTag nbt) throws Exception {
        var method = RegionFileStorage.class.getDeclaredMethod("write", ChunkPos.class, CompoundTag.class);
        method.setAccessible(true);
        try {
            method.invoke(storage, pos, nbt);
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof Exception cause)
                throw cause;
            throw failure;
        }
    }

    private static CompoundTag generated(ChunkPos pos) {
        var chunk = new CompoundTag();
        int version = SharedConstants.getCurrentVersion().dataVersion().version();
        chunk.putInt("DataVersion", version);
        chunk.putInt("xPos", pos.getMinBlockX() >> 4);
        chunk.putInt("zPos", pos.getMinBlockZ() >> 4);
        chunk.put("sections", new ListTag());
        chunk.put("block_entities", new ListTag());
        var entry = SeedChunkProvenance.baseline(chunk, UUID.randomUUID(), version);
        var attachments = new CompoundTag();
        attachments.put(SeedTerrainDigest.ATTACHMENT,
                SeedChunkProvenance.CODEC.encodeStart(NbtOps.INSTANCE, entry).getOrThrow());
        chunk.put(MirrorFormat.ATTACHMENTS, attachments);
        return chunk;
    }

    private void assertSeedRow(ChunkPos pos) throws Exception {
        try (var db = ChunkDatabase.open(world, SOURCE)) {
            assertEquals("seed_generated", db.queryChunk(DIMENSION, pos).updateSource());
        }
    }

    private void assertMissing(ChunkPos pos) throws Exception {
        try (var db = ChunkDatabase.open(world, SOURCE)) {
            assertNull(db.queryChunk(DIMENSION, pos));
        }
    }

    private Path region() {
        return folder.resolve("r.0.0.mca");
    }
}
