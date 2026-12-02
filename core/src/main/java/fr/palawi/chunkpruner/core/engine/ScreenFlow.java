package fr.palawi.chunkpruner.core.engine;

/**
 * What the singleplayer screen (E2, SPEC section 8) offers and says, kept apart from the game so
 * the three bands share it. Prune is offered only after a dry run that finished here since the last
 * run, and a world backup the player asked for that fails stops the prune. A run that starts while
 * the world holds an interrupted prune finishes that prune first, whatever was asked (SPEC section
 * 4), so the screen says so instead of "dry run"; when that prune cannot be finished, the error
 * says how to leave that state and the screen adds nothing to it.
 */
public final class ScreenFlow {
    /** The line under the settings; each has its text in the bands. */
    public enum Status {
        READY,
        READY_UNFINISHED,
        BACKUP_FAILED,
        DRY_RUN_RUNNING,
        PRUNE_PREPARING,
        PRUNE_RUNNING,
        RESUME_PREPARING,
        RESUME_RUNNING,
        FAILED,
        FAILED_UNFINISHED,
        FINISHED
    }

    private boolean dryRunDone;
    private boolean backupFailed;
    private boolean resuming;
    private boolean resumeRefused;

    /** A run starts; {@code unfinished} says whether the world holds an interrupted prune. */
    public void started(boolean unfinished) {
        backupFailed = false;
        dryRunDone = false;
        resuming = unfinished;
        resumeRefused = false;
    }

    /** The run ended; only a dry run that planned on its own lets Prune on. */
    public void ended(BackgroundRun run) {
        ended(
                run.state(),
                run.mode(),
                run.result() != null && run.result().resumed(),
                run.failure() instanceof UnfinishedRunException);
    }

    void ended(BackgroundRun.State state, RunMode mode, boolean resumed, boolean resumeRefused) {
        dryRunDone = state == BackgroundRun.State.DONE && mode == RunMode.DRY_RUN && !resumed;
        this.resumeRefused = state == BackgroundRun.State.FAILED && resumeRefused;
    }

    /**
     * The player answered the backup prompt: {@code requested} when they asked for a world backup,
     * {@code made} when it was written. Returns whether the prune may start.
     */
    public boolean backupAnswered(boolean requested, boolean made) {
        backupFailed = requested && !made;
        return !backupFailed;
    }

    public boolean pruneEnabled(boolean running) {
        return dryRunDone && !running;
    }

    /** Whether the progress bar shows: a run that rewrites regions and has counted them. */
    public boolean showsProgress(BackgroundRun.State state, RunMode mode, long regionsToRewrite) {
        return state == BackgroundRun.State.RUNNING && (mode == RunMode.PRUNE || resuming) && regionsToRewrite > 0;
    }

    /**
     * The status line. {@code state} is null before the first run; {@code unfinished} says whether
     * the world holds an interrupted prune now.
     */
    public Status status(BackgroundRun.State state, RunMode mode, long regionsToRewrite, boolean unfinished) {
        if (backupFailed) {
            return Status.BACKUP_FAILED;
        }
        if (state == null) {
            return unfinished ? Status.READY_UNFINISHED : Status.READY;
        }
        return switch (state) {
            case FAILED -> unfinished && !resumeRefused ? Status.FAILED_UNFINISHED : Status.FAILED;
            case DONE -> Status.FINISHED;
            case RUNNING -> {
                if (resuming) {
                    yield regionsToRewrite < 0 ? Status.RESUME_PREPARING : Status.RESUME_RUNNING;
                }
                if (mode == RunMode.DRY_RUN) {
                    yield Status.DRY_RUN_RUNNING;
                }
                yield regionsToRewrite < 0 ? Status.PRUNE_PREPARING : Status.PRUNE_RUNNING;
            }
        };
    }
}
