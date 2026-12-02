package fr.palawi.chunkpruner.mc;

import fr.palawi.chunkpruner.core.ModInfo;
import fr.palawi.chunkpruner.core.anvil.Compression;
import fr.palawi.chunkpruner.core.config.Config;
import fr.palawi.chunkpruner.core.engine.BackgroundRun;
import fr.palawi.chunkpruner.core.engine.FreeSpace;
import fr.palawi.chunkpruner.core.engine.RunContext;
import fr.palawi.chunkpruner.core.engine.RunMode;
import fr.palawi.chunkpruner.core.engine.RunSettings;
import fr.palawi.chunkpruner.core.engine.StartupRun;
import java.nio.file.Path;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * E2: a run started from the singleplayer screen, on its own thread ({@link BackgroundRun}) so the
 * screen keeps drawing. The world is not open, and the Edit World screen's access to it already
 * holds its session lock, so the engine does not take the lock again (as at server startup). Uses
 * no client class: the screen of each version reads the run's state.
 */
public final class SingleplayerRun {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModInfo.MOD_ID);

    private SingleplayerRun() {}

    /** Loads the config and starts the run; a config that cannot be read fails the run. */
    public static BackgroundRun start(Path world, RunMode mode, ClassLoader gameClasses) {
        return BackgroundRun.start(
                mode,
                "chunkpruner-singleplayer",
                listener -> new RunSettings(
                        world.toAbsolutePath().normalize(),
                        ChunkPrunerMod.config(),
                        mode,
                        RunContext.E2,
                        false,
                        FreeSpace.SYSTEM,
                        Clock.systemUTC(),
                        Compression.detect(gameClasses),
                        ChunkPrunerMod.loader(),
                        ChunkPrunerMod.version(),
                        listener,
                        RunSettings.defaultScanThreads()),
                run -> log(run, world));
    }

    private static void log(BackgroundRun run, Path world) {
        if (run.state() == BackgroundRun.State.FAILED) {
            LOGGER.error(
                    "Chunk Pruner: the {} of {} from the singleplayer screen did not finish",
                    run.mode() == RunMode.DRY_RUN ? "dry run" : "prune",
                    world,
                    run.failure());
            return;
        }
        LOGGER.info(
                "Chunk Pruner: {} Report: {}",
                run.result().summary(),
                run.result().textReport());
        if (run.cleanupProblem() != null) {
            LOGGER.error(
                    "Chunk Pruner: the run of {} from the singleplayer screen is done, but its last step failed",
                    world,
                    run.failure());
        }
    }

    /** Whether the world holds an interrupted run, which any run finishes first (SPEC section 4). */
    public static boolean hasUnfinishedRun(Path world) {
        return StartupRun.hasUnfinishedRun(world);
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
