package io.github.billstark001.worldmirror.format;

import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkCoordinate;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import io.github.billstark001.worldmirror.legacy.LegacyChunkIndex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ChunkIndexStoreTest {
    private static final String DIM = "minecraft:overworld";
    private static final String HASH = "a".repeat(64);
    private static final ChunkCoordinate POS = new ChunkCoordinate(0, 0);

    @Test
    void freshIndexUsesMainFileDurabilityAndPreservesSourceRules(@TempDir Path root) throws Exception {
        Path file = root.resolve("index.sqlite");
        try (var connection = open(file)) {
            ChunkIndexStore.initialize(connection);
            assertEquals(1, ChunkIndexStore.schemaVersion(connection));
            try (var sql = connection.createStatement()) {
                sql.executeUpdate("UPDATE update_sources SET priority=3 WHERE update_source='player'");
                sql.executeUpdate("DELETE FROM update_sources WHERE update_source='replay_import'");
            }
            ChunkIndexStore.initialize(connection);
            var store = new ChunkIndexStore(connection, "physical:namespace");
            assertEquals(3, store.sourcePriorities(DIM).get("player"));
            assertEquals(10, store.sourcePriorities(DIM).get("replay_import"));
            assertEquals(Set.of(), store.publishVerified(DIM, Map.of(), Map.of(POS, row(0, 10))));
            try (var sql = connection.createStatement(); var rows = sql.executeQuery("PRAGMA journal_mode")) {
                assertTrue(rows.next());
                assertEquals("delete", rows.getString(1));
            }
            // A main-file copy contains the committed row without requiring a WAL checkpoint.
            Path mainCopy = root.resolve("main-copy.sqlite");
            Files.copy(file, mainCopy);
            try (var copy = open(mainCopy)) {
                assertEquals(
                        row(0, 10), new ChunkIndexStore(copy, "physical:namespace").queryChunk(DIM, 0, 0));
            }
        }
        assertFalse(Files.exists(root.resolve("index.sqlite-wal")));
        assertFalse(Files.exists(root.resolve("index.sqlite-shm")));
        assertFalse(Files.exists(root.resolve("index.sqlite-journal")));
    }

    @Test
    void legacyReadProjectsNullWithoutDdlThenMigrationCheckpointsCommittedWal(@TempDir Path root)
            throws Exception {
        Path file = root.resolve("legacy.sqlite");
        try (var connection = open(file); var sql = connection.createStatement()) {
            sql.execute("PRAGMA journal_mode=WAL");
            sql.execute("PRAGMA wal_autocheckpoint=0");
            legacyTables(connection);
            sql.execute("PRAGMA wal_checkpoint(TRUNCATE)");
            sql.execute(
                    "INSERT INTO chunks VALUES ('physical:namespace','minecraft:overworld',0,0,7,'world_mirror')");
            Path copy = root.resolve("old-main.sqlite");
            Files.copy(file, copy);
            try (var main = open(copy); var check = main.createStatement();
                    var rows = check.executeQuery("SELECT count(*) FROM chunks")) {
                assertEquals(0, rows.getInt(1));
            }
            sql.execute("PRAGMA query_only=ON");
            var legacy = new ChunkIndexStore(connection, "physical:namespace");
            assertEquals(new ChunkRecord(0, 0, 7, "world_mirror", null, null, null, null, null, null, null),
                    legacy.queryChunk(DIM, 0, 0));
            assertEquals(0, ChunkIndexStore.schemaVersion(connection));
            assertThrows(
                    SQLException.class, () -> legacy.publishVerified(DIM, Map.of(), Map.of(POS, row(0, 10))));
            sql.execute("PRAGMA query_only=OFF");
            assertThrows(SQLException.class, () -> ChunkIndexStore.initialize(connection));
            LegacyChunkIndex.migrate(connection);
            assertEquals(1, ChunkIndexStore.schemaVersion(connection));
            assertEquals(7,
                    new ChunkIndexStore(connection, "physical:namespace").queryChunk(DIM, 0, 0).updateTime());
        }
        assertFalse(Files.exists(root.resolve("legacy.sqlite-wal")));
        assertFalse(Files.exists(root.resolve("legacy.sqlite-shm")));
        try (var connection = open(file)) {
            ChunkIndexStore.requireCurrent(connection);
            assertNull(
                    new ChunkIndexStore(connection, "physical:namespace").queryChunk(DIM, 0, 0).baseOrigin());
        }
    }

    @Test
    void publicationComparesEveryFieldAndNeverOverwritesUnexpectedRows(@TempDir Path root) throws Exception {
        try (var connection = open(root.resolve("cas.sqlite"))) {
            ChunkIndexStore.initialize(connection);
            var store = new ChunkIndexStore(connection, "physical:namespace");
            assertTrue(store.publishVerified(DIM, Map.of(), Map.of(POS, row(0, 10))).isEmpty());
            assertEquals(Set.of(POS), store.publishVerified(DIM, Map.of(), Map.of(POS, row(0, 20))));
            var changed = new ChunkRecord(0, 0, 10, "world_mirror", null, HASH, 12L, "remote:world",
                    "world_mirror", 9L, "v1:" + HASH);
            assertTrue(store.publishVerified(DIM, Map.of(POS, row(0, 10)), Map.of(POS, changed)).isEmpty());
            assertEquals(Set.of(POS),
                    store.publishVerified(DIM, Map.of(POS, row(0, 10)), Map.of(POS, row(0, 20))));
            assertEquals(changed, store.queryChunk(DIM, 0, 0));
            var removal = java.util.Collections.<ChunkCoordinate, ChunkRecord>singletonMap(POS, null);
            assertEquals(Set.of(POS), store.publishVerified(DIM, Map.of(POS, row(0, 10)), removal));
            assertEquals(changed, store.queryChunk(DIM, 0, 0));
            assertTrue(store.publishVerified(DIM, Map.of(POS, changed), removal).isEmpty());
            assertNull(store.queryChunk(DIM, 0, 0));
            var unproven = new ChunkRecord(0, 0, 30, "player", null, null, null, null, null, null, null);
            assertThrows(IllegalArgumentException.class,
                    () -> store.publishVerified(DIM, Map.of(), Map.of(POS, unproven)));
            try (var sql = connection.createStatement()) {
                sql.execute(
                        "INSERT INTO chunks(source,dimension,x,y,update_time,update_source) VALUES ('physical:namespace','minecraft:overworld',0,0,30,'player')");
            }
            assertTrue(store.publishVerified(DIM, Map.of(POS, unproven), Map.of(POS, unproven)).isEmpty());
        }
    }

    @Test
    void rejectedBatchRollsBackEveryPriorWrite(@TempDir Path root) throws Exception {
        try (var connection = open(root.resolve("rollback.sqlite")); var sql = connection.createStatement()) {
            ChunkIndexStore.initialize(connection);
            sql.execute(
                    "CREATE TRIGGER reject_second BEFORE INSERT ON chunks WHEN NEW.x=1 BEGIN SELECT RAISE(ABORT,'injected'); END");
            var writes = new LinkedHashMap<ChunkCoordinate, ChunkRecord>();
            writes.put(POS, row(0, 10));
            writes.put(new ChunkCoordinate(1, 0), row(1, 10));
            var store = new ChunkIndexStore(connection, "physical:namespace");
            assertThrows(SQLException.class, () -> store.publishVerified(DIM, Map.of(), writes));
            assertEquals(0, store.countAll());
            assertTrue(connection.getAutoCommit());
        }
    }

    @Test
    void absentIndexRejectionsDeduplicateWithoutInventingChunkRows(@TempDir Path root) throws Exception {
        try (var connection = open(root.resolve("rejection.sqlite"))) {
            ChunkIndexStore.initialize(connection);
            var store = new ChunkIndexStore(connection, "physical:namespace");
            var rejection =
                    new ConflictRejection(DIM, POS, null, HASH, "remote:world", "world_mirror", "v1:" + HASH);
            assertTrue(store.recordRejection(rejection));
            assertTrue(store.recordRejection(rejection));
            assertTrue(store.isRejected(rejection));
            assertEquals(0, store.countAll());
            try (var sql = connection.createStatement();
                    var rows = sql.executeQuery("SELECT count(*) FROM conflict_rejections")) {
                assertEquals(1, rows.getInt(1));
            }
            assertTrue(store.recordRejection(new ConflictRejection(
                    DIM, POS, null, null, "remote:world", "world_mirror", "v1:" + HASH)));
            assertTrue(store.publishVerified(DIM, Map.of(), Map.of(POS, row(0, 10))).isEmpty());
            assertFalse(store.recordRejection(rejection));
            assertFalse(store.isRejected(new ConflictRejection(
                    DIM, POS, row(0, 10), HASH, "remote:world", "world_mirror", "v1:" + HASH)));
        }
    }

    @Test
    void incompleteCurrentAndFutureLayoutsFailClosed(@TempDir Path root) throws Exception {
        try (var connection = open(root.resolve("future.sqlite")); var sql = connection.createStatement()) {
            sql.execute("PRAGMA user_version=9");
            assertThrows(SQLException.class, () -> ChunkIndexStore.initialize(connection));
            assertThrows(SQLException.class, () -> new ChunkIndexStore(connection, "namespace"));
        }
        try (var connection = open(root.resolve("invalid.sqlite")); var sql = connection.createStatement()) {
            sql.execute("PRAGMA user_version=1");
            assertThrows(SQLException.class, () -> ChunkIndexStore.initialize(connection));
        }
        try (var connection = open(root.resolve("missing-key.sqlite"));
                var sql = connection.createStatement()) {
            ChunkIndexStore.initialize(connection);
            sql.execute("ALTER TABLE chunks RENAME TO original_chunks");
            sql.execute("CREATE TABLE chunks AS SELECT * FROM original_chunks");
            assertThrows(SQLException.class, () -> ChunkIndexStore.requireCurrent(connection));
        }
    }

    @Test
    void baselineAndEvidenceInvariantsAreEnforcedInJavaAndSql(@TempDir Path root) throws Exception {
        assertThrows(IllegalArgumentException.class,
                () -> new ChunkRecord(0, 0, 1, "player", "bad", HASH, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new ChunkRecord(0, 0, 1, "world_mirror", null, null, 1L, null, null, null, null));
        assertThrows(IllegalArgumentException.class,
                ()
                        -> new ChunkRecord(
                                0, 0, 1, "world_mirror", null, HASH, null, "remote:world", null, null, null));
        try (var connection = open(root.resolve("constraints.sqlite"));
                var sql = connection.createStatement()) {
            ChunkIndexStore.initialize(connection);
            assertThrows(SQLException.class,
                    ()
                            -> sql.execute(
                                    "INSERT INTO chunks(source,dimension,x,y,base_origin) VALUES ('n','d',0,0,'remote:w')"));
            assertThrows(SQLException.class,
                    ()
                            -> sql.execute(
                                    "INSERT INTO chunks(source,dimension,x,y,completed_at) VALUES ('n','d',0,0,1)"));
            assertThrows(SQLException.class,
                    ()
                            -> sql.execute(
                                    "INSERT INTO conflict_rejections VALUES ('n','d',0,0,'not-a-blob','','remote:w','world_mirror','v1:"
                                    + HASH + "')"));
        }
    }

    private static Connection open(Path file) throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + file);
    }

    private static ChunkRecord row(int x, long time) {
        return new ChunkRecord(x, 0, time, "world_mirror", null, HASH, null, null, null, null, null);
    }

    private static void legacyTables(Connection connection) throws SQLException {
        try (var sql = connection.createStatement()) {
            sql.execute(
                    "CREATE TABLE chunks(source TEXT NOT NULL,dimension TEXT NOT NULL,x INTEGER NOT NULL,y INTEGER NOT NULL,"
                    + "update_time INTEGER NOT NULL DEFAULT 0,update_source TEXT NOT NULL DEFAULT 'world_mirror',PRIMARY KEY(source,dimension,x,y))");
            sql.execute(
                    "CREATE TABLE update_sources(update_source TEXT PRIMARY KEY,priority INTEGER NOT NULL,apply_to_source TEXT,apply_to_dimension TEXT)");
        }
    }
}
