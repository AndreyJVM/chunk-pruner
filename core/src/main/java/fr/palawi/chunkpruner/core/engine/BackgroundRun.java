package fr.palawi.chunkpruner.core.engine;

import fr.palawi.chunkpruner.core.engine.Engine.RunResult;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * One run on its own thread, for a screen that keeps drawing while it runs (E2). A screen reads
 * its state from its render thread: the result and the problems are written before the state that
 * makes them readable. The run ends in {@link State#DONE} or {@link State#FAILED} whatever it
 * throws, an {@link Error} included, so the screen never stays locked on a run that is over.
 */
public final class BackgroundRun {
    /** Builds the run's settings with the listener the screen reads its progress from. */
    @FunctionalInterface
    public interface Settings {
        RunSettings create(RunListener listener) throws Exception;
    }

    public enum State {
        RUNNING,
        DONE,
        FAILED
    }

    static final String UNEXPECTED = "an unexpected error, see the game log";

    private final RunMode mode;
    private final AtomicLong regionsDone = new AtomicLong();
    private volatile long regionsToRewrite = -1;
    private volatile RunResult result;
    private volatile String problem;
    private volatile String cleanupProblem;
    private volatile Throwable failure;
    private volatile State state = State.RUNNING;

    private BackgroundRun(RunMode mode) {
        this.mode = mode;
    }

    /**
     * Starts the run on a daemon thread. {@code onEnd} is called on that thread once the state is
     * {@code DONE} or {@code FAILED}, to log the result or {@link #failure()}.
     */
    public static BackgroundRun start(
            RunMode mode, String threadName, Settings settings, Consumer<BackgroundRun> onEnd) {
        BackgroundRun run = new BackgroundRun(mode);
        Thread thread = new Thread(
                () -> {
                    run.execute(settings);
                    onEnd.accept(run);
                },
                threadName);
        thread.setDaemon(true);
        thread.start();
        return run;
    }

    private void execute(Settings settings) {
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
        try {
            result = Engine.run(settings.create(listener));
            state = State.DONE;
        } catch (CleanupException e) {
            // The run is done; only clearing the schedule or the retention failed after it.
            failure = e;
            result = e.result();
            cleanupProblem = messageOf(e.getCause());
            state = State.DONE;
        } catch (Throwable e) {
            failure = e;
            problem = messageOf(e);
            state = State.FAILED;
        }
    }

    /** The message a screen shows for {@code e}, never "null". */
    public static String messageOf(Throwable e) {
        return e == null || e.getMessage() == null ? UNEXPECTED : e.getMessage();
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

    /** Why the run failed, as the screen shows it. */
    public String problem() {
        return problem;
    }

    /** Set when the run is done but a step after it failed (the schedule or the retention). */
    public String cleanupProblem() {
        return cleanupProblem;
    }

    /** What the run threw, for the log: the failure, or the last step's failure of a done run. */
    public Throwable failure() {
        return failure;
    }

    /** Regions rewritten so far by a prune. */
    public long regionsDone() {
        return regionsDone.get();
    }

    /** Regions the prune rewrites in all, or -1 until its backup and journal are written. */
    public long regionsToRewrite() {
        return regionsToRewrite;
    }
}
