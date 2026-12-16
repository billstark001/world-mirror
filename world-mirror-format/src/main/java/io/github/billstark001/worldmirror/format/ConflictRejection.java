package io.github.billstark001.worldmirror.format;

import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkCoordinate;
import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;

/** A dormant persistence contract for an explicit KEEP decision against an exact local state. */
public record ConflictRejection(String dimension, ChunkCoordinate coordinate, ChunkRecord previousIndex,
        String localDigest, String incomingOrigin, String incomingSource, String incomingDigest) {
    public ConflictRejection {
        ChunkValues.text(dimension, "dimension");
        java.util.Objects.requireNonNull(coordinate, "coordinate");
        if (previousIndex != null
                && (coordinate.x() != previousIndex.x() || coordinate.z() != previousIndex.z()))
            throw new IllegalArgumentException("Rejection row has different coordinates");
        if (localDigest != null)
            ChunkValues.payloadDigest(localDigest);
        ChunkValues.origin(incomingOrigin);
        ChunkValues.text(incomingSource, "incoming source");
        ChunkValues.inputDigest(incomingDigest);
    }
}
