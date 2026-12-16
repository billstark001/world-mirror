package io.github.billstark001.worldmirror.download;

import io.github.billstark001.worldmirror.util.WMLogger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

/** Owns SQLite driver initialization and process-local native extraction. */
final class ChunkDatabaseConnections {
    private static final Object SQLITE_INIT_LOCK = new Object();
    private static volatile boolean sqliteNativeDirectoryConfigured;
    private static volatile boolean sqliteDriverLoaded;
    private ChunkDatabaseConnections() {}
    static void configureNativeDirectory() {
        synchronized (SQLITE_INIT_LOCK) {
            configureSqliteNativeDirectoryLocked();
        }
    }
    static Connection open(String url) throws SQLException {
        synchronized (SQLITE_INIT_LOCK) {
            ensureSqliteDriverReadyLocked();
            return DriverManager.getConnection(url);
        }
    }

    static Connection open(String url, Properties properties) throws SQLException {
        synchronized (SQLITE_INIT_LOCK) {
            ensureSqliteDriverReadyLocked();
            return DriverManager.getConnection(url, properties);
        }
    }

    private static void ensureSqliteDriverReadyLocked() throws SQLException {
        configureSqliteNativeDirectoryLocked();
        if (sqliteDriverLoaded)
            return;
        try {
            Class.forName("org.sqlite.JDBC");
            sqliteDriverLoaded = true;
        } catch (ClassNotFoundException e) {
            throw new SQLException("SQLite JDBC driver is not available", e);
        }
    }

    private static void configureSqliteNativeDirectoryLocked() {
        if (sqliteNativeDirectoryConfigured)
            return;
        if (System.getProperty("org.sqlite.tmpdir") == null) {
            Path nativeDir = Paths.get(System.getProperty("java.io.tmpdir"), "worldmirror-sqlite-native",
                    Long.toString(ProcessHandle.current().pid()));
            try {
                Files.createDirectories(nativeDir);
                System.setProperty("org.sqlite.tmpdir", nativeDir.toAbsolutePath().toString());
                WMLogger.debug("SQLite native temp dir: " + nativeDir.toAbsolutePath());
            } catch (Exception e) {
                WMLogger.warn("SQLite native temp directory setup failed path=" + nativeDir, e);
            }
        }
        sqliteNativeDirectoryConfigured = true;
    }
}
