package io.github.billstark001.worldmirror.legacy;

import io.github.billstark001.worldmirror.download.ChunkDatabase;
import io.github.billstark001.worldmirror.download.WorldMetadata;
import io.github.billstark001.worldmirror.format.MirrorFormat;
import io.github.billstark001.worldmirror.format.ChunkIndexStore;
import io.github.billstark001.worldmirror.io.WorldWriteLock;
import io.github.billstark001.worldmirror.util.FileProof;
import io.github.billstark001.worldmirror.util.FileTransaction;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Objects;

/** Publishes upgraded legacy timestamps and canonical metadata in one recoverable file transaction. */
public final class WorldMetadataUpgrade {
    private WorldMetadataUpgrade() {}

    public static WorldMetadata upgrade(Path worldFolder, String nodeId, String parentNodeId)
            throws IOException {
        return upgrade(worldFolder, nodeId, parentNodeId, null);
    }

    /** Uses the optional inspected legacy document as the precondition for publishing a planned identity. */
    public static WorldMetadata upgrade(Path worldFolder, String nodeId, String parentNodeId,
            LegacyWorldMetadata expected) throws IOException {
        if (!Files.isDirectory(worldFolder, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Mirror folder is missing or not a plain directory: " + worldFolder);
        }
        try (WorldWriteLock ignored = WorldWriteLock.acquire(worldFolder);
                var indexLease = ChunkDatabase.lockForReplacement(worldFolder)) {
            LegacyWorldMetadata legacy = LegacyWorldMetadata.read(worldFolder);
            if (legacy == null) {
                WorldMetadata current =
                        WorldMetadata.loadIfPresent(worldFolder)
                                .orElseThrow(
                                        () -> new IOException("Mirror metadata is missing: " + worldFolder));
                if (!Objects.equals(nodeId, current.nodeId)
                        || !Objects.equals(parentNodeId, current.parentNodeId)
                        || (expected != null && !expected.sourceId().equals(current.sourceId))) {
                    throw new IOException("Mirror identity changed before metadata upgrade: " + worldFolder);
                }
                try {
                    if (ChunkDatabase.schemaVersionReadOnly(worldFolder) != ChunkIndexStore.SCHEMA_VERSION)
                        throw new IOException("Current mirror index requires recovery: " + worldFolder);
                } catch (SQLException failure) {
                    throw new IOException("Current mirror index is unreadable: " + worldFolder, failure);
                }
                return current;
            }
            if (expected != null && !expected.equals(legacy)) {
                throw new IOException("Mirror metadata changed before upgrade: " + worldFolder);
            }
            WorldMetadata metadata = legacy.upgrade(nodeId, parentNodeId);
            backupLegacyDocument(worldFolder, legacy);
            try (var transaction = new FileTransaction(worldFolder)) {
                ChunkDatabase.checkpointForReplacement(worldFolder);
                Path index = worldFolder.resolve(MirrorFormat.DATABASE_FILE);
                String originalIndex = Files.notExists(index) ? null : FileProof.sha256(index);
                Path staged = transaction.stagingDirectory();
                if (ChunkDatabase.snapshot(worldFolder, staged)) {
                    backupIndex(worldFolder, staged.resolve(MirrorFormat.DATABASE_FILE));
                    ChunkDatabase.upgradeExisting(staged);
                } else {
                    ChunkDatabase.initialize(staged, legacy.sourceId());
                }
                try (var connection = ChunkDatabase.openWritableConnection(staged)) {
                    ChunkIndexStore.initialize(connection);
                    LegacyChunkTimes.importInto(connection, legacy.sourceId(), legacy.chunkUpdateTimes());
                }
                if (!metadata.save(staged))
                    throw new IOException("Cannot stage upgraded metadata: " + worldFolder);
                if (!legacy.version().equals(
                            FileProof.version(worldFolder.resolve(MirrorFormat.METADATA_FILE))))
                    throw new IOException("Mirror metadata changed before upgrade commit: " + worldFolder);
                ChunkDatabase.checkpointForReplacement(worldFolder);
                boolean unchanged = originalIndex == null
                        ? Files.notExists(index)
                        : Files.isRegularFile(index) && originalIndex.equals(FileProof.sha256(index));
                if (!unchanged)
                    throw new IOException("Mirror index changed before upgrade commit: " + worldFolder);
                transaction.commit(java.util.Map.of(Path.of(MirrorFormat.METADATA_FILE),
                        staged.resolve(MirrorFormat.METADATA_FILE), Path.of(MirrorFormat.DATABASE_FILE),
                        staged.resolve(MirrorFormat.DATABASE_FILE)));
            } catch (SQLException failure) {
                throw new IOException("Cannot migrate legacy chunk timestamps: " + worldFolder, failure);
            }
            return metadata;
        }
    }

    private static void backupIndex(Path world, Path snapshot) throws IOException {
        Path backups = world.resolve("backups");
        String digest = FileProof.sha256(snapshot);
        Path relative = Path.of("worldmirror-index-legacy-" + digest + ".sqlite");
        Path destination = backups.resolve(relative);
        if (Files.exists(destination)) {
            FileProof.requirePlainFile(destination);
            if (!digest.equals(FileProof.sha256(destination)))
                throw new IOException("Legacy index backup changed: " + destination);
            return;
        }
        try (var transaction = new FileTransaction(backups)) {
            Path staged = transaction.stagingDirectory().resolve(relative);
            FileProof.copyVerified(snapshot, staged);
            transaction.commit(java.util.Map.of(relative, staged));
        }
    }

    private static void backupLegacyDocument(Path world, LegacyWorldMetadata legacy) throws IOException {
        Path metadata = world.resolve(MirrorFormat.METADATA_FILE);
        Path backups = world.resolve("backups");
        FileProof.requirePlainDirectory(backups);
        if (Files.notExists(backups, LinkOption.NOFOLLOW_LINKS))
            Files.createDirectory(backups);
        try (var transaction = new FileTransaction(backups)) {
            Path staged = transaction.stagingDirectory().resolve(MirrorFormat.METADATA_FILE);
            String digest = FileProof.copyVerified(metadata, staged);
            if (!legacy.version().equals(FileProof.version(metadata))) {
                throw new IOException("Mirror metadata changed before backup: " + metadata);
            }
            Path name = Path.of("worldmirror-meta-v1-" + digest + ".json");
            Path backup = backups.resolve(name);
            if (!Files.notExists(backup, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)
                        || !digest.equals(FileProof.sha256(backup))) {
                    throw new IOException("Existing mirror metadata backup differs: " + backup);
                }
                return;
            }
            transaction.commit(java.util.Map.of(name, staged));
        }
    }
}
