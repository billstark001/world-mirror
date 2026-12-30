package io.github.billstark001.worldmirror.download;

import io.github.billstark001.worldmirror.legacy.LegacyVoidChunkCleanup;
import io.github.billstark001.worldmirror.legacy.LegacyWorldRecovery;
import io.github.billstark001.worldmirror.io.MirrorWorldgenAssets;
import io.github.billstark001.worldmirror.io.MirrorTarget;
import io.github.billstark001.worldmirror.io.WorldStructureCreator;
import io.github.billstark001.worldmirror.io.WorldWriteLock;
import io.github.billstark001.worldmirror.util.WMLogger;
import io.github.billstark001.worldmirror.util.FileTransaction;
import io.github.billstark001.worldmirror.util.FileProof;
import io.github.billstark001.worldmirror.util.WorldRecovery;
import io.github.billstark001.worldmirror.format.MirrorFormat;
import net.minecraft.SharedConstants;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Performs approved, offline mirror upgrades.  Export workers only inspect this
 * coordinator; they never invoke migration implicitly.
 */
public final class MirrorMigrationCoordinator {
    public record Result(boolean success, boolean changed, Path backup, String failure) {
        static Result success(boolean changed, Path backup) {
            return new Result(true, changed, backup, null);
        }

        static Result failure(String failure) {
            return new Result(false, false, null, failure);
        }
    }

    public enum Phase { SCANNING_VOID_CHUNKS, BACKING_UP, WRITING_WORLD_DATA, REMOVING_VOID_CHUNKS }

    @FunctionalInterface
    public interface ProgressListener {
        ProgressListener NONE = (phase, completed, total) -> {};

        void update(Phase phase, int completed, int total);
    }

    private MirrorMigrationCoordinator() {}

    public static MirrorMigrationPlan.Inspection inspect(Path worldFolder) {
        return MirrorMigrationPlan.inspect(
                worldFolder, SharedConstants.getCurrentVersion().dataVersion().version());
    }

    /** Writers must re-read native generator data under the save lease before authorizing a batch. */
    public static MirrorMigrationPlan.Inspection inspectFresh(Path worldFolder) {
        return MirrorMigrationPlan.inspect(
                worldFolder, SharedConstants.getCurrentVersion().dataVersion().version(), true);
    }

    /** Background entry checks recover interrupted transactions before classifying their files. */
    public static MirrorMigrationPlan.Inspection recoverAndInspect(Path worldFolder) throws IOException {
        if (needsRecovery(worldFolder)) {
            try (WorldWriteLock ignored = WorldWriteLock.acquire(worldFolder)) {
                return inspect(worldFolder);
            }
        }
        return inspect(worldFolder);
    }

    static boolean needsRecovery(Path worldFolder) throws IOException {
        return WorldRecovery.required(worldFolder) || LegacyWorldRecovery.hasPending(worldFolder);
    }

    /**
     * Upgrades an existing mirror after explicit user confirmation.  The caller
     * must ensure the world is not loaded by an integrated server.
     */
    public static Result migrateApproved(Path worldFolder) {
        return migrateApproved(worldFolder, ProgressListener.NONE);
    }

    public static Result migrateApproved(Path worldFolder, ProgressListener progress) {
        return migrateApproved(worldFolder, null, progress);
    }

    static Result migrateApproved(MirrorTarget target, ProgressListener progress) {
        return migrateApproved(target.folder(), target, progress);
    }

    private static Result migrateApproved(Path worldFolder, MirrorTarget target, ProgressListener progress) {
        ProgressListener observer = progress;
        ProgressListener safeProgress = (phase, completed, total) -> {
            try {
                observer.update(phase, completed, total);
            } catch (RuntimeException failure) {
                WMLogger.warnRateLimited(
                        "migration-progress", 30_000L, "Migration progress observer failed", failure);
            }
        };
        Path normalized = worldFolder.toAbsolutePath().normalize();
        try (WorldWriteLock ignored = WorldWriteLock.acquire(normalized);
                var indexLease = ChunkDatabase.lockForReplacement(normalized)) {
            Path metadataFile = normalized.resolve(MirrorFormat.METADATA_FILE);
            String inspectedMetadata = Files.isRegularFile(metadataFile, LinkOption.NOFOLLOW_LINKS)
                    ? FileProof.sha256(metadataFile)
                    : null;
            MirrorMigrationPlan.Inspection plan = inspectFresh(normalized);
            if (target != null && !target.matches(plan.metadata()))
                return reject(normalized, "mirror_identity_changed");
            if (plan.state() == MirrorMigrationPlan.State.CURRENT) {
                WMLogger.debug("Approved mirror upgrade skipped for an already current world=" + normalized);
                return Result.success(false, null);
            }
            if (plan.state() != MirrorMigrationPlan.State.OUTDATED || plan.metadata() == null) {
                return reject(
                        normalized, "mirror_not_migratable:" + plan.state().name().toLowerCase(Locale.ROOT));
            }
            WMLogger.info("Mirror upgrade started world=" + normalized + " generator=" + plan.worldgenWork()
                    + " terrain=" + plan.terrainWork());
            ChunkDatabase.checkpointForReplacement(normalized);
            Path indexFile = normalized.resolve(MirrorFormat.DATABASE_FILE);
            String originalIndex = Files.notExists(indexFile) ? null : FileProof.sha256(indexFile);

            LegacyVoidChunkCleanup.Plan voidCleanup;
            try {
                safeProgress.update(Phase.SCANNING_VOID_CHUNKS, 0, 1);
                voidCleanup = plan.terrainWork() == MirrorMigrationPlan.TerrainWork.REMOVE_LEGACY_VOID_CHUNKS
                        ? LegacyVoidChunkCleanup.plan(normalized,
                                  (completed, total)
                                          -> safeProgress.update(
                                                  Phase.SCANNING_VOID_CHUNKS, completed, total))
                        : LegacyVoidChunkCleanup.Plan.empty();
            } catch (Exception e) {
                WMLogger.warn("Failed to scan legacy void chunks in " + normalized, e);
                return Result.failure("legacy_void_scan_failed");
            }

            try (FileTransaction transaction = new FileTransaction(normalized)) {
                Path stagedWorld = transaction.stagingDirectory();
                Path backup;
                java.util.Map<Path, String> snapshot;
                try {
                    safeProgress.update(Phase.BACKING_UP, 0, 1);
                    // Snapshot each source once; the verified ZIP and edits share those exact bytes.
                    boolean worldData = plan.worldgenWork() != MirrorMigrationPlan.WorldgenWork.NONE
                            || plan.terrainWork() != MirrorMigrationPlan.TerrainWork.NONE;
                    snapshot = copyTouchedFiles(normalized, stagedWorld,
                            worldData ? touchedFiles(normalized, voidCleanup)
                                      : java.util.List.of(metadataFile));
                    if (ChunkDatabase.snapshot(normalized, stagedWorld))
                        snapshot.put(Path.of(MirrorFormat.DATABASE_FILE),
                                FileProof.sha256(stagedWorld.resolve(MirrorFormat.DATABASE_FILE)));
                    if (inspectedMetadata == null
                            || !inspectedMetadata.equals(snapshot.get(Path.of(MirrorFormat.METADATA_FILE)))) {
                        throw new IOException("Mirror metadata changed before backup: " + metadataFile);
                    }
                    backup = backupTouchedFiles(normalized, stagedWorld, snapshot);
                    safeProgress.update(Phase.BACKING_UP, 1, 1);
                } catch (Exception error) {
                    WMLogger.warn("Mirror migration backup failed world=" + normalized, error);
                    return Result.failure("backup_failed");
                }
                safeProgress.update(Phase.WRITING_WORLD_DATA, 0, 1);
                String worldName = displayName(normalized, plan.metadata());
                boolean ready = plan.worldgenWork() == MirrorMigrationPlan.WorldgenWork.NONE
                        || WorldStructureCreator.upgradeVoidWorld(stagedWorld, worldName);
                if (!ready)
                    return reject(normalized, "worldgen_write_failed");
                if (Files.notExists(stagedWorld.resolve(MirrorFormat.DATABASE_FILE)))
                    ChunkDatabase.initialize(stagedWorld, plan.metadata().sourceId);
                else
                    ChunkDatabase.upgradeExisting(stagedWorld);
                safeProgress.update(Phase.WRITING_WORLD_DATA, 1, 1);
                var stagedRegions = voidCleanup.regions()
                                            .stream()
                                            .map(region
                                                    -> new LegacyVoidChunkCleanup.RegionPlan(
                                                            stagedWorld.resolve(normalized.relativize(
                                                                    region.regionFile())),
                                                            region.chunkIndices()))
                                            .toList();
                LegacyVoidChunkCleanup.apply(new LegacyVoidChunkCleanup.Plan(stagedRegions),
                        (completed,
                                total) -> safeProgress.update(Phase.REMOVING_VOID_CHUNKS, completed, total));
                WorldMetadata metadata = plan.metadata();
                if (metadata.generation.mode() == WorldMetadata.GenerationMode.VOID
                        && (plan.worldgenWork() != MirrorMigrationPlan.WorldgenWork.NONE
                                || plan.terrainWork() != MirrorMigrationPlan.TerrainWork.NONE))
                    metadata.markWorldgenCurrent(SharedConstants.getCurrentVersion().dataVersion().version(),
                            MirrorWorldgenAssets.ASSET_REVISION);
                if (!metadata.save(stagedWorld))
                    return reject(normalized, "metadata_write_failed");
                var replacements = collectReplacements(stagedWorld);
                if (plan.worldgenWork() != MirrorMigrationPlan.WorldgenWork.NONE) {
                    var verified = io.github.billstark001.worldmirror.io.MirrorWorldgenCheck.inspectFresh(
                            stagedWorld);
                    if (verified.state()
                                    != io.github.billstark001.worldmirror.io.MirrorWorldgenCheck.State.CURRENT
                            || !WorldStructureCreator.hasRefreshedVoidAssets(stagedWorld))
                        return reject(normalized, "worldgen_verification_failed");
                }
                var documents = new java.util.HashSet<>(replacements.keySet());
                documents.remove(Path.of(MirrorFormat.DATABASE_FILE));
                verifyOriginals(normalized, documents, snapshot);
                ChunkDatabase.checkpointForReplacement(normalized);
                boolean indexMatches = originalIndex == null
                        ? Files.notExists(indexFile)
                        : Files.isRegularFile(indexFile) && originalIndex.equals(FileProof.sha256(indexFile));
                if (!indexMatches)
                    throw new IOException("Chunk index changed after migration snapshot: " + indexFile);
                transaction.commit(replacements);
                WMLogger.info("Mirror upgrade completed world=" + normalized + " backup=" + backup
                        + " files=" + replacements.size() + " cleanedRegions=" + stagedRegions.size());
                return Result.success(true, backup);
            }
        } catch (Exception error) {
            OperationFailures.report(normalized.toString(), "migration", normalized, error);
            return Result.failure(error instanceof net.minecraft.util.DirectoryLock.LockException
                            ? "world_locked"
                            : "migration_failed");
        }
    }

    private static java.util.Map<Path, Path> collectReplacements(Path stagedWorld) throws IOException {
        java.util.Map<Path, Path> replacements = new java.util.HashMap<>();
        try (var files = Files.walk(stagedWorld)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path relative = stagedWorld.relativize(file);
                if (publishable(relative))
                    replacements.put(relative, file);
            }
        }
        return replacements;
    }

    private static Result reject(Path world, String reason) {
        WMLogger.warn("Mirror upgrade could not proceed world=" + world + " reason=" + reason);
        return Result.failure(reason);
    }

    private static boolean publishable(Path relative) {
        for (Path part : relative) {
            String name = part.toString();
            if (name.startsWith(FileTransaction.PREFIX) || name.startsWith(FileTransaction.CLEANUP_PREFIX)
                    || name.equals("session.lock")
                    || name.equals(io.github.billstark001.worldmirror.util.WorldRecovery.MARKER))
                return false;
        }
        return true;
    }

    private static String displayName(Path worldFolder, WorldMetadata metadata) {
        Path name = worldFolder.getFileName();
        if (name != null && !name.toString().isBlank())
            return name.toString();
        return metadata.sourceId;
    }

    /** Creates a compact, recoverable backup of every file this migration may change. */
    static Path backupTouchedFiles(Path worldFolder, Path snapshot, java.util.Map<Path, String> expected)
            throws IOException {
        Path backupRoot = worldFolder.resolve("backups");
        FileProof.requirePlainDirectory(backupRoot);
        if (Files.notExists(backupRoot, LinkOption.NOFOLLOW_LINKS))
            Files.createDirectory(backupRoot);
        String timestamp = Instant.now().toString().replace(':', '-');
        Path archive = backupRoot.resolve("worldmirror-schema-backup-" + timestamp + ".zip");
        try (ZipOutputStream zip =
                        new ZipOutputStream(Files.newOutputStream(archive, StandardOpenOption.CREATE_NEW))) {
            for (Path relative : expected.keySet()) {
                zip.putNextEntry(new ZipEntry(relative.toString().replace('\\', '/')));
                Files.copy(snapshot.resolve(relative), zip);
                zip.closeEntry();
            }
        }
        java.util.Set<Path> verified = new java.util.HashSet<>();
        try (var zip = new java.util.zip.ZipInputStream(Files.newInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                Path relative = Path.of(entry.getName());
                var digest = io.github.billstark001.worldmirror.util.FileProof.sha256();
                new java.security.DigestInputStream(zip, digest)
                        .transferTo(java.io.OutputStream.nullOutputStream());
                zip.closeEntry();
                if (!verified.add(relative)
                        || !java.util.HexFormat.of()
                                .formatHex(digest.digest())
                                .equals(expected.get(relative))) {
                    throw new IOException(
                            "Migration backup content differs from the verified snapshot: " + relative);
                }
            }
        }
        if (verified.size() != expected.size())
            throw new IOException("Incomplete migration backup");
        return archive;
    }

    private static java.util.List<Path> touchedFiles(Path root, LegacyVoidChunkCleanup.Plan cleanup)
            throws IOException {
        java.util.Set<Path> files = new java.util.LinkedHashSet<>();
        for (String name : java.util.List.of("level.dat", MirrorFormat.METADATA_FILE,
                     "data/minecraft/world_gen_settings.dat", "data/minecraft/world_clocks.dat")) {
            addExistingFile(files, root, root.resolve(name));
        }
        Path pack = root.resolve("datapacks").resolve(MirrorWorldgenAssets.PACK_DIRECTORY);
        FileProof.requirePlainPath(root, pack);
        FileProof.requirePlainDirectory(pack);
        if (!Files.notExists(pack, LinkOption.NOFOLLOW_LINKS)) {
            try (var paths = Files.walk(pack)) {
                for (Path path : paths.toList()) {
                    if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                        FileProof.requirePlainDirectory(path);
                        continue;
                    }
                    addExistingFile(files, root, path);
                }
            }
        }
        for (var region : cleanup.regions()) {
            addExistingFile(files, root, region.regionFile());
            var coordinates =
                    io.github.billstark001.worldmirror.io.AnvilReader.coordinates(region.regionFile());
            for (var pos : io.github.billstark001.worldmirror.io.McaWriteSupport.listChunkPositions(
                         region.regionFile(), coordinates.x(), coordinates.z())) {
                Path payload = region.regionFile().getParent().resolve("c."
                        + (pos.getRegionX() * 32 + pos.getRegionLocalX()) + "."
                        + (pos.getRegionZ() * 32 + pos.getRegionLocalZ()) + ".mcc");
                addExistingFile(files, root, payload);
            }
        }
        return java.util.List.copyOf(files);
    }

    private static void addExistingFile(java.util.Set<Path> files, Path root, Path file) throws IOException {
        FileProof.requirePlainPath(root, file);
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS))
            return;
        FileProof.requirePlainFile(file);
        files.add(file);
    }

    static java.util.Map<Path, String> copyTouchedFiles(
            Path source, Path destination, java.util.List<Path> touched) throws IOException {
        java.util.Map<Path, String> hashes = new java.util.LinkedHashMap<>();
        for (Path file : touched) {
            Path relative = source.relativize(file);
            Path target = destination.resolve(relative);
            Files.createDirectories(target.getParent());
            hashes.put(relative, FileProof.copyVerified(file, target));
        }
        return hashes;
    }

    static void verifyOriginals(Path root, java.util.Set<Path> replacements,
            java.util.Map<Path, String> snapshot) throws IOException {
        for (Path relative : replacements) {
            Path file = root.resolve(relative);
            FileProof.requirePlainPath(root, file);
            String expected = snapshot.get(relative);
            boolean matches = expected == null ? Files.notExists(file, LinkOption.NOFOLLOW_LINKS)
                                               : Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                            && expected.equals(FileProof.sha256(file));
            if (!matches)
                throw new IOException("Migration input changed after backup: " + file);
        }
    }
}
