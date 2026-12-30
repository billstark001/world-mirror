package io.github.billstark001.worldmirror.format;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class GenerationMetadataTest {
    @Test
    void validatesStoredShapeBeforeApplyingHostRevisionRules() {
        MirrorFormat.validateGeneration("VOID", 0, 0, 0, 0, null, null, null, false);
        var epoch = MirrorFormat.parseSeedEpoch("16ce57f5-32df-4590-8d9b-1f05e079f044");
        MirrorFormat.validateGeneration(
                "SEEDED", 1, 0, 5023, 3, "minecraft:normal", "a".repeat(64), epoch, true);
        assertThrows(IllegalArgumentException.class, () -> MirrorFormat.parseSeedEpoch("1-2-3-4-5"));
        assertThrows(IllegalArgumentException.class,
                ()
                        -> MirrorFormat.validateGeneration(
                                "SEEDED", 1, 0, 5023, 3, "minecraft:normal", "bad", epoch, false));
        assertThrows(IllegalArgumentException.class,
                () -> MirrorFormat.validateGeneration("VOID", 1, 4, 5141, 3, null, null, epoch, false));
        assertThrows(IllegalArgumentException.class,
                () -> MirrorFormat.validateGeneration("UNKNOWN", 1, 0, 5023, 3, null, null, null, false));
    }
}
