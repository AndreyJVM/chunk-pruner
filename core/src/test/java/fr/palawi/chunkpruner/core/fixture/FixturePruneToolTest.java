package fr.palawi.chunkpruner.core.fixture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fr.palawi.chunkpruner.core.config.Config;
import fr.palawi.chunkpruner.core.engine.Engine;
import fr.palawi.chunkpruner.core.engine.RunContext;
import fr.palawi.chunkpruner.core.engine.RunMode;
import fr.palawi.chunkpruner.core.engine.RunSettings;
import fr.palawi.chunkpruner.core.fixture.ReferenceWorld.Chunk;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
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
    @ValueSource(strings = {"1.20.1", "1.21.1", "26.3"})
    void aWorldPrunedLikeTheReferencePasses(String name) throws Exception {
        pruneReference(name);
        Path world = FixtureWorlds.copy(reference, temp.resolve("world"));
        assertEquals(0, FixturePruneTool.startupPruned(source, reference, world));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.20.1", "1.21.1", "26.3"})
    void anUnprunedWorldFails(String name) throws Exception {
        pruneReference(name);
        Path world = FixtureWorlds.copy(source, temp.resolve("world"));
        assertEquals(1, FixturePruneTool.startupPruned(source, reference, world));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.20.1", "1.21.1", "26.3"})
    void aWorldMissingAKeptRegionFails(String name) throws Exception {
        pruneReference(name);
        Path world = FixtureWorlds.copy(reference, temp.resolve("world"));
        Chunk kept = ReferenceWorld.read(world).chunks("region", true).get(0);
        Files.delete(regionFile(world, kept.file()));
        assertEquals(1, FixturePruneTool.startupPruned(source, reference, world));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.20.1", "1.21.1", "26.3"})
    void prunedChunksTheGameSavedAgainAreCountedNotFailed(String name) throws Exception {
        pruneReference(name);
        Path world = FixtureWorlds.copy(reference, temp.resolve("world"));
        Chunk removed = removedChunkInAKeptRegion();
        // The game saving the region again: the source file, every entry with a later save time.
        Path file = regionFile(world, removed.file());
        Files.copy(regionFile(source, removed.file()), file, StandardCopyOption.REPLACE_EXISTING);
        saveAgain(file);
        assertEquals(0, FixturePruneTool.startupPruned(source, reference, world));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.20.1", "1.21.1", "26.3"})
    void aKeptChunkChangedWithoutANewSaveTimeFails(String name) throws Exception {
        pruneReference(name);
        Path world = FixtureWorlds.copy(reference, temp.resolve("world"));
        Chunk kept = keptChunkWithPadding(world);
        int length = (kept.sectors()[0] & 0xFF) << 24
                | (kept.sectors()[1] & 0xFF) << 16
                | (kept.sectors()[2] & 0xFF) << 8
                | kept.sectors()[3] & 0xFF;
        // A byte after the chunk data, in the padding of its last sector: still readable, not equal.
        writeByte(regionFile(world, kept.file()), kept.sectorOffset() * 4096L + 4 + length, 0x5A);
        assertEquals(1, FixturePruneTool.startupPruned(source, reference, world));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.20.1", "1.21.1", "26.3"})
    void anUnreadableKeptChunkFails(String name) throws Exception {
        pruneReference(name);
        Path world = FixtureWorlds.copy(reference, temp.resolve("world"));
        Chunk kept = ReferenceWorld.read(world).chunks("region", true).get(0);
        Path file = regionFile(world, kept.file());
        try (RandomAccessFile region = new RandomAccessFile(file.toFile(), "rw")) {
            region.seek(kept.sectorOffset() * 4096L);
            region.writeInt(0);
        }
        assertEquals(1, FixturePruneTool.startupPruned(source, reference, world));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.20.1", "1.21.1", "26.3"})
    void aWorldWhereEveryRemovedChunkWasSavedAgainFails(String name) throws Exception {
        pruneReference(name);
        Path world = FixtureWorlds.copy(source, temp.resolve("world"));
        for (Path file : ReferenceWorld.read(world).files("region")) {
            saveAgain(file);
        }
        assertEquals(1, FixturePruneTool.startupPruned(source, reference, world));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.20.1", "1.21.1", "26.3"})
    void aRemovedChunkLeftWithItsOldSaveTimeFails(String name) throws Exception {
        pruneReference(name);
        Path world = FixtureWorlds.copy(reference, temp.resolve("world"));
        Chunk removed = removedChunkInAKeptRegion();
        // The chunk as the source holds it, appended to the kept region file with its old header entry.
        Path file = regionFile(world, removed.file());
        try (RandomAccessFile region = new RandomAccessFile(file.toFile(), "rw")) {
            long offset = (region.length() + 4095) / 4096;
            region.seek(offset * 4096);
            region.write(removed.sectors());
            region.seek(removed.index() * 4L);
            region.writeInt((int) offset << 8 | removed.sectorCount());
            region.seek(4096 + removed.index() * 4L);
            region.writeInt(removed.timestamp());
        }
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        PrintStream previous = System.err;
        System.setErr(new PrintStream(errors, true, StandardCharsets.UTF_8));
        try {
            assertEquals(1, FixturePruneTool.startupPruned(source, reference, world));
        } finally {
            System.setErr(previous);
        }
        assertTrue(
                errors.toString(StandardCharsets.UTF_8).contains("was pruned by the reference but not at startup"),
                errors.toString(StandardCharsets.UTF_8));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.20.1", "1.21.1", "26.3"})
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

    /** A chunk the reference prune removed from a region file that keeps other chunks. */
    private Chunk removedChunkInAKeptRegion() throws Exception {
        Set<String> keptFiles = new HashSet<>();
        Set<Long> keptKeys = new HashSet<>();
        for (Chunk c : ReferenceWorld.read(reference).chunks("region", true)) {
            keptFiles.add(c.file());
            keptKeys.add(c.key());
        }
        for (Chunk c : ReferenceWorld.read(source).chunks("region", true)) {
            if (!keptKeys.contains(c.key()) && keptFiles.contains(c.file()) && !c.external()) {
                return c;
            }
        }
        throw new IllegalStateException("no region file holds both kept and removed chunks");
    }

    /** Gives every chunk of the region file a save time later than the fixture's, as the game would. */
    private static void saveAgain(Path file) throws Exception {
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
    }

    private static Chunk keptChunkWithPadding(Path world) throws Exception {
        for (Chunk c : ReferenceWorld.read(world).chunks("region", true)) {
            int length = (c.sectors()[0] & 0xFF) << 24
                    | (c.sectors()[1] & 0xFF) << 16
                    | (c.sectors()[2] & 0xFF) << 8
                    | c.sectors()[3] & 0xFF;
            if (c.readable() && !c.external() && 4 + length < c.sectors().length) {
                return c;
            }
        }
        throw new IllegalStateException("no kept chunk with padding after its data");
    }

    private static void writeByte(Path file, long position, int value) throws Exception {
        try (RandomAccessFile region = new RandomAccessFile(file.toFile(), "rw")) {
            region.seek(position);
            region.write(value);
        }
    }

    private static Path regionFile(Path world, String file) throws Exception {
        List<Path> files = ReferenceWorld.read(world).files("region");
        return files.stream()
                .filter(p -> p.getFileName().toString().equals(file))
                .findFirst()
                .orElseThrow();
    }
}
