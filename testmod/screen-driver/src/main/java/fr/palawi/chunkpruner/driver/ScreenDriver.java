package fr.palawi.chunkpruner.driver;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.BackupConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.EditWorldScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelStorageSource;

/**
 * Test tool for scripts/check-singleplayer-screen.ps1, the same on Fabric, Forge and NeoForge (each
 * loader's entry point only calls {@link #start}) and on 1.20.1, 1.21.1 and 26.3 (through
 * {@link Game}). In the real client it works through four worlds the script prepared, in this
 * order, then closes the game:
 *
 * <ol>
 *   <li>{@code ScreenTest}: opens its Edit World screen, presses the Chunk Pruner button, runs a dry
 *       run, waits for the script's go-ahead, then prunes after the vanilla world backup;
 *   <li>{@code Progress}, a large world: a dry run, then a prune whose world backup fails, then a
 *       prune with "I know what I'm doing!" (no world backup) during which it captures the progress
 *       bar;
 *   <li>{@code Interrupted}, a world holding an interrupted prune: the screen says so, and a dry
 *       run finishes that prune;
 *   <li>{@code Startup}: opens the world as the world list does, so the integrated server starts
 *       and runs the prune the config makes due (E1), and waits until the player is in it.
 * </ol>
 *
 * It presses buttons the way a click does, on the game thread, checks that no button and no Escape
 * leaves the screen during a run, and tells the script where it is with files in a signal folder.
 * Does nothing unless the system property {@code chunkpruner.driver.signals} is set.
 */
public final class ScreenDriver {
    private static final String SKIP_BACKUP = "selectWorld.backupJoinSkipButton";
    private static final List<String> RUN_ENDS = List.of(
            "chunkpruner.screen.dry_run_done",
            "chunkpruner.screen.prune_done",
            "chunkpruner.screen.prune_done_no_backup",
            "chunkpruner.screen.resumed_done",
            "chunkpruner.screen.failed");

    private final Ui ui;

    private ScreenDriver(Ui ui) {
        this.ui = ui;
    }

    public static void start() {
        String signals = System.getProperty("chunkpruner.driver.signals");
        if (signals == null) {
            return;
        }
        Thread thread = new Thread(() -> drive(Path.of(signals)), "chunkpruner-screen-driver");
        thread.setDaemon(true);
        thread.start();
    }

    private static void drive(Path signals) {
        Minecraft game;
        // Forge and NeoForge build their mods before the game object exists.
        while ((game = Minecraft.getInstance()) == null) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Ui.LOGGER.error("Chunk Pruner screen driver interrupted before the game started", e);
                Ui.signal(signals, "failed", "interrupted before the game started");
                return;
            }
        }
        Ui ui = new Ui(game, signals);
        Minecraft running = game;
        try {
            // The resource loading overlay covers the screens until the game has loaded.
            ui.await("the title screen", () -> Game.screen(running) instanceof TitleScreen && Game.loaded(running));
            ScreenDriver driver = new ScreenDriver(ui);
            driver.screenTest();
            driver.backupFailsThenSkip();
            driver.interrupted();
            driver.startup();
            ui.signal("closed", "");
        } catch (Throwable e) {
            // The last frame of the driver thread: whatever stopped it, the script gets the cause.
            Ui.LOGGER.error("Chunk Pruner screen driver stopped", e);
            ui.signal("failed", failure(e));
        } finally {
            running.execute(running::stop);
        }
    }

    /**
     * The exception and the driver frames it went through, which name the step: a timeout carries
     * no message of its own.
     */
    static String failure(Throwable e) {
        StringBuilder text = new StringBuilder(String.valueOf(e));
        for (StackTraceElement frame : e.getStackTrace()) {
            if (frame.getClassName().startsWith("fr.palawi.chunkpruner.driver.")) {
                text.append("\n  at ").append(frame);
            }
        }
        return text.toString();
    }

    private void screenTest() throws Exception {
        openPrunerScreen("ScreenTest", "chunkpruner-edit-world.png");
        ui.signal("screen-open", ui.screenText());
        checkPrune(false, "before any dry run");
        dryRun("chunkpruner-dry-run.png", "dry-run-done");
        ui.awaitGoAhead("go-prune");
        askForBackup("chunkpruner-backup-prompt.png");
        if (Game.BACKUP_IN_BACKGROUND) {
            ui.press(Game.BACKUP_CONFIRM);
            awaitRunAndCheckLocked();
        } else {
            pressAndCheckLocked(Game.BACKUP_CONFIRM);
        }
        // A prune of a small world can end within a frame, so the bar is captured only when seen.
        watchProgress("chunkpruner-progress.png");
        awaitRunEnd("chunkpruner-prune.png");
        checkPrune(false, "again after a prune, without a new dry run");
        ui.signal("prune-done", ui.screenText());
        closePrunerScreen();
    }

    private void backupFailsThenSkip() throws Exception {
        openPrunerScreen("Progress", null);
        dryRun("chunkpruner-large-dry-run.png", "large-dry-run-done");
        // The script makes the client's backups folder read-only in between.
        ui.awaitGoAhead("go-backup-fails");
        askForBackup(null);
        ui.press(Game.BACKUP_CONFIRM);
        ui.await(
                "the screen after the failed world backup",
                () -> Ui.isPrunerScreen(ui.screen()) && Ui.shows(ui.screen(), "chunkpruner.screen.backup_failed"));
        Thread.sleep(500);
        ui.screenshot("chunkpruner-backup-failed.png");
        // The dry run still stands: only the prune that waited for the backup was stopped.
        checkPrune(true, "after a failed world backup");
        ui.signal("backup-failed", ui.screenText());
        // The script turns backup off in the config in between.
        ui.awaitGoAhead("go-skip");
        askForBackup("chunkpruner-backup-prompt-no-backup.png");
        pressAndCheckLocked(SKIP_BACKUP);
        String bar = watchProgress("chunkpruner-progress-large.png");
        awaitRunEnd("chunkpruner-no-backup.png");
        checkPrune(false, "after a prune without a world backup");
        ui.signal("skip-done", ui.screenText() + "bar: " + (bar == null ? "not seen" : bar) + "\n");
        closePrunerScreen();
    }

    private void interrupted() throws Exception {
        // The script turns backup on again in between, before the screen reads its settings.
        ui.awaitGoAhead("go-interrupted");
        openPrunerScreen("Interrupted", null);
        if (!ui.onGameThread(() -> Ui.shows(ui.screen(), "chunkpruner.screen.ready_unfinished"))) {
            throw new IllegalStateException(
                    "The screen of a world holding an interrupted prune does not say so: " + ui.screenText());
        }
        ui.screenshot("chunkpruner-interrupted.png");
        ui.signal("interrupted-open", ui.screenText());
        pressAndCheckLocked("chunkpruner.screen.dry_run");
        watchProgress("chunkpruner-resume-progress.png");
        awaitRunEnd("chunkpruner-resumed.png");
        checkPrune(false, "after a run that finished an interrupted prune");
        ui.signal("resumed-done", ui.screenText());
        closePrunerScreen();
    }

    private void startup() throws Exception {
        Minecraft game = ui.game();
        ui.onGameThread(() -> {
            Game.openWorld(game, "Startup");
            return null;
        });
        ui.await("the player in the Startup world", () -> game.level != null && game.player != null);
        Thread.sleep(3000);
        ui.screenshot("chunkpruner-startup-world.png");
        ui.signal("startup-joined", "");
    }

    /** Opens the world's Edit World screen as the world list does, then the Chunk Pruner screen. */
    private void openPrunerScreen(String world, String editWorldShot) throws Exception {
        Minecraft game = ui.game();
        ui.onGameThread(() -> {
            try {
                LevelStorageSource.LevelStorageAccess access =
                        game.getLevelSource().createAccess(world);
                // As the world list does: the screen's callback closes the world access.
                Game.setScreen(game, Game.editWorld(game, access, () -> {
                    Game.close(access);
                    Game.setScreen(game, new TitleScreen());
                }));
            } catch (Exception e) {
                throw new IllegalStateException("The Edit World screen of " + world + " did not open: " + e, e);
            }
            return null;
        });
        ui.await("the Edit World screen of " + world, () -> ui.screen() instanceof EditWorldScreen);
        if (editWorldShot != null) {
            Thread.sleep(500);
            ui.screenshot(editWorldShot);
        }
        ui.press("chunkpruner.edit_world.button");
        ui.await("the Chunk Pruner screen of " + world, () -> Ui.isPrunerScreen(ui.screen()));
    }

    private void closePrunerScreen() throws Exception {
        ui.press("gui.done");
        ui.await("the Edit World screen again", () -> ui.screen() instanceof EditWorldScreen);
        ui.press("gui.cancel");
        ui.await("the title screen again", () -> ui.screen() instanceof TitleScreen);
    }

    private void dryRun(String shot, String signal) throws Exception {
        pressAndCheckLocked("chunkpruner.screen.dry_run");
        awaitRunEnd(shot);
        ui.signal(signal, ui.screenText());
    }

    private void askForBackup(String shot) throws Exception {
        ui.press("chunkpruner.screen.prune");
        ui.await("the backup prompt", () -> ui.screen() instanceof BackupConfirmScreen);
        if (shot != null) {
            Thread.sleep(500);
            ui.screenshot(shot);
        }
    }

    private void awaitRunEnd(String shot) throws Exception {
        ui.await(
                "the end of the run",
                () -> Ui.isPrunerScreen(ui.screen()) && RUN_ENDS.stream().anyMatch(end -> Ui.shows(ui.screen(), end)));
        ui.screenshot(shot);
    }

    private void checkPrune(boolean expected, String when) throws Exception {
        boolean active = ui.onGameThread(() -> Ui.active(ui.screen(), "chunkpruner.screen.prune"));
        if (active != expected) {
            throw new IllegalStateException("Prune is " + (active ? "active " : "not active ") + when);
        }
    }

    /**
     * Until the run ends, looks every frame for the progress bar and its text. Once the screen has
     * drawn its bar with at least two pixels filled for 200 ms and has rebuilt its text to the regions
     * rewritten (it does once a second), the frame the game drew last holds both: the screenshot is
     * taken in that same game thread task, and the image must show the filled part and the frame of
     * the bar where the screen draws them. Returns what was seen, or null when the run ended before
     * the screen drew its bar.
     */
    private String watchProgress(String shot) throws Exception {
        long deadline = System.currentTimeMillis() + Ui.STEP_MILLIS;
        long seenAt = 0;
        long[] seen = null;
        while (System.currentTimeMillis() < deadline) {
            boolean capture = seenAt > 0 && System.currentTimeMillis() - seenAt >= 200;
            Bar bar = ui.onGameThread(() -> lookAtBar(shot, capture));
            if (bar == null) {
                if (seen != null || !ui.onGameThread(() -> running(ui.screen()))) {
                    return seen == null ? null : seen[0] + " of " + seen[1] + " regions, without its text";
                }
            } else if (bar.written() != null) {
                checkBarDrawn(shot, bar);
                String result =
                        bar.done() + " of " + bar.total() + " regions, drawn in the screenshot, with the text of"
                                + " its widget at " + bar.text()[0] + " of " + bar.text()[1];
                Ui.LOGGER.info("Chunk Pruner screen driver: progress bar at {}", result);
                return result;
            } else {
                seen = new long[] {bar.done(), bar.total()};
                if (seenAt == 0 && bar.filled()) {
                    seenAt = System.currentTimeMillis();
                }
            }
            Thread.sleep(20);
        }
        throw new IllegalStateException("Timed out watching the progress of the run on " + ui.screenText());
    }

    /**
     * What the progress bar showed: the regions done and to rewrite, whether two pixels of it are
     * filled, and, once captured, where the screenshot must show it.
     */
    private record Bar(
            long done,
            long total,
            boolean filled,
            long[] text,
            int guiWidth,
            int[] points,
            int[] colours,
            CompletableFuture<Component> written) {}

    /** On the game thread: the bar the screen draws, null if none, captured when asked to and ready. */
    private Bar lookAtBar(String shot, boolean capture) {
        Screen screen = ui.screen();
        long[] progress = Ui.progress(screen);
        if (progress == null) {
            return null;
        }
        int width = Ui.intField(screen, "BAR_WIDTH");
        boolean filled = progress[0] * width >= 2 * progress[1];
        long[] text = textProgress(screen, progress);
        if (!capture || text == null) {
            return new Bar(progress[0], progress[1], filled, null, 0, null, null, null);
        }
        int left = screen.width / 2 - width / 2;
        int top = Ui.intField(screen, "barTop");
        int height = Ui.intField(screen, "BAR_HEIGHT");
        int middle = top + height / 2;
        int black = 0xFF000000;
        // A filled pixel framed in black on its left, above and below; a dark background alone
        // cannot show that. The bar never shrinks, so the end of the bar unfilled now was unfilled
        // in the frame the game drew last.
        List<int[]> expected = new ArrayList<>(List.of(
                new int[] {left + 1, middle, Ui.intField(screen, "BAR_COLOR")},
                new int[] {left - 1, middle, black},
                new int[] {left + 1, top - 1, black},
                new int[] {left + 1, top + height, black}));
        if (progress[0] * width < (width - 2) * progress[1]) {
            expected.add(new int[] {left + width - 2, middle, black});
        }
        int[] points = new int[2 * expected.size()];
        int[] colours = new int[expected.size()];
        for (int i = 0; i < expected.size(); i++) {
            points[2 * i] = expected.get(i)[0];
            points[2 * i + 1] = expected.get(i)[1];
            colours[i] = expected.get(i)[2];
        }
        CompletableFuture<Component> written = new CompletableFuture<>();
        Game.screenshot(ui.game(), shot, written::complete);
        return new Bar(progress[0], progress[1], filled, text, screen.width, points, colours, written);
    }

    /**
     * The regions done and to rewrite that the progress text shows, once it shows more than 0 done;
     * null before. The screen rebuilds the text once a second, so it may lag behind the bar, but
     * never runs ahead of it nor names another total.
     */
    private static long[] textProgress(Screen screen, long[] progress) {
        Object[] args = Ui.argsOf(screen, "chunkpruner.screen.prune_running", "chunkpruner.screen.resume_running");
        if (args == null) {
            return null;
        }
        if (args.length != 2 || !(args[0] instanceof Number done) || !(args[1] instanceof Number total)) {
            throw new IllegalStateException("The progress text has the arguments " + Arrays.toString(args));
        }
        if (total.longValue() != progress[1] || done.longValue() > progress[0]) {
            throw new IllegalStateException(String.format(
                    "The progress text shows %d of %d regions while the bar is at %d of %d",
                    done.longValue(), total.longValue(), progress[0], progress[1]));
        }
        return done.longValue() > 0 ? new long[] {done.longValue(), total.longValue()} : null;
    }

    private void checkBarDrawn(String shot, Bar bar) throws Exception {
        Ui.requireSaved(shot, bar.written().get(Ui.STEP_MILLIS, TimeUnit.MILLISECONDS));
        int[] found = Game.pixels(ui.screenshotFile(shot), bar.guiWidth(), bar.points());
        for (int i = 0; i < found.length; i++) {
            if (!sameColour(found[i], bar.colours()[i])) {
                throw new IllegalStateException(String.format(
                        "The screenshot %s shows %08X at %d, %d of the interface, where the progress bar is %08X",
                        shot, found[i], bar.points()[2 * i], bar.points()[2 * i + 1], bar.colours()[i]));
            }
        }
    }

    private static boolean sameColour(int a, int b) {
        for (int shift = 0; shift < 24; shift += 8) {
            if (Math.abs((a >> shift & 0xFF) - (b >> shift & 0xFF)) > 8) {
                return false;
            }
        }
        return true;
    }

    /** On the game thread: whether a run is still going on the Chunk Pruner screen. */
    private static boolean running(Screen screen) {
        return Ui.isPrunerScreen(screen) && RUN_ENDS.stream().noneMatch(end -> Ui.shows(screen, end));
    }

    /**
     * Presses a button that starts a run and, in the same task on the game thread, checks that the
     * screen can no longer be left: the Edit World screen's access holds the world's session lock
     * for the whole run.
     */
    private void pressAndCheckLocked(String key) throws Exception {
        String problem = ui.onGameThread(() -> {
            String pressed = ui.pressNow(key);
            if (pressed != null) {
                return pressed;
            }
            if (!Ui.isPrunerScreen(ui.screen())) {
                return "the Chunk Pruner screen is not shown after " + key + " but " + ui.screen();
            }
            return lockedProblem(ui.screen());
        });
        if (problem != null) {
            throw new IllegalStateException(problem);
        }
        Ui.LOGGER.info("Chunk Pruner screen driver: pressed {}, the screen is locked during the run", key);
    }

    /**
     * Where the world backup runs behind the game's own waiting screen (26.3), the prune starts in
     * the game thread task that shows the Chunk Pruner screen again. The driver looks at the screen
     * in a task of its own every frame, so it sees it in the first frame after that task, while the
     * prune is still reading the world.
     */
    private void awaitRunAndCheckLocked() throws Exception {
        long deadline = System.currentTimeMillis() + Ui.STEP_MILLIS;
        while (true) {
            Optional<String> problem = ui.onGameThread(() -> Ui.isPrunerScreen(ui.screen())
                    ? Optional.of(Objects.requireNonNullElse(lockedProblem(ui.screen()), ""))
                    : null);
            if (problem != null) {
                if (!problem.get().isEmpty()) {
                    throw new IllegalStateException(problem.get());
                }
                Ui.LOGGER.info("Chunk Pruner screen driver: back after the world backup, the screen is locked");
                return;
            }
            if (System.currentTimeMillis() > deadline) {
                throw new IllegalStateException("Timed out waiting for the end of the world backup on " + ui.screen());
            }
        }
    }

    /** On the game thread: null when no button and no Escape leaves the screen of a running run. */
    private static String lockedProblem(Screen screen) {
        if (Ui.shows(screen, "chunkpruner.screen.backup_failed")) {
            return "the world backup failed (chunkpruner.screen.backup_failed), so no run started";
        }
        for (String done : RUN_ENDS) {
            if (Ui.shows(screen, done)) {
                return "the run had already ended (" + done + ") when the screen was checked";
            }
        }
        for (String button : List.of("chunkpruner.screen.dry_run", "chunkpruner.screen.prune", "gui.done")) {
            if (Ui.active(screen, button)) {
                return "the button " + button + " is active during a run";
            }
        }
        return screen.shouldCloseOnEsc() ? "Escape closes the screen during a run" : null;
    }
}
