package io.github.billstark001.worldmirror.format;

import io.github.billstark001.worldmirror.format.internal.ChunkIndexSchema;
import io.github.billstark001.worldmirror.format.internal.JdbcTransaction;
import io.github.billstark001.worldmirror.legacy.LegacyChunkIndex;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** JDBC index owner. The caller serializes the connection and holds the native save lease for writes. */
public final class ChunkIndexStore {
    public static final int SCHEMA_VERSION = ChunkIndexSchema.VERSION;
    public static final String REPLAY_IMPORT = "replay_import";
    public static final String SEED_GENERATED = "seed_generated";
    public static final int SEED_GENERATED_PRIORITY = 100;
    public static final long SEED_GENERATED_TIME = 0L;
    /** Stored observations that describe captured terrain rather than local generation. */
    public static boolean isCaptureSource(String source) {
        return "world_mirror".equals(source) || REPLAY_IMPORT.equals(source);
    }

    private static final String FIELDS =
            "x,y,update_time,update_source,edit_revision,payload_digest,completed_at,"
            + "base_origin,base_source,base_time,base_digest";
    private static final String UPSERT = "INSERT INTO chunks(source,dimension," + FIELDS + ") VALUES ("
            + String.join(",", Collections.nCopies(13, "?"))
            + ") ON CONFLICT(source,dimension,x,y) DO UPDATE SET "
            + "update_time=excluded.update_time,update_source=excluded.update_source,edit_revision=excluded.edit_revision,"
            + "payload_digest=excluded.payload_digest,completed_at=excluded.completed_at,base_origin=excluded.base_origin,"
            + "base_source=excluded.base_source,base_time=excluded.base_time,base_digest=excluded.base_digest";
    private static final String REJECTION_KEY =
            "source=? AND dimension=? AND x=? AND y=? AND previous_index=? "
            + "AND local_digest=? AND incoming_origin=? AND incoming_source=? AND incoming_digest=?";
    private final Connection connection;
    private final String sourceId;
    private final String projection;
    private final boolean legacy;

    public record ChunkCoordinate(int x, int z) {}

    public record ChunkRecord(int x, int z, long updateTime, String updateSource, String editRevision,
            String payloadDigest, Long completedAt, String baseOrigin, String baseSource, Long baseTime,
            String baseDigest) {
        public ChunkRecord {
            ChunkValues.time(updateTime);
            ChunkValues.text(updateSource, "update source");
            if (payloadDigest != null)
                ChunkValues.payloadDigest(payloadDigest);
            if (editRevision != null) {
                ChunkValues.revision(editRevision);
                if (!"player".equals(updateSource) || payloadDigest == null)
                    throw new IllegalArgumentException("Edit revision requires player payload evidence");
            }
            if (completedAt != null) {
                ChunkValues.time(completedAt);
                if (payloadDigest == null)
                    throw new IllegalArgumentException("Completion time requires payload evidence");
            }
            boolean absent =
                    baseOrigin == null && baseSource == null && baseTime == null && baseDigest == null;
            if (!absent) {
                ChunkValues.origin(baseOrigin);
                ChunkValues.text(baseSource, "baseline source");
                if (baseTime == null)
                    throw new IllegalArgumentException("Incomplete baseline");
                ChunkValues.time(baseTime);
                ChunkValues.inputDigest(baseDigest);
            }
            if (SEED_GENERATED.equals(updateSource)
                    && (updateTime != 0 || editRevision != null || payloadDigest != null
                            || completedAt != null || !absent))
                throw new IllegalArgumentException("Seed generation cannot claim a capture or player edit");
        }
    }

    public ChunkIndexStore(Connection connection, String sourceId) throws SQLException {
        this.connection = Objects.requireNonNull(connection, "connection");
        this.sourceId = ChunkValues.text(sourceId, "index namespace");
        legacy = LegacyChunkIndex.isLegacy(connection);
        if (legacy) {
            projection = LegacyChunkIndex.projection(connection);
        } else {
            requireCurrent(connection);
            projection = FIELDS;
        }
    }

    public static void initialize(Connection connection) throws SQLException {
        ChunkIndexSchema.initialize(connection);
    }

    public static int schemaVersion(Connection connection) throws SQLException {
        return ChunkIndexSchema.version(connection);
    }

    public static void requireCurrent(Connection connection) throws SQLException {
        ChunkIndexSchema.requireCurrent(connection);
    }

    public ChunkUpdatePolicy.Assessment assessUpdate(ChunkUpdate incoming) throws SQLException {
        return ChunkUpdatePolicy.assess(incoming,
                queryChunk(incoming.dimension(), incoming.coordinate().x(), incoming.coordinate().z()),
                sourcePriorities(incoming.dimension()));
    }

    public ChunkRecord queryChunk(String dimension, int x, int z) throws SQLException {
        try (var statement = connection.prepareStatement(select() + " AND x=? AND y=?")) {
            bindScope(statement, dimension);
            statement.setInt(3, x);
            statement.setInt(4, z);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? read(rows) : null;
            }
        }
    }

    public List<ChunkRecord> queryAll(String dimension) throws SQLException {
        try (var statement = connection.prepareStatement(select())) {
            bindScope(statement, dimension);
            return readAll(statement);
        }
    }

    public List<ChunkRecord> queryVisible(String dimension) throws SQLException {
        try (var statement = connection.prepareStatement(select() + " AND update_source<>?")) {
            bindScope(statement, dimension);
            statement.setString(3, SEED_GENERATED);
            return readAll(statement);
        }
    }

    public List<ChunkRecord> queryRegion(String dimension, int regionX, int regionZ) throws SQLException {
        String slots = String.join(",", Collections.nCopies(32, "?"));
        try (var statement = connection.prepareStatement(
                     select() + " AND x IN (" + slots + ") AND y BETWEEN ? AND ?")) {
            bindScope(statement, dimension);
            for (int i = 0; i < 32; i++) statement.setLong(3 + i, (long) regionX * 32 + i);
            statement.setLong(35, (long) regionZ * 32);
            statement.setLong(36, (long) regionZ * 32 + 31);
            return readAll(statement);
        }
    }

    public Map<String, Integer> sourcePriorities(String dimension) throws SQLException {
        String sql =
                "SELECT update_source,priority FROM update_sources WHERE (apply_to_source IS NULL OR apply_to_source=?) "
                + "AND (apply_to_dimension IS NULL OR apply_to_dimension=?)";
        try (var statement = connection.prepareStatement(sql)) {
            bindScope(statement, dimension);
            var priorities = new HashMap<String, Integer>();
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    String source = rows.getString(1);
                    Object priority = rows.getObject(2);
                    if (source == null || source.isBlank()
                            || !(priority instanceof Integer || priority instanceof Long))
                        throw new SQLException("Invalid source priority row");
                    long value = ((Number) priority).longValue();
                    if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE)
                        throw new SQLException("Source priority exceeds integer range");
                    priorities.put(source, (int) value);
                }
            }
            return Map.copyOf(priorities);
        }
    }

    public boolean hasRegisteredSource(String updateSource) throws SQLException {
        return hasRegisteredSource(connection, updateSource);
    }

    public static boolean hasRegisteredSource(Connection connection, String updateSource)
            throws SQLException {
        try (var statement =
                        connection.prepareStatement("SELECT 1 FROM update_sources WHERE update_source=?")) {
            statement.setString(1, ChunkValues.text(updateSource, "update source"));
            try (var rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    /**
     * Publish only caller-verified media. A missing expected key requires absence;
     * a present saved key with a null value invalidates the verified obsolete claim.
     */
    public Set<ChunkCoordinate> publishVerified(String dimension,
            Map<ChunkCoordinate, ChunkRecord> expectedRows, Map<ChunkCoordinate, ChunkRecord> savedRows)
            throws SQLException {
        writable();
        ChunkValues.text(dimension, "dimension");
        Objects.requireNonNull(expectedRows, "expectedRows");
        Objects.requireNonNull(savedRows, "savedRows");
        if (!savedRows.keySet().containsAll(expectedRows.keySet()))
            throw new IllegalArgumentException("Expected rows must belong to the publication");
        savedRows.forEach((coordinate, row) -> {
            Objects.requireNonNull(coordinate, "coordinate");
            if (row != null)
                requireCoordinate(coordinate, row);
            if (row != null && "player".equals(row.updateSource())
                    && (row.editRevision() == null || row.payloadDigest() == null)
                    && !row.equals(expectedRows.get(coordinate)))
                throw new IllegalArgumentException(
                        "A new player publication requires revision and payload evidence");
        });
        expectedRows.forEach(ChunkIndexStore::requireCoordinate);
        var failed = new HashSet<ChunkCoordinate>();
        JdbcTransaction.run(connection, () -> {
            try (var statement = connection.prepareStatement(UPSERT)) {
                for (var entry : savedRows.entrySet())
                    publish(dimension, expectedRows.get(entry.getKey()), entry.getKey(), entry.getValue(),
                            statement, failed);
            }
        });
        return Set.copyOf(failed);
    }

    private static void requireCoordinate(ChunkCoordinate coordinate, ChunkRecord row) {
        Objects.requireNonNull(coordinate, "coordinate");
        if (row == null || coordinate.x() != row.x() || coordinate.z() != row.z())
            throw new IllegalArgumentException("Publication row has different coordinates");
    }

    private void publish(String dimension, ChunkRecord expected, ChunkCoordinate coordinate,
            ChunkRecord saved, PreparedStatement statement, Set<ChunkCoordinate> failed) throws SQLException {
        if (!Objects.equals(expected, queryChunk(dimension, coordinate.x(), coordinate.z()))) {
            failed.add(coordinate);
            return;
        }
        if (saved == null) {
            removeClaim(dimension, coordinate);
            return;
        }
        bindScope(statement, dimension);
        statement.setInt(3, saved.x());
        statement.setInt(4, saved.z());
        statement.setLong(5, saved.updateTime());
        statement.setString(6, saved.updateSource());
        statement.setString(7, saved.editRevision());
        statement.setString(8, saved.payloadDigest());
        statement.setObject(9, saved.completedAt());
        statement.setString(10, saved.baseOrigin());
        statement.setString(11, saved.baseSource());
        statement.setObject(12, saved.baseTime());
        statement.setString(13, saved.baseDigest());
        if (statement.executeUpdate() != 1
                || !saved.equals(queryChunk(dimension, coordinate.x(), coordinate.z())))
            throw new SQLException("Could not verify published chunk index row");
    }

    private void removeClaim(String dimension, ChunkCoordinate coordinate) throws SQLException {
        try (var statement = connection.prepareStatement(
                     "DELETE FROM chunks WHERE source=? AND dimension=? AND x=? AND y=?")) {
            bindScope(statement, dimension);
            statement.setInt(3, coordinate.x());
            statement.setInt(4, coordinate.z());
            statement.executeUpdate();
        }
        if (queryChunk(dimension, coordinate.x(), coordinate.z()) != null)
            throw new SQLException("Could not invalidate obsolete chunk index claim");
    }

    /** Stores no automatic policy. The caller first verifies terrain under its save lease. */
    public boolean recordRejection(ConflictRejection rejection) throws SQLException {
        Objects.requireNonNull(rejection, "rejection");
        writable();
        boolean[] recorded = {false};
        JdbcTransaction.run(connection, () -> {
            var pos = rejection.coordinate();
            if (!Objects.equals(
                        rejection.previousIndex(), queryChunk(rejection.dimension(), pos.x(), pos.z())))
                return;
            try (var statement = connection.prepareStatement(
                         "INSERT OR IGNORE INTO conflict_rejections VALUES (?,?,?,?,?,?,?,?,?)")) {
                bindRejection(statement, rejection);
                statement.executeUpdate();
                recorded[0] = isRejected(rejection);
            }
        });
        return recorded[0];
    }

    public boolean isRejected(ConflictRejection rejection) throws SQLException {
        Objects.requireNonNull(rejection, "rejection");
        if (legacy)
            return false;
        try (var statement = connection.prepareStatement(
                     "SELECT 1 FROM conflict_rejections WHERE " + REJECTION_KEY)) {
            bindRejection(statement, rejection);
            try (var rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    private void bindRejection(PreparedStatement statement, ConflictRejection rejection) throws SQLException {
        bindScope(statement, rejection.dimension());
        statement.setInt(3, rejection.coordinate().x());
        statement.setInt(4, rejection.coordinate().z());
        statement.setBytes(5, ChunkRecordCodec.encode(rejection.previousIndex()));
        statement.setString(6, rejection.localDigest() == null ? "" : rejection.localDigest());
        statement.setString(7, rejection.incomingOrigin());
        statement.setString(8, rejection.incomingSource());
        statement.setString(9, rejection.incomingDigest());
    }

    public void recordSeedGeneratedIfMissing(String dimension, Set<ChunkCoordinate> chunks)
            throws SQLException {
        ChunkValues.text(dimension, "dimension");
        Objects.requireNonNull(chunks, "chunks");
        writable();
        JdbcTransaction.run(connection, () -> {
            try (var statement = connection.prepareStatement(
                         "INSERT OR IGNORE INTO chunks(source,dimension,x,y,update_time,update_source) "
                         + "VALUES (?,?,?,?,0,'seed_generated')")) {
                for (var coordinate : chunks) {
                    bindScope(statement, dimension);
                    statement.setInt(3, coordinate.x());
                    statement.setInt(4, coordinate.z());
                    statement.addBatch();
                }
                statement.executeBatch();
            }
        });
    }

    public void removeSeedGenerated(String dimension, Set<ChunkCoordinate> chunks) throws SQLException {
        removeBySource(dimension, chunks, SEED_GENERATED);
    }

    public void removeUnreadableUpdates(String dimension, Set<ChunkCoordinate> chunks) throws SQLException {
        removeBySource(dimension, chunks, "world_mirror");
    }

    private void removeBySource(String dimension, Set<ChunkCoordinate> chunks, String source)
            throws SQLException {
        ChunkValues.text(dimension, "dimension");
        Objects.requireNonNull(chunks, "chunks");
        writable();
        JdbcTransaction.run(connection, () -> {
            try (var statement = connection.prepareStatement(
                         "DELETE FROM chunks WHERE source=? AND dimension=? AND x=? AND y=? AND update_source=?")) {
                for (var coordinate : chunks) {
                    bindScope(statement, dimension);
                    statement.setInt(3, coordinate.x());
                    statement.setInt(4, coordinate.z());
                    statement.setString(5, source);
                    statement.addBatch();
                }
                statement.executeBatch();
            }
        });
    }

    public int countAll() throws SQLException {
        return count(null);
    }

    public int countVisible() throws SQLException {
        return count(SEED_GENERATED);
    }

    private int count(String excluded) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT COUNT(*) FROM chunks WHERE source=?"
                     + (excluded == null ? "" : " AND update_source<>?"))) {
            statement.setString(1, sourceId);
            if (excluded != null)
                statement.setString(2, excluded);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? rows.getInt(1) : 0;
            }
        }
    }

    private void writable() throws SQLException {
        if (legacy)
            throw new SQLException("Legacy index is read-only until explicitly migrated");
        requireCurrent(connection);
        ChunkIndexSchema.requireDurable(connection);
    }

    private String select() {
        return "SELECT " + projection + " FROM chunks WHERE source=? AND dimension=?";
    }

    private void bindScope(PreparedStatement statement, String dimension) throws SQLException {
        statement.setString(1, sourceId);
        statement.setString(2, ChunkValues.text(dimension, "dimension"));
    }

    private static List<ChunkRecord> readAll(PreparedStatement statement) throws SQLException {
        var result = new ArrayList<ChunkRecord>();
        try (var rows = statement.executeQuery()) {
            while (rows.next()) result.add(read(rows));
        }
        return List.copyOf(result);
    }

    private static ChunkRecord read(ResultSet rows) throws SQLException {
        try {
            long x = integer(rows, "x"), z = integer(rows, "y");
            if (x < Integer.MIN_VALUE || x > Integer.MAX_VALUE || z < Integer.MIN_VALUE
                    || z > Integer.MAX_VALUE)
                throw new SQLException("Chunk coordinates exceed integer range");
            return new ChunkRecord((int) x, (int) z, integer(rows, "update_time"),
                    rows.getString("update_source"), rows.getString("edit_revision"),
                    rows.getString("payload_digest"), nullableLong(rows, "completed_at"),
                    rows.getString("base_origin"), rows.getString("base_source"),
                    nullableLong(rows, "base_time"), rows.getString("base_digest"));
        } catch (IllegalArgumentException failure) {
            throw new SQLException("Invalid persisted chunk row", failure);
        }
    }

    private static Long nullableLong(ResultSet rows, String field) throws SQLException {
        return rows.getObject(field) == null ? null : integer(rows, field);
    }

    private static long integer(ResultSet rows, String field) throws SQLException {
        Object value = rows.getObject(field);
        if (!(value instanceof Integer || value instanceof Long))
            throw new SQLException("Invalid persisted integer " + field);
        return ((Number) value).longValue();
    }
}
