package io.github.billstark001.worldmirror.legacy;

import io.github.billstark001.worldmirror.format.internal.ChunkIndexSchema;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Set;

/** Explicit schema-zero migration and its read-only projection. */
public final class LegacyChunkIndex {
    private static final Set<String> COLUMNS =
            Set.of("source", "dimension", "x", "y", "update_time", "update_source");

    private LegacyChunkIndex() {}

    public static boolean isLegacy(Connection connection) throws SQLException {
        return ChunkIndexSchema.version(connection) == 0
                && ChunkIndexSchema.columns(connection, "chunks").equals(COLUMNS)
                && ChunkIndexSchema.matchesShape(connection, "chunks",
                        "source:TEXT:1:1,dimension:TEXT:1:2,x:INTEGER:1:3,y:INTEGER:1:4,"
                                + "update_time:INTEGER:1:0,update_source:TEXT:1:0")
                && ChunkIndexSchema.matchesShape(connection, "update_sources",
                        "update_source:TEXT:0:1,priority:INTEGER:1:0,"
                                + "apply_to_source:TEXT:0:0,apply_to_dimension:TEXT:0:0");
    }

    public static void migrate(Connection connection) throws SQLException {
        if (!isLegacy(connection))
            throw new SQLException("Expected a complete schema-zero chunk index");
        ChunkIndexSchema.migrateLegacy(connection);
    }

    /** The SQL projection does not synthesize edit ownership or baselines, and executes no DDL. */
    public static String projection(Connection connection) throws SQLException {
        if (!isLegacy(connection))
            throw new SQLException("Unsupported legacy chunk index layout");
        return "x,y,update_time,update_source,NULL AS edit_revision,NULL AS payload_digest,NULL AS completed_at,"
                + "NULL AS base_origin,NULL AS base_source,NULL AS base_time,NULL AS base_digest";
    }
}
