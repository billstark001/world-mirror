package io.github.billstark001.worldmirror.download;

import io.github.billstark001.worldmirror.format.ChunkIndexStore;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkCoordinate;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import io.github.billstark001.worldmirror.format.ChunkUpdate;
import io.github.billstark001.worldmirror.format.ChunkUpdatePolicy.Reason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.UUID;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Uses real SQLite writes with injected JDBC failures after a batch has run. */
class ChunkIndexTransactionTest {
    @Test
    void initializationRestoresMissingSourceRegistrationsAndPreservesConfiguredRules() throws Exception {
        try (Connection connection = open(); var sql = connection.createStatement()) {
            var index = new ChunkIndexStore(connection, "server:test");
            sql.executeUpdate(
                    "DELETE FROM update_sources WHERE update_source IN ('replay_import', 'seed_generated')");
            sql.executeUpdate(
                    "UPDATE update_sources SET priority=2, apply_to_dimension='minecraft:the_nether' "
                    + "WHERE update_source='world_mirror'");
            assertFalse(
                    index.sourcePriorities("minecraft:overworld").containsKey(ChunkIndexStore.REPLAY_IMPORT));

            ChunkIndexStore.initialize(connection);
            ChunkIndexStore.initialize(connection);

            assertTrue(index.hasRegisteredSource(ChunkIndexStore.REPLAY_IMPORT));
            assertTrue(index.hasRegisteredSource(ChunkIndexStore.SEED_GENERATED));
            assertEquals(
                    10, index.sourcePriorities("minecraft:overworld").get(ChunkIndexStore.REPLAY_IMPORT));
            assertEquals(
                    100, index.sourcePriorities("minecraft:overworld").get(ChunkIndexStore.SEED_GENERATED));
            assertEquals(2, index.sourcePriorities("minecraft:the_nether").get("world_mirror"));
            assertFalse(index.sourcePriorities("minecraft:overworld").containsKey("world_mirror"));
        }
    }

    @Test
    void seedRowsAreWeakInvisibleAndGuardedAgainstOverwritingOtherClaims() throws Exception {
        String dimension = "minecraft:overworld";
        String seed = ChunkIndexStore.SEED_GENERATED;
        var generated = new ChunkCoordinate(1, 2);
        var capture = new ChunkCoordinate(3, 4);
        try (Connection connection = open()) {
            var index = new ChunkIndexStore(connection, "server:test");
            writeRows(index, dimension, Map.of(capture, 10L), "world_mirror");
            index.recordSeedGeneratedIfMissing(dimension, java.util.Set.of(generated, capture));
            index.recordSeedGeneratedIfMissing(dimension, java.util.Set.of(capture));
            assertThrows(IllegalArgumentException.class,
                    () -> writeRows(index, dimension, Map.of(generated, 1L), seed));
            assertEquals(Reason.ELIGIBLE,
                    index.assessUpdate(new ChunkUpdate(dimension, generated, 1L,
                                               ChunkIndexStore.REPLAY_IMPORT, null, null))
                            .reason());
            assertEquals(2, index.countAll());
            assertEquals(1, index.countVisible());
            assertEquals(List.of(new ChunkRecord(
                                 3, 4, 10L, "world_mirror", null, null, null, null, null, null, null)),
                    index.queryVisible(dimension));

            index.removeSeedGenerated(dimension, java.util.Set.of(generated, capture));

            assertEquals(1, index.countAll());
            assertEquals("world_mirror", index.queryAll(dimension).getFirst().updateSource());
        }
    }

    @Test
    void boundsRegionQueriesByBothCoordinatesSourceAndDimension() throws Exception {
        try (Connection connection = open()) {
            String dimension = "minecraft:overworld";
            var index = new ChunkIndexStore(connection, "server:test");
            var corner = new ChunkCoordinate(-32, 32);
            writeRows(index, dimension,
                    Map.of(corner, 100L, new ChunkCoordinate(-33, 32), 200L, new ChunkCoordinate(-32, 64),
                            300L),
                    "world_mirror");
            writeRows(index, "minecraft:the_nether", Map.of(corner, 400L), "world_mirror");
            writeRows(new ChunkIndexStore(connection, "server:other"), dimension, Map.of(corner, 500L),
                    "world_mirror");

            assertEquals(List.of(new ChunkRecord(
                                 -32, 32, 100L, "world_mirror", null, null, null, null, null, null, null)),
                    index.queryRegion(dimension, -1, 1));
        }
    }

    @Test
    void rollsBackUncheckedDriverFailureAndLeavesConnectionUsable() throws Exception {
        try (Connection connection = open()) {
            AtomicBoolean failOnce = new AtomicBoolean(true);
            Connection wrapper = intercept(connection, (method, args) -> {
                if (method.equals("executeUpdate") && failOnce.getAndSet(false)) {
                    throw new IllegalStateException("driver failure after write");
                }
            });
            ChunkIndexStore store = new ChunkIndexStore(wrapper, "server:test");

            assertThrows(IllegalStateException.class, () -> write(store));
            assertTrue(connection.getAutoCommit());
            assertEquals(0, store.countAll(), "an unchecked failure must not commit the batch");

            write(store);
            assertEquals(1, store.countAll());
        }
    }

    @Test
    void retainsTheOriginalFailureWhenRestoringAutoCommitAlsoFails() throws Exception {
        try (Connection connection = open()) {
            Connection wrapper = intercept(connection, (method, args) -> {
                if (method.equals("executeUpdate"))
                    throw new SQLException("write failed");
                if (method.equals("setAutoCommit") && Boolean.TRUE.equals(args[0])) {
                    throw new SQLException("reset failed");
                }
            });
            SQLException failure = assertThrows(
                    SQLException.class, () -> write(new ChunkIndexStore(wrapper, "server:test")));

            assertEquals("write failed", failure.getMessage());
            assertEquals(1, failure.getSuppressed().length);
            assertEquals("reset failed", failure.getSuppressed()[0].getMessage());
            assertEquals(0, new ChunkIndexStore(connection, "server:test").countAll());
        }
    }

    @Test
    void neverImplicitlyCommitsWhenRollbackFails() throws Exception {
        try (Connection connection = open()) {
            AtomicBoolean attemptedRestore = new AtomicBoolean();
            Connection wrapper = intercept(connection, (method, args) -> {
                if (method.equals("executeUpdate"))
                    throw new SQLException("write failed");
                if (method.equals("rollback"))
                    throw new SQLException("rollback failed");
                if (method.equals("setAutoCommit") && Boolean.TRUE.equals(args[0])) {
                    attemptedRestore.set(true);
                }
            });
            assertThrows(SQLException.class, () -> write(new ChunkIndexStore(wrapper, "server:test")));

            assertFalse(attemptedRestore.get(), "enabling auto-commit would commit an uncertain batch");
            assertFalse(connection.getAutoCommit());
            connection.rollback();
            connection.setAutoCommit(true);
            assertEquals(0, new ChunkIndexStore(connection, "server:test").countAll());
        }
    }

    @TempDir Path directory;
    private Connection open() throws Exception {
        ChunkDatabase.configureSqliteNativeDirectory();
        Class.forName("org.sqlite.JDBC");
        Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + directory.resolve(UUID.randomUUID() + ".sqlite"));
        ChunkIndexStore.initialize(connection);
        return connection;
    }

    private static void write(ChunkIndexStore store) throws SQLException {
        writeRows(store, "minecraft:overworld", Map.of(new ChunkCoordinate(1, 2), 100L), "world_mirror");
    }

    private static void writeRows(ChunkIndexStore store, String dimension, Map<ChunkCoordinate, Long> times,
            String source) throws SQLException {
        var expected = new HashMap<ChunkCoordinate, ChunkRecord>();
        var saved = new HashMap<ChunkCoordinate, ChunkRecord>();
        for (var entry : times.entrySet()) {
            var pos = entry.getKey();
            var previous = store.queryChunk(dimension, pos.x(), pos.z());
            if (previous != null)
                expected.put(pos, previous);
            saved.put(pos,
                    new ChunkRecord(pos.x(), pos.z(), entry.getValue(), source, null, null, null, null, null,
                            null, null));
        }
        assertTrue(store.publishVerified(dimension, expected, saved).isEmpty());
    }

    @FunctionalInterface
    private interface FailureHook {
        void after(String method, Object[] args) throws SQLException;
    }

    private static Connection intercept(Connection delegate, FailureHook hook) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    // Rollback/reset failures must happen before touching the actual connection.
                    if (method.getName().equals("rollback") || method.getName().equals("setAutoCommit")) {
                        hook.after(method.getName(), args);
                    }
                    Object result = invoke(delegate, method, args);
                    if (result instanceof PreparedStatement statement) {
                        return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                                new Class<?>[] {PreparedStatement.class},
                                (statementProxy, operation, parameters) -> {
                                    Object value = invoke(statement, operation, parameters);
                                    hook.after(operation.getName(), parameters);
                                    return value;
                                });
                    }
                    return result;
                });
    }

    private static Object invoke(Object target, java.lang.reflect.Method method, Object[] args)
            throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException exception) {
            throw exception.getCause();
        }
    }
    @Test
    void unavailablePriorityRulesNeverAuthorizeAnOverwrite() throws Exception {
        try (Connection connection = open()) {
            ChunkIndexStore store = new ChunkIndexStore(connection, "server:test");
            var pos = new ChunkCoordinate(0, 0);
            try (var sql = connection.createStatement()) {
                sql.execute("INSERT INTO chunks(source,dimension,x,y,update_time,update_source) "
                        + "VALUES ('server:test','minecraft:overworld',0,0,100,'player')");
            }
            assertEquals(Reason.BASE_UNKNOWN,
                    store.assessUpdate(new ChunkUpdate(
                                               "minecraft:overworld", pos, 200L, "world_mirror", null, null))
                            .reason());
            try (var sql = connection.createStatement()) {
                sql.execute("DROP TABLE update_sources");
            }
            assertThrows(SQLException.class,
                    ()
                            -> store.assessUpdate(new ChunkUpdate(
                                    "minecraft:overworld", pos, 200L, "world_mirror", null, null)));
            assertThrows(SQLException.class,
                    () -> store.removeUnreadableUpdates("minecraft:overworld", java.util.Set.of(pos)));
            assertEquals("player", store.queryAll("minecraft:overworld").getFirst().updateSource());
        }
    }
}
