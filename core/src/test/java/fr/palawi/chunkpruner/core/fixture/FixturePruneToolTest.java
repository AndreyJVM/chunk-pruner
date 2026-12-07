package fr.palawi.chunkpruner.core.fixture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fr.palawi.chunkpruner.core.config.Config;
import fr.palawi.chunkpruner.core.engine.Engine;
import fr.palawi.chunkpruner.core.engine.RunContext;
import fr.palawi.chunkpruner.core.engine.RunMode;
import fr.palawi.chunkpruner.core.engine.RunSettings;
import fr.palawi.chunkpruner.core.fixture.ReferenceWorld.Chunk;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The two checks of FixturePruneTool that decide steps of scripts/check-singleplayer-screen.ps1. */
class FixturePruneToolTest {
    @TempDir
    Path temp;

    private Path source;
    private Path reference;

    private void pruneReference(String name) throws Exception {
        source = FixtureWorlds.committed(name);
        reference = FixtureWorlds.copy(source, temp.resolve("reference"));
        Engine.run(RunSettings.of(reference, Config.defaults(), RunMode.PRUNE, RunContext.E3));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.21.1", "26.3"})
    void aWorldPrunedLikeTheReferencePasses(String name) throws Exception {
        pruneReference(name);
        Path world = FixtureWorlds.copy(reference, temp.resolve("world"));
        assertEquals(0, FixturePruneTool.startupPruned(source, reference, world));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.21.1", "26.3"})
    void anUnprunedWorldFails(String name) throws Exception {
        pruneReference(name);
        Path world = FixtureWorlds.copy(source, temp.resolve("world"));
        assertEquals(1, FixturePruneTool.startupPruned(source, reference, world));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.21.1", "26.3"})
    void aWorldMissingAKeptRegionFails(String name) throws Exception {
        pruneReference(name);
        Path world = FixtureWorlds.copy(reference, temp.resolve("world"));
        Chunk kept = ReferenceWorld.read(world).chunks("region", true).get(0);
        Files.delete(regionFile(world, kept.file()));
        assertEquals(1, FixturePruneTool.startupPruned(source, reference, world));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.21.1", "26.3"})
    void prunedChunksTheGameSavedAgainAreCountedNotFailed(String name) throws Exception {
        pruneReference(name);
        Path world = FixtureWorlds.copy(reference, temp.resolve("world"));
        Set<String> keptFiles = new HashSet<>();
        ReferenceWorld.read(reference).chunks("region", true).forEach(c -> keptFiles.add(c.file()));
        Chunk removed = null;
        Set<Long> keptKeys = new HashSet<>();
        ReferenceWorld.read(reference).chunks("region", true).forEach(c -> keptKeys.add(c.key()));
        for (Chunk c : ReferenceWorld.read(source).chunks("region", true)) {
            if (!keptKeys.contains(c.key()) && keptFiles.contains(c.file())) {
                removed = c;
                break;
            }
        }
        assertTrue(removed != null, "a region file holds both kept and removed chunks");
        // The game saving the region again: the source file, every entry with a later save time.
        Path file = regionFile(world, removed.file());
        Files.copy(regionFile(source, removed.file()), file, StandardCopyOption.REPLACE_EXISTING);
        int now = (int) (System.currentTimeMillis() / 1000);
        try (RandomAccessFile region = new RandomAccessFile(file.toFile(), "rw")) {
            for (int i = 0; i < 1024; i++) {
                region.seek(i * 4L);
                if (region.readInt() != 0) {
                    region.seek(4096 + i * 4L);
                    region.writeInt(now);
                }
            }
        }
        assertEquals(0, FixturePruneTool.startupPruned(source, reference, world));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.21.1", "26.3"})
    void interruptLeavesAJournalAndARewrittenRegion(String name) throws Exception {
        Path original = FixtureWorlds.committed(name);
        Path world = FixtureWorlds.copy(original, temp.resolve("world"));
        assertEquals(0, FixturePruneTool.interrupt(world));
        assertTrue(Files.exists(world.resolve("chunkpruner/journal.json")));
        Map<String, String> before = ReferenceWorld.checksums(original);
        Map<String, String> after = ReferenceWorld.checksums(world);
        assertTrue(
                before.keySet().stream().anyMatch(path -> !Objects.equals(before.get(path), after.get(path))),
                "the killed prune rewrote or removed at least one file of the world");
    }

    private static Path regionFile(Path world, String file) throws Exception {
        List<Path> files = ReferenceWorld.read(world).files("region");
        return files.stream()
                .filter(p -> p.getFileName().toString().equals(file))
                .findFirst()
                .orElseThrow();
    }
}
