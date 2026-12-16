package io.github.billstark001.worldmirror.format;

import java.util.UUID;

/** Validation shared by the wire, SQL, and policy boundaries. */
final class ChunkValues {
    private ChunkValues() {}

    static String text(String value, String field) {
        if (value == null || value.isBlank() || value.length() > 4096
                || value.chars().anyMatch(Character::isISOControl)
                || value.codePoints().anyMatch(
                        code -> code >= Character.MIN_SURROGATE && code <= Character.MAX_SURROGATE))
            throw new IllegalArgumentException("Invalid " + field);
        return value;
    }

    static String origin(String value) {
        text(value, "logical origin");
        if (WorldLineage.kindOfId(value) == null
                || WorldLineage.kindOfId(value) == WorldLineage.Kind.UNRESOLVED)
            throw new IllegalArgumentException("Unresolved logical origin");
        return value;
    }

    static String payloadDigest(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Invalid payload digest");
        return value;
    }

    static String inputDigest(String value) {
        if (value == null || !value.matches("v1:[0-9a-f]{64}"))
            throw new IllegalArgumentException("Unsupported input digest");
        return value;
    }

    static String revision(String value) {
        if (value == null || !UUID.fromString(value).toString().equals(value))
            throw new IllegalArgumentException("Invalid edit revision");
        return value;
    }

    static long time(long value) {
        if (value < 0)
            throw new IllegalArgumentException("Negative chunk time");
        return value;
    }
}
