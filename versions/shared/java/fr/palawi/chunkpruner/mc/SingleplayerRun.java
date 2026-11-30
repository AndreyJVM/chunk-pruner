package fr.palawi.chunkpruner.mc;

import fr.palawi.chunkpruner.core.ModInfo;
import fr.palawi.chunkpruner.core.anvil.Compression;
import fr.palawi.chunkpruner.core.config.Config;
import fr.palawi.chunkpruner.core.engine.Engine;
import fr.palawi.chunkpruner.core.engine.Engine.RunResult;
import fr.palawi.chunkpruner.core.engine.FreeSpace;
import fr.palawi.chunkpruner.core.engine.RunContext;
import fr.palawi.chunkpruner.core.engine.RunListener;
import fr.palawi.chunkpruner.core.engine.RunMode;
import fr.palawi.chunkpruner.core.engine.RunSettings;
import java.nio.file.Path;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * E2: one run started from the singleplayer screen, on its own thread so the screen keeps
 * drawing. The world is not open, and the Edit World screen's access to it already holds its
 * session lock, so the engine does not take the lock again (as at server startup). Uses no client
 * class: the screen of each version reads its state.
 */
public final class SingleplayerRun {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModInfo.MOD_ID);

    public enum State {
        RUNNING,
        DONE,
        FAILED
    }

    private final RunMode mode;
    private final AtomicLong regionsDone = new AtomicLong();
    private volatile long regionsToRewrite = -1;
    private volatile State state = State.RUNNING;
    private volatile RunResult result;
    private volatile String problem;

    private SingleplayerRun(RunMode mode) {
        this.mode = mode;
    }

    /** Loads the config and starts the run; a config that cannot be read fails the run. */
    public static SingleplayerRun start(Path world, RunMode mode, ClassLoader gameClasses) {
        SingleplayerRun run = new SingleplayerRun(mode);
        Thread thread = new Thread(() -> run.execute(world, gameClasses), "chunkpruner-singleplayer");
        thread.setDaemon(true);
        thread.start();
        return run;
    }

    private void execute(Path world, ClassLoader gameClasses) {
        try {
            Config config = ChunkPrunerMod.config();
            RunListener listener = new RunListener() {
                @Override
                public void event(String event, Path path) {
                    if (RunListener.REGION_DONE.equals(event)) {
                        regionsDone.incrementAndGet();
                    }
                }

                @Override
                public void regionsToRewrite(int count) {
                    regionsToRewrite = count;
                }
            };
            RunSettings settings = new RunSettings(
                    world.toAbsolutePath().normalize(),
                    config,
                    mode,
                    RunContext.E2,
                    false,
                    FreeSpace.SYSTEM,
                    Clock.systemUTC(),
                    Compression.detect(gameClasses),
                    ChunkPrunerMod.loader(),
                    ChunkPrunerMod.version(),
                    listener,
                    RunSettings.defaultScanThreads());
            result = Engine.run(settings);
            LOGGER.info("Chunk Pruner: {} Report: {}", result.summary(), result.textReport());
            state = State.DONE;
        } catch (Exception e) {
            LOGGER.error("Chunk Pruner: the run from the singleplayer screen did not finish", e);
            problem = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            state = State.FAILED;
        }
    }

    public RunMode mode() {
        return mode;
    }

    public State state() {
        return state;
    }

    /** The finished run, or null while it runs or when it failed. */
    public RunResult result() {
        return result;
    }

    public String problem() {
        return problem;
    }

    /** Regions rewritten so far by a prune. */
    public long regionsDone() {
        return regionsDone.get();
    }

    /** Regions the prune rewrites in all, or -1 until its backup and journal are written. */
    public long regionsToRewrite() {
        return regionsToRewrite;
    }

    /** The settings the screen shows before a run. */
    public static Config configForDisplay() throws Exception {
        return ChunkPrunerMod.config();
    }

    /** The config file, relative to the game folder when it lies inside it, as the screen shows it. */
    public static String configFileShown(Path gameDirectory) {
        Path file = ChunkPrunerMod.configFile().toAbsolutePath().normalize();
        Path game = gameDirectory.toAbsolutePath().normalize();
        return file.startsWith(game) ? game.relativize(file).toString() : file.toString();
    }
}
