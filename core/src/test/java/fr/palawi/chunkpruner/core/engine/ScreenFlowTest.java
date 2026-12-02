package fr.palawi.chunkpruner.core.engine;

import static fr.palawi.chunkpruner.core.engine.EngineFixtures.settings;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fr.palawi.chunkpruner.core.anvil.Compression;
import fr.palawi.chunkpruner.core.config.Config;
import fr.palawi.chunkpruner.core.engine.BackgroundRun.State;
import fr.palawi.chunkpruner.core.engine.ScreenFlow.Status;
import fr.palawi.chunkpruner.core.fixture.FixtureWorlds;
import fr.palawi.chunkpruner.core.fixture.ReferenceWorld;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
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
        flow.ended(run);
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

    /**
     * An interrupted prune whose journal cannot be read is not finished by the next run: the error
     * says how to leave that state, so the screen does not add that a dry run finishes it.
     */
    @Test
    void anInterruptedPruneThatCannotBeFinishedIsNotPromisedADryRun() throws Exception {
        Path world = world();
        ScreenFlow flow = new ScreenFlow();
        BackgroundRun stopped = run(
                flow,
                world,
                RunMode.PRUNE,
                listener -> settings(world, Config.defaults(), RunMode.PRUNE).withListener((event, path) -> {
                    if (event.equals(RunListener.REGION_DONE)) {
                        throw new IllegalStateException("interrupted for the test");
                    }
                }));
        assertEquals(State.FAILED, stopped.state());
        assertEquals(Status.FAILED_UNFINISHED, flow.status(State.FAILED, RunMode.PRUNE, -1, true));

        Files.writeString(world.resolve("chunkpruner/journal.json"), "not a journal");
        BackgroundRun refused = run(flow, world, RunMode.DRY_RUN);
        assertEquals(State.FAILED, refused.state());
        assertTrue(refused.failure() instanceof UnfinishedRunException, String.valueOf(refused.failure()));
        assertTrue(StartupRun.hasUnfinishedRun(world));
        assertEquals(Status.FAILED, flow.status(State.FAILED, RunMode.DRY_RUN, -1, true));
        assertTrue(refused.problem().contains("restore.txt"), refused.problem());
    }

    /**
     * The screen runs the engine while the Edit World screen holds the session lock in the same
     * process, so it tells the engine not to take it: the dry run and the prune go through, and the
     * prune leaves the files of a command line prune of another copy.
     */
    @Test
    void aRunFromTheScreenGoesThroughWhileTheGameHoldsTheSessionLock() throws Exception {
        Path world = world();
        Path reference = FixtureWorlds.copy(FixtureWorlds.committed("1.21.1"), temp.resolve("reference"));
        ScreenFlow flow = new ScreenFlow();
        BackgroundRun prune;
        try (FileChannel channel = FileChannel.open(world.resolve("session.lock"), StandardOpenOption.WRITE);
                FileLock lock = channel.lock()) {
            assertTrue(lock.isValid());
            BackgroundRun dryRun = run(
                    flow,
                    world,
                    RunMode.DRY_RUN,
                    listener -> fromTheScreen(world, RunMode.DRY_RUN).withListener(listener));
            assertEquals(State.DONE, dryRun.state(), String.valueOf(dryRun.failure()));
            assertTrue(flow.pruneEnabled(false));
            prune = run(
                    flow,
                    world,
                    RunMode.PRUNE,
                    listener -> fromTheScreen(world, RunMode.PRUNE).withListener(listener));
            assertEquals(State.DONE, prune.state(), String.valueOf(prune.failure()));
        }
        Engine.run(settings(reference, Config.defaults(), RunMode.PRUNE));
        assertEquals(worldFiles(reference), worldFiles(world));
        Map<String, Object> report = EngineFixtures.readJson(prune.result().jsonReport());
        assertEquals(RunContext.E2.description(), report.get("context"));
    }

    /** The files of the world itself, without the reports and backups of the runs. */
    private static Map<String, String> worldFiles(Path world) throws Exception {
        Map<String, String> files = new TreeMap<>(ReferenceWorld.checksums(world));
        files.keySet().removeIf(file -> file.startsWith("chunkpruner/"));
        return files;
    }

    /**
     * A copy of the settings {@code SingleplayerRun} of the bands builds, which needs the game: E2,
     * and no session lock taken.
     */
    private static RunSettings fromTheScreen(Path world, RunMode mode) {
        return new RunSettings(
                world,
                Config.defaults(),
                mode,
                RunContext.E2,
                false,
                FreeSpace.SYSTEM,
                Clock.systemUTC(),
                Compression.detect(ScreenFlowTest.class.getClassLoader()),
                null,
                null,
                RunListener.NONE,
                RunSettings.defaultScanThreads());
    }

    /**
     * Whatever the order of runs and backup answers, Prune is on only when the last thing a run did
     * is end as a dry run that finished and planned on its own, and the failed backup line shows
     * from the failed backup to the next answer or the next run.
     */
    @Test
    void pruneIsOnOnlyRightAfterADryRunThatPlanned() {
        List<Consumer<Model>> steps = new ArrayList<>();
        steps.add(model -> {
            model.flow.started(false);
            model.pruneOn = false;
            model.backupFailed = false;
        });
        for (State state : new State[] {State.DONE, State.FAILED}) {
            for (RunMode mode : RunMode.values()) {
                for (boolean resumed : new boolean[] {false, true}) {
                    steps.add(model -> {
                        model.flow.ended(state, mode, resumed, false);
                        model.pruneOn = state == State.DONE && mode == RunMode.DRY_RUN && !resumed;
                    });
                }
            }
        }
        for (boolean requested : new boolean[] {false, true}) {
            for (boolean made : new boolean[] {false, true}) {
                steps.add(model -> {
                    model.backupFailed = requested && !made;
                    assertEquals(!model.backupFailed, model.flow.backupAnswered(requested, made));
                });
            }
        }
        int length = 4;
        int sequences = (int) Math.pow(steps.size(), length);
        for (int n = 0; n < sequences; n++) {
            Model model = new Model();
            int rest = n;
            for (int i = 0; i < length; i++) {
                steps.get(rest % steps.size()).accept(model);
                rest /= steps.size();
                String where = "sequence " + n + ", step " + i;
                assertEquals(model.pruneOn, model.flow.pruneEnabled(false), where);
                assertFalse(model.flow.pruneEnabled(true), where);
                assertEquals(
                        model.backupFailed,
                        model.flow.status(State.DONE, RunMode.DRY_RUN, -1, false) == Status.BACKUP_FAILED,
                        where);
            }
        }
    }

    /** What the test expects of a {@link ScreenFlow} after the steps played so far. */
    private static final class Model {
        final ScreenFlow flow = new ScreenFlow();
        boolean pruneOn;
        boolean backupFailed;
    }
}
