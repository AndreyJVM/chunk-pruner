package fr.palawi.chunkpruner.core.engine;

import static fr.palawi.chunkpruner.core.engine.EngineFixtures.settings;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fr.palawi.chunkpruner.core.config.Config;
import fr.palawi.chunkpruner.core.engine.BackgroundRun.State;
import fr.palawi.chunkpruner.core.engine.ScreenFlow.Status;
import fr.palawi.chunkpruner.core.fixture.FixtureWorlds;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The singleplayer screen (E2, SPEC section 8), driven the way the bands drive it: real runs on a
 * copy of the 1.21.1 fixture world, with what the screen reads from them after each.
 */
class ScreenFlowTest {
    @TempDir
    Path temp;

    private Path world() throws Exception {
        return FixtureWorlds.copy(FixtureWorlds.committed("1.21.1"), temp.resolve("world"));
    }

    /** What the screen does around a run: tell the flow it starts, wait, tell it how it ended. */
    private static BackgroundRun run(ScreenFlow flow, Path world, RunMode mode, BackgroundRun.Settings settings)
            throws Exception {
        flow.started(StartupRun.hasUnfinishedRun(world));
        CompletableFuture<Void> ended = new CompletableFuture<>();
        BackgroundRun run = BackgroundRun.start(mode, "test-screen-flow", settings, r -> ended.complete(null));
        ended.get(2, TimeUnit.MINUTES);
        flow.ended(run.state(), run.mode(), run.result() != null && run.result().resumed());
        return run;
    }

    private static BackgroundRun run(ScreenFlow flow, Path world, RunMode mode) throws Exception {
        return run(
                flow,
                world,
                mode,
                listener -> settings(world, Config.defaults(), mode).withListener(listener));
    }

    @Test
    void pruneWaitsForADryRunBeforeEachPrune() throws Exception {
        Path world = world();
        ScreenFlow flow = new ScreenFlow();
        assertFalse(flow.pruneEnabled(false), "no dry run yet");
        assertEquals(Status.READY, flow.status(null, null, -1, StartupRun.hasUnfinishedRun(world)));

        BackgroundRun dryRun = run(flow, world, RunMode.DRY_RUN);
        assertEquals(State.DONE, dryRun.state());
        assertTrue(flow.pruneEnabled(false), "a dry run finished here");
        assertFalse(flow.pruneEnabled(true), "never while a run is going");

        assertTrue(flow.backupAnswered(false, false), "no world backup asked: the prune starts");
        BackgroundRun prune = run(flow, world, RunMode.PRUNE);
        assertEquals(State.DONE, prune.state());
        assertTrue(prune.result().report().pruned() > 0);
        assertFalse(flow.pruneEnabled(false), "the next prune needs its own dry run");
        assertEquals(Status.FINISHED, flow.status(State.DONE, RunMode.PRUNE, -1, false));

        run(flow, world, RunMode.DRY_RUN);
        assertTrue(flow.pruneEnabled(false));
    }

    /** A dry run that fails after one that passed leaves Prune off: its report is not on screen. */
    @Test
    void aFailedDryRunTurnsPruneOff() throws Exception {
        Path world = world();
        ScreenFlow flow = new ScreenFlow();
        run(flow, world, RunMode.DRY_RUN);
        assertTrue(flow.pruneEnabled(false));

        BackgroundRun failed = run(flow, world, RunMode.DRY_RUN, listener -> {
            throw new IllegalArgumentException("the config file cannot be read");
        });
        assertEquals(State.FAILED, failed.state());
        assertFalse(flow.pruneEnabled(false));
        assertEquals(Status.FAILED, flow.status(State.FAILED, RunMode.DRY_RUN, -1, false));
    }

    @Test
    void aFailedWorldBackupStopsThePrune() throws Exception {
        Path world = world();
        ScreenFlow flow = new ScreenFlow();
        run(flow, world, RunMode.DRY_RUN);

        assertFalse(flow.backupAnswered(true, false), "the backup the player asked for failed");
        assertEquals(Status.BACKUP_FAILED, flow.status(State.DONE, RunMode.DRY_RUN, -1, false));
        assertTrue(flow.pruneEnabled(false), "the player may try again after the dry run");

        assertTrue(flow.backupAnswered(true, true), "the backup was written");
        assertEquals(Status.FINISHED, flow.status(State.DONE, RunMode.DRY_RUN, -1, false));
    }

    /**
     * A prune that stops halfway leaves its journal: the screen says the world holds an interrupted
     * prune, and the next run, a dry run included, says it finishes that prune, then leaves Prune off.
     */
    @Test
    void anInterruptedPruneIsShownAndFinishedByTheNextRun() throws Exception {
        Path world = world();
        ScreenFlow flow = new ScreenFlow();
        run(flow, world, RunMode.DRY_RUN);
        RunListener stopAfterFirstRegion = (event, path) -> {
            if (event.equals(RunListener.REGION_DONE)) {
                throw new IllegalStateException("interrupted for the test");
            }
        };
        BackgroundRun stopped = run(
                flow,
                world,
                RunMode.PRUNE,
                listener -> settings(world, Config.defaults(), RunMode.PRUNE).withListener(new RunListener() {
                    @Override
                    public void event(String event, Path path) {
                        listener.event(event, path);
                        stopAfterFirstRegion.event(event, path);
                    }

                    @Override
                    public void regionsToRewrite(int count) {
                        listener.regionsToRewrite(count);
                    }
                }));
        assertEquals(State.FAILED, stopped.state());
        assertTrue(StartupRun.hasUnfinishedRun(world));
        assertEquals(
                Status.FAILED_UNFINISHED, flow.status(State.FAILED, RunMode.PRUNE, stopped.regionsToRewrite(), true));
        assertFalse(flow.pruneEnabled(false));

        flow.started(true);
        assertEquals(Status.RESUME_PREPARING, flow.status(State.RUNNING, RunMode.DRY_RUN, -1, true));
        assertEquals(Status.RESUME_RUNNING, flow.status(State.RUNNING, RunMode.DRY_RUN, 3, true));
        assertTrue(flow.showsProgress(State.RUNNING, RunMode.DRY_RUN, 3), "the resume rewrites regions");

        BackgroundRun resumed = run(flow, world, RunMode.DRY_RUN);
        assertEquals(State.DONE, resumed.state());
        assertTrue(resumed.result().resumed());
        assertFalse(StartupRun.hasUnfinishedRun(world));
        assertFalse(flow.pruneEnabled(false), "a resume plans nothing new");
        assertEquals(Status.FINISHED, flow.status(State.DONE, RunMode.DRY_RUN, -1, false));
    }

    @Test
    void theStatusWhileARunGoes() {
        ScreenFlow flow = new ScreenFlow();
        flow.started(false);
        assertEquals(Status.DRY_RUN_RUNNING, flow.status(State.RUNNING, RunMode.DRY_RUN, -1, false));
        assertFalse(flow.showsProgress(State.RUNNING, RunMode.DRY_RUN, -1));
        assertEquals(Status.PRUNE_PREPARING, flow.status(State.RUNNING, RunMode.PRUNE, -1, true));
        assertEquals(Status.PRUNE_RUNNING, flow.status(State.RUNNING, RunMode.PRUNE, 4, true));
        assertTrue(flow.showsProgress(State.RUNNING, RunMode.PRUNE, 4));
        assertFalse(flow.showsProgress(State.RUNNING, RunMode.PRUNE, 0), "nothing to rewrite");
        assertFalse(flow.showsProgress(State.DONE, RunMode.PRUNE, 4));
    }
}
