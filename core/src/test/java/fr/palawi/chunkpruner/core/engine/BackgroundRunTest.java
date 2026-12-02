package fr.palawi.chunkpruner.core.engine;

import static fr.palawi.chunkpruner.core.engine.EngineFixtures.settings;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import fr.palawi.chunkpruner.core.config.Config;
import fr.palawi.chunkpruner.core.fixture.FixtureWorlds;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The run of the singleplayer screen (E2): whatever the run does, it ends in DONE or FAILED, so
 * the screen, which locks itself while a run is RUNNING, can always be left once it is over.
 */
class BackgroundRunTest {
    @TempDir
    Path temp;

    private Path world() throws Exception {
        return FixtureWorlds.copy(FixtureWorlds.committed("1.21.1"), temp.resolve("world"));
    }

    /** Starts the run and waits for its end, which onEnd sees with its final state. */
    private static BackgroundRun finished(RunMode mode, BackgroundRun.Settings settings) throws Exception {
        CompletableFuture<BackgroundRun.State> ended = new CompletableFuture<>();
        BackgroundRun run = BackgroundRun.start(mode, "test-background-run", settings, r -> ended.complete(r.state()));
        BackgroundRun.State state = ended.get(2, TimeUnit.MINUTES);
        assertEquals(state, run.state(), "onEnd sees the final state");
        return run;
    }

    @Test
    void aDryRunEndsDoneWithItsResult() throws Exception {
        Path world = world();
        BackgroundRun run = finished(
                RunMode.DRY_RUN,
                listener -> settings(world, Config.defaults(), RunMode.DRY_RUN).withListener(listener));
        assertEquals(BackgroundRun.State.DONE, run.state());
        assertNotNull(run.result().report());
        assertTrue(run.result().report().pruned() > 0, "the dry run finds chunks to prune");
        assertNull(run.problem());
        assertNull(run.cleanupProblem());
        assertEquals(-1, run.regionsToRewrite(), "a dry run rewrites no region");
    }

    @Test
    void aPruneCountsTheRegionsItRewrites() throws Exception {
        Path world = world();
        BackgroundRun run = finished(
                RunMode.PRUNE,
                listener -> settings(world, Config.defaults(), RunMode.PRUNE).withListener(listener));
        assertEquals(BackgroundRun.State.DONE, run.state());
        assertTrue(run.regionsToRewrite() > 0);
        assertEquals(run.regionsToRewrite(), run.regionsDone());
    }

    @Test
    void aRunThatCannotStartEndsFailedWithTheReason() throws Exception {
        Path missing = temp.resolve("no-world");
        BackgroundRun run = finished(
                RunMode.DRY_RUN,
                listener ->
                        settings(missing, Config.defaults(), RunMode.DRY_RUN).withListener(listener));
        assertEquals(BackgroundRun.State.FAILED, run.state());
        assertNull(run.result());
        assertNotNull(run.failure());
        assertEquals(run.failure().getMessage(), run.problem());
    }

    /** An Error, such as running out of memory on a large world, still ends the run. */
    @Test
    void anErrorEndsFailedWithAShortMessage() throws Exception {
        BackgroundRun run = finished(RunMode.PRUNE, listener -> {
            throw new OutOfMemoryError();
        });
        assertEquals(BackgroundRun.State.FAILED, run.state());
        assertTrue(run.failure() instanceof OutOfMemoryError);
        assertEquals(BackgroundRun.UNEXPECTED, run.problem());
    }

    /** The prune is done when only the retention fails after it: the screen shows both. */
    @Test
    void aFailedRetentionEndsDoneWithTheResultAndTheProblem() throws Exception {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path world = world();
        // An older backup the retention cannot delete: a file in a folder that cannot be written.
        Path locked = world.resolve("chunkpruner/backups/20200101-000000-prune/locked");
        Files.createDirectories(locked);
        Files.writeString(locked.resolve("file"), "x");
        Files.writeString(locked.getParent().resolve(Backups.RESTORE_FILE), "x");
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("r-xr-xr-x"));
        assumeFalse(Files.isWritable(locked), "the test does not run as root");
        try {
            BackgroundRun run = finished(
                    RunMode.PRUNE,
                    listener -> settings(world, Config.fromJson("{\"backupRetention\": 1}"), RunMode.PRUNE)
                            .withListener(listener));
            assertEquals(BackgroundRun.State.DONE, run.state());
            assertTrue(run.result().report().pruned() > 0, "the prune itself is done");
            assertNotNull(run.cleanupProblem());
            assertTrue(run.failure() instanceof CleanupException, String.valueOf(run.failure()));
            assertNull(run.problem());
        } finally {
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    @Test
    void theRunEndsOnItsOwnDaemonThread() throws Exception {
        Thread[] seen = new Thread[1];
        CompletableFuture<Void> ended = new CompletableFuture<>();
        BackgroundRun.start(
                RunMode.DRY_RUN,
                "test-background-run",
                listener -> {
                    seen[0] = Thread.currentThread();
                    throw new IllegalStateException("stop");
                },
                r -> ended.complete(null));
        ended.get(1, TimeUnit.MINUTES);
        assertEquals("test-background-run", seen[0].getName());
        assertTrue(seen[0].isDaemon());
        assertFalse(seen[0] == Thread.currentThread());
    }
}
