package io.github.billstark001.worldmirror.format;

import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkCoordinate;

/** Incoming observation. A missing origin cannot establish or match a baseline. */
public record ChunkUpdate(String dimension, ChunkCoordinate coordinate, long captureTime, String updateSource,
        String logicalOrigin, String inputDigest) {
    public ChunkUpdate {
        ChunkValues.text(dimension, "dimension");
        java.util.Objects.requireNonNull(coordinate, "coordinate");
        ChunkValues.time(captureTime);
        ChunkValues.text(updateSource, "update source");
        if (logicalOrigin != null) {
            ChunkValues.origin(logicalOrigin);
            ChunkValues.inputDigest(inputDigest);
        } else if (inputDigest != null) {
            ChunkValues.inputDigest(inputDigest);
        }
    }
}
