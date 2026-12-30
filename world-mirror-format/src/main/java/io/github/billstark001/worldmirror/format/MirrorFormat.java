package io.github.billstark001.worldmirror.format;

/** Stable paths and markers shared by World Mirror save readers and writers. */
public final class MirrorFormat {
    public static final String METADATA_FILE = "worldmirror_meta.json";
    public static final String DATABASE_FILE = "data/world_mirror.sqlite";
    public static final String FORMAT = "worldmirror";
    public static final String ATTACHMENTS = "fabric:attachments";
    public static final int METADATA_SCHEMA = 3;
    public static final int WORLDGEN_SCHEMA = 1;

    public static final String NORMAL_GENERATION_PRESET = "minecraft:normal";
    private static final java.util.regex.Pattern SETTINGS_DIGEST =
            java.util.regex.Pattern.compile("[0-9a-f]{64}");

    private MirrorFormat() {}

    public static java.util.UUID parseSeedEpoch(String value) {
        var epoch = java.util.UUID.fromString(value);
        if (!epoch.toString().equals(value))
            throw new IllegalArgumentException("Invalid seed epoch");
        return epoch;
    }

    /** Structural invariants shared by readers. Each host decides which revisions it can write. */
    public static void validateGeneration(String mode, int revision, int assetRevision, int dataVersion,
            int cleanupRevision, String preset, String settingsDigest, java.util.UUID epoch,
            boolean blendTerrain) {
        if (revision < 0 || assetRevision < 0 || dataVersion < 0 || cleanupRevision < 0)
            throw new IllegalArgumentException("Invalid mirror generation");
        if ("SEEDED".equals(mode)) {
            if (!NORMAL_GENERATION_PRESET.equals(preset) || settingsDigest == null
                    || !SETTINGS_DIGEST.matcher(settingsDigest).matches() || epoch == null)
                throw new IllegalArgumentException("Invalid seeded mirror generation");
        } else if (!"VOID".equals(mode) || preset != null || settingsDigest != null || epoch != null
                || blendTerrain) {
            throw new IllegalArgumentException("Invalid void mirror generation");
        }
    }
}
