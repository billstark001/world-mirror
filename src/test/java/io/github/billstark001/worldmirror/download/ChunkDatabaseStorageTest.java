package io.github.billstark001.worldmirror.download;
import io.github.billstark001.worldmirror.format.MirrorFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import net.minecraft.world.level.ChunkPos;
import java.nio.file.Path;
import java.nio.file.Files;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
class ChunkDatabaseStorageTest {
    @Test
    void missingCurrentIndexCannotBeRecreatedByOpen(@TempDir Path world) {
        assertThrows(SQLException.class, () -> ChunkDatabase.open(world, "remote:missing"));
        assertFalse(Files.exists(world.resolve(MirrorFormat.DATABASE_FILE)));
    }
    @Test
    void committedRowsAreReadableFromTheMainFileWhileWriterIsOpen(@TempDir Path world) throws Exception {
        String source = "remote:main";
        ChunkDatabase.initialize(world, source);
        var main = world.resolve(MirrorFormat.DATABASE_FILE);
        try (var db = ChunkDatabase.open(world, source)) {
            assertTrue(ChunkIndexFixtures.write(
                    db, "minecraft:overworld", Map.of(new ChunkPos(1, 2), 123L), "world_mirror"));
            var copy = world.resolve("main-copy.sqlite");
            Files.copy(main, copy);
            try (var connection = DriverManager.getConnection("jdbc:sqlite:" + copy);
                    var statement = connection.createStatement()) {
                try (var result = statement.executeQuery("SELECT update_time FROM chunks")) {
                    assertTrue(result.next());
                    assertEquals(123L, result.getLong(1));
                }
                try (var result = statement.executeQuery("PRAGMA journal_mode")) {
                    assertTrue(result.next());
                    assertEquals("delete", result.getString(1));
                }
            }
            for (String suffix : java.util.List.of("-wal", "-shm", "-journal"))
                assertFalse(Files.exists(main.resolveSibling(main.getFileName() + suffix)));
        }
    }
}
