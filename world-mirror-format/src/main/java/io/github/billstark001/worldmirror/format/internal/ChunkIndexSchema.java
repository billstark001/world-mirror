package io.github.billstark001.worldmirror.format.internal;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;

/** Versioned DDL and connection durability, separate from index mutations. */
public final class ChunkIndexSchema {
    public static final int VERSION = 1;
    private static final String HEX = " NOT GLOB '*[^0-9a-f]*'";
    private static final String BASE_CHECK = "CHECK ((base_origin IS NULL AND base_source IS NULL AND "
            + "base_time IS NULL AND base_digest IS NULL) OR (base_origin IS NOT NULL AND length(trim(base_origin))>0 "
            + "AND base_source IS NOT NULL AND length(trim(base_source))>0 AND base_time IS NOT NULL AND base_time>=0 "
            + "AND base_digest IS NOT NULL AND length(base_digest)=67 AND substr(base_digest,1,3)='v1:' "
            + "AND substr(base_digest,4)" + HEX + "))";
    private static final String[] ADDITIONS = {
            "edit_revision TEXT CHECK(edit_revision IS NULL OR (length(edit_revision)=36 "
                    + "AND edit_revision NOT GLOB '*[^0-9a-f-]*' AND substr(edit_revision,9,1)='-' "
                    + "AND substr(edit_revision,14,1)='-' AND substr(edit_revision,19,1)='-' "
                    + "AND substr(edit_revision,24,1)='-' AND length(replace(edit_revision,'-',''))=32))",
            "payload_digest TEXT CHECK(payload_digest IS NULL OR (length(payload_digest)=64 AND payload_digest"
                    + HEX + "))",
            "completed_at INTEGER CHECK((completed_at IS NULL OR completed_at>=0) "
                    + "AND (completed_at IS NULL OR payload_digest IS NOT NULL) "
                    + "AND (edit_revision IS NULL OR (update_source='player' AND payload_digest IS NOT NULL)))",
            "base_origin TEXT", "base_source TEXT", "base_time INTEGER", "base_digest TEXT " + BASE_CHECK};
    private static final Set<String> COLUMNS = Set.of("source", "dimension", "x", "y", "update_time",
            "update_source", "edit_revision", "payload_digest", "completed_at", "base_origin", "base_source",
            "base_time", "base_digest");

    private ChunkIndexSchema() {}

    public static int version(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
                var rows = statement.executeQuery("PRAGMA user_version")) {
            if (!rows.next())
                throw new SQLException("Cannot read chunk index schema version");
            return rows.getInt(1);
        }
    }

    public static Set<String> columns(Connection connection, String table) throws SQLException {
        if (!Set.of("chunks", "update_sources", "conflict_rejections").contains(table))
            throw new IllegalArgumentException("Unknown index table");
        var result = new HashSet<String>();
        try (var statement = connection.createStatement();
                var rows = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rows.next()) result.add(rows.getString("name"));
        }
        return Set.copyOf(result);
    }

    /** Includes declared types, nullability, and primary-key positions; names alone do not define a usable index. */
    public static boolean matchesShape(Connection connection, String table, String specification)
            throws SQLException {
        columns(connection, table);
        var actual = new HashSet<String>();
        try (var statement = connection.createStatement();
                var rows = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rows.next())
                actual.add(rows.getString("name") + ":"
                        + rows.getString("type").toUpperCase(java.util.Locale.ROOT) + ":"
                        + rows.getInt("notnull") + ":" + rows.getInt("pk"));
        }
        return actual.equals(Set.of(specification.split(",")));
    }

    /** SQLite itself checkpoints committed WAL while changing to DELETE; never remove a live WAL manually. */
    public static void writable(Connection connection) throws SQLException {
        if (!connection.getAutoCommit())
            throw new SQLException("Configure chunk durability outside a transaction");
        try (var statement = connection.createStatement();
                var rows = statement.executeQuery("PRAGMA journal_mode=DELETE")) {
            if (!rows.next() || !"delete".equalsIgnoreCase(rows.getString(1)))
                throw new SQLException("Chunk index requires journal_mode=DELETE");
        }
        try (var statement = connection.createStatement()) {
            statement.execute("PRAGMA synchronous=FULL");
        }
        requireDurable(connection);
    }

    public static void requireDurable(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
                var rows = statement.executeQuery("PRAGMA journal_mode")) {
            if (!rows.next() || !"delete".equalsIgnoreCase(rows.getString(1)))
                throw new SQLException("Chunk index connection is not using DELETE journal mode");
        }
        try (var statement = connection.createStatement();
                var rows = statement.executeQuery("PRAGMA synchronous")) {
            if (!rows.next() || rows.getInt(1) != 2)
                throw new SQLException("Chunk index connection requires synchronous=FULL");
        }
    }

    public static void initialize(Connection connection) throws SQLException {
        int version = version(connection);
        if (version != 0 && version != VERSION)
            throw new SQLException("Unsupported chunk index schema " + version);
        if (version == 0 && !columns(connection, "chunks").isEmpty())
            throw new SQLException("Legacy chunk index requires explicit migration");
        writable(connection);
        if (version == VERSION) {
            requireCurrent(connection);
            JdbcTransaction.run(connection, () -> {
                try (var statement = connection.createStatement()) {
                    sources(statement);
                }
            });
            return;
        }
        JdbcTransaction.run(connection, () -> {
            try (var statement = connection.createStatement()) {
                statement.execute("CREATE TABLE chunks (source TEXT NOT NULL,dimension TEXT NOT NULL,"
                        + "x INTEGER NOT NULL,y INTEGER NOT NULL,update_time INTEGER NOT NULL DEFAULT 0 CHECK(update_time>=0),"
                        + "update_source TEXT NOT NULL DEFAULT 'world_mirror' CHECK(length(trim(update_source))>0),"
                        + String.join(",", ADDITIONS) + ",PRIMARY KEY(source,dimension,x,y))");
                sources(statement);
                rejections(statement);
                statement.execute("PRAGMA user_version=" + VERSION);
            }
            requireCurrent(connection);
        });
        requireCurrent(connection);
    }

    /** Called only by the legacy migration owner after it has verified the old layout. */
    public static void migrateLegacy(Connection connection) throws SQLException {
        writable(connection);
        JdbcTransaction.run(connection, () -> {
            try (var statement = connection.createStatement()) {
                for (String addition : ADDITIONS)
                    statement.execute("ALTER TABLE chunks ADD COLUMN " + addition);
                sources(statement);
                rejections(statement);
                statement.execute("PRAGMA user_version=" + VERSION);
            }
            requireCurrent(connection);
        });
        requireCurrent(connection);
    }

    private static void sources(Statement statement) throws SQLException {
        statement.execute(
                "CREATE TABLE IF NOT EXISTS update_sources (update_source TEXT PRIMARY KEY,priority INTEGER NOT NULL,"
                + "apply_to_source TEXT,apply_to_dimension TEXT)");
        statement.execute("INSERT OR IGNORE INTO update_sources(update_source,priority) VALUES "
                + "('player',0),('world_mirror',10),('game_events',20),('map_hp',30),('map_lp',50),('replay_import',10),('seed_generated',100)");
    }

    private static void rejections(Statement statement) throws SQLException {
        statement.execute(
                "CREATE TABLE conflict_rejections (source TEXT NOT NULL,dimension TEXT NOT NULL,x INTEGER NOT NULL,y INTEGER NOT NULL,"
                + "previous_index BLOB NOT NULL CHECK(typeof(previous_index)='blob'),local_digest TEXT NOT NULL,incoming_origin TEXT NOT NULL,incoming_source TEXT NOT NULL,"
                + "incoming_digest TEXT NOT NULL,PRIMARY KEY(source,dimension,x,y,previous_index,local_digest,incoming_origin,incoming_source,incoming_digest)) WITHOUT ROWID");
    }

    public static void requireCurrent(Connection connection) throws SQLException {
        if (version(connection) != VERSION || !columns(connection, "chunks").equals(COLUMNS)
                || !columns(connection, "conflict_rejections")
                        .equals(Set.of("source", "dimension", "x", "y", "previous_index", "local_digest",
                                "incoming_origin", "incoming_source", "incoming_digest"))
                || !columns(connection, "update_sources")
                        .equals(Set.of("update_source", "priority", "apply_to_source", "apply_to_dimension")))
            throw new SQLException("Invalid or incomplete chunk index schema");
        if (!matchesShape(connection, "chunks",
                    "source:TEXT:1:1,dimension:TEXT:1:2,x:INTEGER:1:3,y:INTEGER:1:4,"
                            + "update_time:INTEGER:1:0,update_source:TEXT:1:0,edit_revision:TEXT:0:0,payload_digest:TEXT:0:0,"
                            + "completed_at:INTEGER:0:0,base_origin:TEXT:0:0,base_source:TEXT:0:0,base_time:INTEGER:0:0,base_digest:TEXT:0:0")
                || !matchesShape(connection, "update_sources",
                        "update_source:TEXT:0:1,priority:INTEGER:1:0,apply_to_source:TEXT:0:0,apply_to_dimension:TEXT:0:0")
                || !matchesShape(connection, "conflict_rejections",
                        "source:TEXT:1:1,dimension:TEXT:1:2,x:INTEGER:1:3,y:INTEGER:1:4,"
                                + "previous_index:BLOB:1:5,local_digest:TEXT:1:6,incoming_origin:TEXT:1:7,incoming_source:TEXT:1:8,incoming_digest:TEXT:1:9"))
            throw new SQLException("Chunk index types, keys, or nullability do not match its schema");
    }
}
