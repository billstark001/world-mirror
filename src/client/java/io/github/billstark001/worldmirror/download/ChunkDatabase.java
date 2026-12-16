package io.github.billstark001.worldmirror.download;

import io.github.billstark001.worldmirror.format.ChunkIndexStore;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkCoordinate;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;
import io.github.billstark001.worldmirror.legacy.LegacyChunkIndex;
import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.util.FileProof;
import io.github.billstark001.worldmirror.util.WMLogger;
import net.minecraft.world.level.ChunkPos;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteOpenMode;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.IntStream;
import java.util.stream.Collectors;

/** Minecraft and SQLite-driver adapter for the shared World Mirror chunk index. */
public class ChunkDatabase implements Closeable {
    private static final ReentrantReadWriteLock[] REPLACEMENT_LOCKS =
            IntStream.range(0, 64)
                    .mapToObj(ignored -> new ReentrantReadWriteLock(true))
                    .toArray(ReentrantReadWriteLock[] ::new);

    private final Connection connection;
    private final ChunkIndexStore store;

    private ChunkDatabase(Connection connection, String sourceId) throws SQLException {
        this.connection = connection;
        this.store = new ChunkIndexStore(connection, sourceId);
    }

    /** Keeps cooperative status readers out of a database and sidecar file replacement. */
    public static ReplacementLease lockForReplacement(Path worldFolder) {
        return lock(replacementLock(worldFolder).writeLock());
    }

    static ReplacementLease lockForReplacement(Path worldFolder, Runnable checkpoint) throws IOException {
        Lock lock = replacementLock(worldFolder).writeLock();
        try {
            do {
                checkpoint.run();
            } while (!lock.tryLock(100, TimeUnit.MILLISECONDS));
            return new ReplacementLease(lock);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting for the chunk index", interrupted);
        }
    }

    private static ReplacementLease lock(Lock lock) {
        lock.lock();
        return new ReplacementLease(lock);
    }

    public static final class ReplacementLease implements AutoCloseable {
        private final Lock lock;

        private ReplacementLease(Lock lock) {
            this.lock = lock;
        }

        @Override
        public void close() {
            lock.unlock();
        }
    }

    private static ReentrantReadWriteLock replacementLock(Path worldFolder) {
        return REPLACEMENT_LOCKS[Math.floorMod(
                worldFolder.toAbsolutePath().normalize().hashCode(), REPLACEMENT_LOCKS.length)];
    }

    public static void configureSqliteNativeDirectory() {
        ChunkDatabaseConnections.configureNativeDirectory();
    }

    /** Creates a current index for an explicitly new or staged save. */
    public static void initialize(Path worldFolder, String sourceId) throws SQLException {
        Objects.requireNonNull(sourceId, "sourceId");
        try (Connection connection = openWritableConnection(worldFolder)) {
            ChunkIndexStore.initialize(connection);
        }
    }

    /** Opens an existing current index. Schema migration belongs to the save transaction. */
    public static ChunkDatabase open(Path worldFolder, String sourceId) throws SQLException {
        Objects.requireNonNull(worldFolder, "worldFolder");
        Objects.requireNonNull(sourceId, "sourceId");
        if (!Files.isRegularFile(worldFolder.resolve(MirrorFormat.DATABASE_FILE)))
            throw new SQLException("Mirror chunk index is missing; recovery or migration is required");
        Connection connection = openWritableConnection(worldFolder);
        try {
            ChunkIndexStore.requireCurrent(connection);
            try (Statement statement = connection.createStatement()) {
                try (var mode = statement.executeQuery("PRAGMA journal_mode=DELETE")) {
                    if (!mode.next() || !"delete".equalsIgnoreCase(mode.getString(1)))
                        throw new SQLException("Chunk index cannot use main-file commits");
                }
                statement.execute("PRAGMA synchronous=FULL");
            }
            return new ChunkDatabase(connection, sourceId);
        } catch (SQLException | RuntimeException failure) {
            try {
                connection.close();
            } catch (SQLException close) {
                failure.addSuppressed(close);
            }
            throw failure;
        }
    }

    /** Opens a checked save-local connection. The caller owns initialization and closure. */
    public static Connection openWritableConnection(Path worldFolder) throws SQLException {
        Path database = worldFolder.resolve(MirrorFormat.DATABASE_FILE);
        try {
            requireSafeFiles(worldFolder);
            Files.createDirectories(database.getParent());
        } catch (IOException failure) {
            throw new SQLException("Cannot open chunk index: " + database, failure);
        }
        return ChunkDatabaseConnections.open("jdbc:sqlite:" + database.toAbsolutePath());
    }

    /** Bring an existing save index up to date. The caller holds the save's native write lease. */
    public static void upgradeExisting(Path worldFolder) throws SQLException, IOException {
        try (var ignored = lockForReplacement(worldFolder)) {
            requireSafeFiles(worldFolder);
            Path database = worldFolder.resolve(MirrorFormat.DATABASE_FILE);
            if (Files.notExists(database))
                throw new IOException("Cannot upgrade a missing chunk index: " + database);
            var writable = new SQLiteConfig();
            writable.setOpenMode(SQLiteOpenMode.READWRITE);
            writable.resetOpenMode(SQLiteOpenMode.CREATE);
            try (Connection connection = ChunkDatabaseConnections.open(
                         "jdbc:sqlite:" + database.toAbsolutePath(), writable.toProperties())) {
                if (ChunkIndexStore.schemaVersion(connection) == 0)
                    LegacyChunkIndex.migrate(connection);
                else
                    ChunkIndexStore.initialize(connection);
                ChunkIndexStore.requireCurrent(connection);
            }
        }
    }

    /** Closes the WAL generation before a paired metadata/index file replacement. */
    public static void checkpointForReplacement(Path worldFolder) throws SQLException, IOException {
        requireSafeFiles(worldFolder);
        Path database = worldFolder.resolve(MirrorFormat.DATABASE_FILE);
        if (Files.notExists(database))
            return;
        var config = new SQLiteConfig();
        config.setOpenMode(SQLiteOpenMode.READWRITE);
        config.resetOpenMode(SQLiteOpenMode.CREATE);
        try (var connection = ChunkDatabaseConnections.open(
                     "jdbc:sqlite:" + database.toAbsolutePath(), config.toProperties());
                var statement = connection.createStatement()) {
            statement.execute("PRAGMA synchronous=FULL");
            try (var result = statement.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
                if (result.next() && result.getInt(1) != 0)
                    throw new SQLException("Chunk index is busy during replacement checkpoint");
            }
            try (var result = statement.executeQuery("PRAGMA journal_mode=DELETE")) {
                if (!result.next() || !"delete".equalsIgnoreCase(result.getString(1)))
                    throw new SQLException("Cannot retire chunk index WAL generation");
            }
        }
        for (String suffix : List.of("-wal", "-shm", "-journal"))
            if (Files.exists(database.resolveSibling(database.getFileName() + suffix)))
                throw new IOException("Chunk index sidecar remains during replacement: " + suffix);
    }

    /** Copy one consistent SQLite snapshot into an empty staging path, including committed WAL rows. */
    public static boolean snapshot(Path sourceWorld, Path stagingWorld) throws IOException, SQLException {
        requireSafeFiles(sourceWorld);
        Path source = sourceWorld.resolve(MirrorFormat.DATABASE_FILE).toAbsolutePath().normalize();
        if (Files.notExists(source))
            return false;
        requireSafeFiles(stagingWorld);
        Path target = stagingWorld.resolve(MirrorFormat.DATABASE_FILE).toAbsolutePath().normalize();
        if (!Files.notExists(target))
            throw new IOException("Chunk index staging destination already exists: " + target);
        Files.createDirectories(target.getParent());
        SQLiteConfig readOnly = new SQLiteConfig();
        readOnly.setReadOnly(true);
        try (Connection connection =
                        ChunkDatabaseConnections.open("jdbc:sqlite:" + source, readOnly.toProperties());
                var statement = connection.prepareStatement("VACUUM INTO ?")) {
            statement.setString(1, target.toString());
            statement.execute();
        }
        return true;
    }

    /** SQLite works in a short, private path before its closed copy joins the save transaction. */
    static boolean stageWithoutSeedGenerated(Path world, Path staged, String sourceId,
            Map<String, Set<ChunkPos>> removed) throws IOException, SQLException {
        if (removed.isEmpty())
            return false;
        Path workspace = Files.createTempDirectory("wm-index-");
        try {
            if (!snapshot(world, workspace))
                return false;
            try (var db = open(workspace, sourceId)) {
                for (var entry : removed.entrySet()) db.removeSeedGenerated(entry.getKey(), entry.getValue());
            }
            Path copy = workspace.resolve(MirrorFormat.DATABASE_FILE);
            if (Files.exists(copy.resolveSibling(copy.getFileName() + "-wal"))
                    || Files.exists(copy.resolveSibling(copy.getFileName() + "-journal")))
                throw new IOException("Staged SQLite index did not checkpoint");
            Path result = staged.resolve(MirrorFormat.DATABASE_FILE);
            Files.createDirectories(result.getParent());
            FileProof.copyVerified(copy, result);
            return true;
        } finally {
            Path copy = workspace.resolve(MirrorFormat.DATABASE_FILE);
            for (String suffix : List.of("-journal", "-wal", "-shm", ""))
                Files.deleteIfExists(copy.resolveSibling(copy.getFileName() + suffix));
            Files.deleteIfExists(copy.getParent());
            Files.delete(workspace);
        }
    }

    private static void requireSafeFiles(Path worldFolder) throws IOException {
        Path database = worldFolder.resolve(MirrorFormat.DATABASE_FILE);
        FileProof.requirePlainDirectory(worldFolder);
        FileProof.requirePlainDirectory(database.getParent());
        for (String suffix : List.of("", "-wal", "-shm", "-journal")) {
            FileProof.requirePlainFileIfPresent(database.resolveSibling(database.getFileName() + suffix));
        }
    }

    /** Unavailable durability/priority evidence must defer writes, not authorize them. */
    public io.github.billstark001.worldmirror.format.ChunkUpdatePolicy.Assessment assessUpdate(
            io.github.billstark001.worldmirror.format.ChunkUpdate incoming) throws SQLException {
        return store.assessUpdate(incoming);
    }

    public boolean removeUnreadableUpdates(String dimension, Set<ChunkPos> chunks) {
        if (chunks.isEmpty())
            return true;
        try {
            store.removeUnreadableUpdates(dimension, coordinates(chunks));
            return true;
        } catch (SQLException e) {
            WMLogger.warn("Unreadable chunk durability cleanup failed dimension=" + dimension
                            + " chunks=" + chunks.size(),
                    e);
            return false;
        }
    }

    public void recordSeedGeneratedIfMissing(String dimension, Set<ChunkPos> chunks) throws SQLException {
        store.recordSeedGeneratedIfMissing(dimension, coordinates(chunks));
    }

    public void removeSeedGenerated(String dimension, Set<ChunkPos> chunks) throws SQLException {
        store.removeSeedGenerated(dimension, coordinates(chunks));
    }

    private static Set<ChunkCoordinate> coordinates(Set<ChunkPos> chunks) {
        return chunks.stream().map(ChunkDatabase::coordinate).collect(Collectors.toSet());
    }

    private static ChunkCoordinate coordinate(ChunkPos chunk) {
        // Region and local accessors are stable across the ChunkPos class/record
        // transition, and unlike block coordinates retain all 32 coordinate bits.
        return new ChunkCoordinate(chunk.getRegionX() * ChunkPos.REGION_SIZE + chunk.getRegionLocalX(),
                chunk.getRegionZ() * ChunkPos.REGION_SIZE + chunk.getRegionLocalZ());
    }

    public ChunkRecord queryChunk(String dimension, ChunkPos chunk) throws SQLException {
        var pos = coordinate(chunk);
        var row = store.queryChunk(dimension, pos.x(), pos.z());
        return row;
    }

    public List<ChunkRecord> queryRegion(String dimension, int regionX, int regionZ) throws SQLException {
        return store.queryRegion(dimension, regionX, regionZ);
    }

    public Map<String, Integer> sourcePriorities(String dimension) throws SQLException {
        return store.sourcePriorities(dimension);
    }

    /** Publishes complete verified records only while every expected row still matches. */
    public Set<ChunkPos> publishVerified(String dimension, Map<ChunkPos, ChunkRecord> expected,
            Map<ChunkPos, ChunkRecord> saved) throws SQLException {
        Map<ChunkCoordinate, ChunkRecord> previous = new HashMap<>();
        Map<ChunkCoordinate, ChunkRecord> next = new HashMap<>();
        expected.forEach((pos, row) -> previous.put(coordinate(pos), row));
        saved.forEach((pos, row) -> next.put(coordinate(pos), row));
        return store.publishVerified(dimension, previous, next)
                .stream()
                .map(pos -> new ChunkPos(pos.x(), pos.z()))
                .collect(Collectors.toSet());
    }

    /** Returns -1 only for an absent index; invalid indexes remain errors. */
    public static int schemaVersionReadOnly(Path worldFolder) throws SQLException {
        return withReadOnlyConnection(worldFolder, -1, connection -> {
            int version = ChunkIndexStore.schemaVersion(connection);
            if (version == ChunkIndexStore.SCHEMA_VERSION)
                ChunkIndexStore.requireCurrent(connection);
            return version;
        });
    }

    public List<ChunkRecord> queryAll(String dimension) throws SQLException {
        return store.queryAll(dimension);
    }

    /** Missing indexes are empty; unreadable indexes have no trustworthy empty result. */
    public static List<ChunkRecord> queryAllReadOnly(Path worldFolder, String sourceId, String dimension)
            throws SQLException {
        return queryReadOnly(worldFolder, sourceId, dimension, false);
    }

    public static List<ChunkRecord> queryVisibleReadOnly(Path worldFolder, String sourceId, String dimension)
            throws SQLException {
        return queryReadOnly(worldFolder, sourceId, dimension, true);
    }

    public static List<ChunkRecord> queryRegionReadOnly(Path worldFolder, String sourceId, String dimension,
            int regionX, int regionZ) throws SQLException {
        return withReadOnlyIndex(
                worldFolder, sourceId, List.of(), index -> index.queryRegion(dimension, regionX, regionZ));
    }

    private static List<ChunkRecord> queryReadOnly(
            Path worldFolder, String sourceId, String dimension, boolean visibleOnly) throws SQLException {
        return withReadOnlyIndex(worldFolder, sourceId, List.of(),
                index -> visibleOnly ? index.queryVisible(dimension) : index.queryAll(dimension));
    }

    /** Returns -1 when the durable count cannot be read. */
    public static int countAllReadOnly(Path worldFolder, String sourceId) {
        return countReadOnly(worldFolder, sourceId, false);
    }

    public static int countVisibleReadOnly(Path worldFolder, String sourceId) {
        return countReadOnly(worldFolder, sourceId, true);
    }

    private static int countReadOnly(Path worldFolder, String sourceId, boolean visibleOnly) {
        try {
            return withReadOnlyIndex(
                    worldFolder, sourceId, 0, index -> visibleOnly ? index.countVisible() : index.countAll());
        } catch (SQLException e) {
            WMLogger.warnRateLimited(
                    "db-count-read-only", 30_000L, "Read-only chunk count failed world=" + worldFolder, e);
            return -1;
        }
    }

    @FunctionalInterface
    private interface Read<T> {
        T query(ChunkIndexStore index) throws SQLException;
    }

    private static <T> T withReadOnlyIndex(Path worldFolder, String sourceId, T missing, Read<T> read)
            throws SQLException {
        return withReadOnlyConnection(
                worldFolder, missing, connection -> read.query(new ChunkIndexStore(connection, sourceId)));
    }

    /** Returns the sole saved index namespace, or null if there are no index rows. */
    static String readOrphanNamespace(Path worldFolder) throws SQLException {
        return withReadOnlyConnection(worldFolder, null, connection -> {
            try (var statement = connection.createStatement();
                    var rows = statement.executeQuery("SELECT DISTINCT source FROM chunks LIMIT 2")) {
                if (!rows.next())
                    return null;
                String source = rows.getString(1);
                if (source == null || source.isBlank() || source.chars().anyMatch(Character::isISOControl)
                        || rows.next())
                    throw new SQLException("Cannot identify one saved chunk index namespace");
                return source;
            }
        });
    }

    @FunctionalInterface
    private interface ReadConnection<T> {
        T query(Connection connection) throws SQLException;
    }

    private static <T> T withReadOnlyConnection(Path worldFolder, T missing, ReadConnection<T> read)
            throws SQLException {
        try (var ignored = lock(replacementLock(worldFolder).readLock())) {
            Path database = worldFolder.resolve(MirrorFormat.DATABASE_FILE);
            try {
                requireSafeFiles(worldFolder);
            } catch (IOException failure) {
                throw new SQLException("Cannot open chunk index: " + database, failure);
            }
            if (Files.notExists(database))
                return missing;
            return readHistoricalConnection(worldFolder, database, read);
        }
    }

    private static <T> T readHistoricalConnection(Path worldFolder, Path database, ReadConnection<T> read)
            throws SQLException {
        try {
            if (!hasJournal(database))
                return readConnection(database, read);
            try (var snapshot = SeedIndexSnapshot.open(worldFolder, () -> {})) {
                if (snapshot.root() == null)
                    throw new IOException("Chunk index disappeared during read");
                return readConnection(snapshot.root().resolve(MirrorFormat.DATABASE_FILE), read);
            }
        } catch (IOException failure) {
            throw new SQLException("Cannot isolate historical chunk index journals", failure);
        }
    }

    private static boolean hasJournal(Path database) throws IOException {
        for (String suffix : List.of("-wal", "-journal")) {
            Path sidecar = database.resolveSibling(database.getFileName() + suffix);
            if (Files.exists(sidecar) && Files.size(sidecar) > 0)
                return true;
        }
        return false;
    }

    private static <T> T readConnection(Path database, ReadConnection<T> read) throws SQLException {
        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(true);
        try (Connection connection = ChunkDatabaseConnections.open(
                     "jdbc:sqlite:" + database.toAbsolutePath(), config.toProperties())) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA query_only=TRUE");
            }
            return read.query(connection);
        }
    }

    @Override
    public void close() {
        try {
            connection.close();
        } catch (SQLException e) {
            WMLogger.warn("Chunk database close failed", e);
        }
    }
}
