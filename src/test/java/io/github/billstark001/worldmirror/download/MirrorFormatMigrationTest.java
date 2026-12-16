package io.github.billstark001.worldmirror.download;

import com.google.gson.JsonParser;
import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.io.MirrorWorldgenAssets;
import io.github.billstark001.worldmirror.io.WorldSettingsSnapshot;
import io.github.billstark001.worldmirror.io.WorldStructureCreator;
import io.github.billstark001.worldmirror.legacy.LegacySchemaTwoMetadata;
import io.github.billstark001.worldmirror.util.FileProof;
import io.github.billstark001.worldmirror.util.JsonSupport;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.*;

class MirrorFormatMigrationTest {
    private static final String SOURCE = "server:format-test";

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void migratesMetadataAndIndexTogetherAndBacksUpBoth(@TempDir Path world) throws Exception {
        legacyWorld(world, false);
        legacyIndex(world);
        String level = FileProof.sha256(world.resolve("level.dat"));
        var plan = MirrorMigrationCoordinator.inspect(world);
        assertEquals(MirrorMigrationPlan.State.OUTDATED, plan.state());
        assertTrue(plan.formatMigration());
        var result = MirrorMigrationCoordinator.migrateApproved(world);
        assertTrue(result.success(), result.failure());
        assertEquals(MirrorMigrationPlan.State.CURRENT, MirrorMigrationCoordinator.inspect(world).state());
        assertEquals(3, WorldMetadata.loadIfPresent(world).orElseThrow().metadataSchema);
        assertEquals(1, ChunkDatabase.schemaVersionReadOnly(world));
        var row = ChunkDatabase.queryAllReadOnly(world, SOURCE, "minecraft:overworld").getFirst();
        assertEquals("player", row.updateSource());
        assertEquals(17L, row.updateTime());
        assertNull(row.editRevision());
        assertNull(row.payloadDigest());
        assertNull(row.completedAt());
        assertNull(row.baseOrigin());
        assertNull(row.baseDigest());
        assertEquals(level, FileProof.sha256(world.resolve("level.dat")));
        try (var backup = new ZipFile(result.backup().toFile())) {
            assertNotNull(backup.getEntry(MirrorFormat.METADATA_FILE));
            assertNotNull(backup.getEntry(MirrorFormat.DATABASE_FILE));
        }
        assertFalse(MirrorMigrationCoordinator.migrateApproved(world).changed());
    }

    @Test
    void upgradesSeededMetadataBeforeTheSeededFastPath(@TempDir Path world) throws Exception {
        legacyWorld(world, true);
        var before = LegacySchemaTwoMetadata.read(world);
        assertEquals(MirrorMigrationPlan.State.OUTDATED, MirrorMigrationCoordinator.inspect(world).state());
        var result = MirrorMigrationCoordinator.migrateApproved(world);
        assertTrue(result.success(), result.failure());
        var after = WorldMetadata.loadIfPresent(world).orElseThrow();
        assertEquals(before.generation, after.generation);
        assertEquals(WorldMetadata.GenerationMode.SEEDED, after.generation.mode());
        assertEquals(1, ChunkDatabase.schemaVersionReadOnly(world));
        assertEquals(MirrorMigrationPlan.State.CURRENT, MirrorMigrationCoordinator.inspect(world).state());
    }

    @Test
    void currentMetadataWithMissingIndexRequiresRecovery(@TempDir Path world) throws Exception {
        var metadata = legacyWorld(world, false);
        assertTrue(metadata.save(world));
        assertEquals(MirrorMigrationPlan.State.UNREADABLE, MirrorMigrationCoordinator.inspect(world).state());
        assertFalse(MirrorMigrationCoordinator.migrateApproved(world).success());
        assertFalse(Files.exists(world.resolve(MirrorFormat.DATABASE_FILE)));
    }

    @Test
    void rejectsAnIndexChangedAfterTheConsistentBackup(@TempDir Path world) throws Exception {
        legacyWorld(world, false);
        legacyIndex(world);
        String metadata = Files.readString(world.resolve(MirrorFormat.METADATA_FILE));
        var result = MirrorMigrationCoordinator.migrateApproved(world, (phase, completed, total) -> {
            if (phase == MirrorMigrationCoordinator.Phase.BACKING_UP && completed == total) {
                try (var connection = ChunkDatabase.openWritableConnection(world);
                        var sql = connection.createStatement()) {
                    sql.execute("UPDATE chunks SET update_time=99");
                } catch (java.sql.SQLException failure) {
                    throw new AssertionError(failure);
                }
            }
        });
        assertFalse(result.success());
        assertEquals(metadata, Files.readString(world.resolve(MirrorFormat.METADATA_FILE)));
        assertEquals(0, ChunkDatabase.schemaVersionReadOnly(world));
        try (var connection = ChunkDatabase.openWritableConnection(world);
                var sql = connection.createStatement();
                var rows = sql.executeQuery("SELECT update_time FROM chunks")) {
            assertTrue(rows.next());
            assertEquals(99, rows.getLong(1));
        }
    }

    @Test
    void neverRepairsMalformedLegacyIndexesByRecreatingThem(@TempDir Path world) throws Exception {
        legacyWorld(world, false);
        try (var connection = ChunkDatabase.openWritableConnection(world);
                var sql = connection.createStatement()) {
            sql.execute("CREATE TABLE unrelated(value TEXT)");
            sql.execute("INSERT INTO unrelated VALUES('retain')");
        }
        String metadata = Files.readString(world.resolve(MirrorFormat.METADATA_FILE));
        assertFalse(MirrorMigrationCoordinator.migrateApproved(world).success());
        assertEquals(metadata, Files.readString(world.resolve(MirrorFormat.METADATA_FILE)));
        assertEquals(0, ChunkDatabase.schemaVersionReadOnly(world));
    }

    private static WorldMetadata legacyWorld(Path world, boolean seeded) throws Exception {
        assertTrue(WorldStructureCreator.createVoidWorld(world, "format", WorldSettingsSnapshot.defaults()));
        var metadata = WorldMetadata.create(
                "mirror:format", WorldGraph.Kind.MIRROR, "remote:format", WorldGraph.Role.SYNC, SOURCE);
        int dataVersion = SharedConstants.getCurrentVersion().dataVersion().version();
        if (seeded) {
            String digest = WorldStructureCreator.stageSeededGeneration(world, 17L);
            metadata.markSeededGeneration(dataVersion, digest, UUID.randomUUID(), false);
        } else {
            metadata.markWorldgenCurrent(dataVersion, MirrorWorldgenAssets.ASSET_REVISION);
        }
        var document = JsonParser.parseString(JsonSupport.toPrettyJson(metadata)).getAsJsonObject();
        document.addProperty("metadataSchema", 2);
        JsonSupport.writeDocument(world.resolve(MirrorFormat.METADATA_FILE), document);
        assertEquals(WorldMetadata.Schema.LEGACY, WorldMetadata.inspectSchema(world));
        return metadata;
    }

    private static void legacyIndex(Path world) throws Exception {
        try (var connection = ChunkDatabase.openWritableConnection(world);
                var sql = connection.createStatement()) {
            sql.execute("CREATE TABLE chunks(source TEXT NOT NULL,dimension TEXT NOT NULL,x INTEGER NOT NULL,"
                    + "y INTEGER NOT NULL,update_time INTEGER NOT NULL,update_source TEXT NOT NULL,"
                    + "PRIMARY KEY(source,dimension,x,y))");
            sql.execute(
                    "CREATE TABLE update_sources(update_source TEXT PRIMARY KEY,priority INTEGER NOT NULL,"
                    + "apply_to_source TEXT,apply_to_dimension TEXT)");
            sql.execute("INSERT INTO chunks VALUES('" + SOURCE + "','minecraft:overworld',1,2,17,'player')");
            sql.execute("INSERT INTO update_sources VALUES('player',-7,NULL,NULL)");
        }
    }
}
