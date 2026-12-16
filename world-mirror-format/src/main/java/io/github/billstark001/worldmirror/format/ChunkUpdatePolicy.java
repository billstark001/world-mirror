package io.github.billstark001.worldmirror.format;

import io.github.billstark001.worldmirror.format.ChunkIndexStore.ChunkRecord;

import java.util.Map;
import java.util.Objects;

/** Read-only update assessment; this class never applies a conflict strategy. */
public final class ChunkUpdatePolicy {
    private ChunkUpdatePolicy() {}

    public enum Reason {
        UNINDEXED,
        ELIGIBLE,
        STALE,
        UNCHANGED_INPUT,
        PRIORITY_BLOCKED,
        BASE_UNKNOWN,
        UNKNOWN_SOURCE
    }
    public enum Destination { MISSING, EMPTY, PRESENT }
    public enum WritePolicy { LIVE_SYNC, FILL_EMPTY, REPLACE_OLDER }
    public enum Action { WRITE, RESOLVE_CONFLICT, PRESERVE, REPAIR_INDEX }

    public record Assessment(Reason reason, ChunkRecord previousIndex) {
        public Assessment {
            Objects.requireNonNull(reason, "reason");
            if ((reason == Reason.UNINDEXED) != (previousIndex == null))
                throw new IllegalArgumentException("Assessment does not match index presence");
        }
    }

    public static Assessment assess(
            ChunkUpdate incoming, ChunkRecord existing, Map<String, Integer> priorities) {
        Objects.requireNonNull(incoming, "incoming");
        Objects.requireNonNull(priorities, "priorities");
        if (existing == null)
            return new Assessment(Reason.UNINDEXED, null);
        if (incoming.coordinate().x() != existing.x() || incoming.coordinate().z() != existing.z())
            throw new IllegalArgumentException("Index row has different chunk coordinates");
        return new Assessment(reason(incoming, existing, priorities), existing);
    }

    private static Reason reason(
            ChunkUpdate incoming, ChunkRecord existing, Map<String, Integer> priorities) {
        boolean comparable = incoming.logicalOrigin() != null
                && incoming.logicalOrigin().equals(existing.baseOrigin())
                && incoming.updateSource().equals(existing.baseSource());
        if (incoming.logicalOrigin() == null && incoming.inputDigest() == null
                && incoming.captureTime() <= existing.updateTime())
            return Reason.STALE;
        if (comparable && incoming.captureTime() <= existing.baseTime())
            return Reason.STALE;
        Integer previousPriority = priorities.get(existing.updateSource());
        Integer incomingPriority = priorities.get(incoming.updateSource());
        if (previousPriority == null || incomingPriority == null)
            return Reason.UNKNOWN_SOURCE;
        if (comparable && incoming.inputDigest().equals(existing.baseDigest()))
            return Reason.UNCHANGED_INPUT;
        if (previousPriority < incomingPriority)
            return existing.baseOrigin() == null ? Reason.BASE_UNKNOWN : Reason.PRIORITY_BLOCKED;
        return Reason.ELIGIBLE;
    }

    /** Keep existing write policies conservative; assessment does not activate new conflict behavior. */
    public static Action decide(WritePolicy policy, Destination destination, Assessment assessment) {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(assessment, "assessment");
        if (policy == WritePolicy.LIVE_SYNC) {
            if (assessment.reason() == Reason.UNINDEXED || assessment.reason() == Reason.ELIGIBLE)
                return Action.RESOLVE_CONFLICT;
            return destination == Destination.MISSING ? Action.REPAIR_INDEX : Action.PRESERVE;
        }
        if (destination != Destination.PRESENT)
            return Action.WRITE;
        return policy == WritePolicy.REPLACE_OLDER && assessment.reason() == Reason.ELIGIBLE
                ? Action.WRITE
                : Action.PRESERVE;
    }
}
