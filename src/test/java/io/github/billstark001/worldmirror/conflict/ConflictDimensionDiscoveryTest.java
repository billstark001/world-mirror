package io.github.billstark001.worldmirror.conflict;

import net.minecraft.SharedConstants;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ConflictDimensionDiscoveryTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void missingConflictStoreIsReadWithoutCreatingAnything(@TempDir Path world) throws Exception {
        assertEquals(Set.of(), ConflictManager.listDimensions(world));
        assertFalse(Files.exists(world.resolve("conflict_chunks")));
    }

    @Test
    void discoversVanillaAndNestedCustomDimensionsWithoutDecodingTerrain(@TempDir Path world)
            throws Exception {
        var custom = ResourceKey.create(Registries.DIMENSION, Identifier.parse("example:below/caverns"));
        var expected = Set.of(Level.OVERWORLD, Level.NETHER, Level.END, custom);
        for (var dimension : expected) {
            var directory = ConflictManager.getConflictDir(world, dimension);
            Files.createDirectories(directory);
            Files.createFile(directory.resolve("r.-2.3.mca"));
            Files.writeString(directory.resolve("unrelated.txt"), "preserve");
        }
        assertEquals(expected, ConflictManager.listDimensions(world));
        assertEquals("preserve",
                Files.readString(ConflictManager.getConflictDir(world, custom).resolve("unrelated.txt")));
    }
}
