package io.github.billstark001.worldmirror.io;

import net.minecraft.SharedConstants;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SharedBinaryTest {
    @Test
    void runsAgainstRequestedMinecraftAndTheOriginalDistributable() throws Exception {
        SharedConstants.tryDetectVersion();
        assertEquals(
                System.getProperty("worldmirror.test.minecraft"), SharedConstants.getCurrentVersion().name());
        String expected = System.getProperty("worldmirror.test.binary");
        if (expected != null) {
            var source = MirrorWorldgenAssets.class.getProtectionDomain().getCodeSource();
            assertEquals(Path.of(expected).toRealPath(), Path.of(source.getLocation().toURI()).toRealPath());
        }
    }
}
