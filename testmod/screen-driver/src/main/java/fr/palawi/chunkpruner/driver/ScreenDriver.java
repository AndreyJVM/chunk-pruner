package fr.palawi.chunkpruner.driver;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.BackupConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.EditWorldScreen;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Test tool for scripts/check-singleplayer-screen.ps1: in the real client (1.20.1, 1.21.1 or 26.3,
 * through {@link Game}), opens the Edit World screen of one world, presses the Chunk Pruner button,
 * runs a dry run, waits for the script's go-ahead, prunes after the vanilla world backup, then
 * closes the screens and the game. It presses buttons the way a click does
 * ({@link AbstractButton#onPress}), on the game thread, and tells the script where it is with
 * files in a signal folder. Does nothing unless the system properties
 * {@code chunkpruner.driver.world} and {@code chunkpruner.driver.signals} are set.
 */
public final class ScreenDriver implements ClientModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger("chunkpruner-driver");
    private static final String PRUNER_SCREEN = "fr.palawi.chunkpruner.client.PrunerScreen";
    private static final long STEP_MILLIS = TimeUnit.MINUTES.toMillis(5);

    @Override
    public void onInitializeClient() {
        String world = System.getProperty("chunkpruner.driver.world");
        String signals = System.getProperty("chunkpruner.driver.signals");
        if (world == null || signals == null) {
            return;
        }
        Thread thread = new Thread(() -> drive(world, Path.of(signals)), "chunkpruner-screen-driver");
        thread.setDaemon(true);
        thread.start();
    }

    private static void drive(String world, Path signals) {
        Minecraft game = Minecraft.getInstance();
        try {
            // The resource loading overlay covers the screens until the game has loaded.
            await(game, "the title screen", () -> Game.screen(game) instanceof TitleScreen && Game.loaded(game));
            onGameThread(game, () -> {
                try {
                    LevelStorageSource.LevelStorageAccess access =
                            game.getLevelSource().createAccess(world);
                    // As the world list does: the screen's callback closes the world access.
                    Game.setScreen(game, Game.editWorld(game, access, () -> {
                        Game.close(access);
                        Game.setScreen(game, new TitleScreen());
                    }));
                } catch (Exception e) {
                    throw new IllegalStateException("The Edit World screen did not open: " + e, e);
                }
                return null;
            });
            await(game, "the Edit World screen", () -> Game.screen(game) instanceof EditWorldScreen);
            Thread.sleep(500);
            screenshot(game, "chunkpruner-edit-world.png");
            press(game, "chunkpruner.edit_world.button");
            await(game, "the Chunk Pruner screen", () -> isPrunerScreen(Game.screen(game)));
            signal(signals, "screen-open", screenText(game));
            String before = onGameThread(game, () -> active(Game.screen(game), "chunkpruner.screen.prune")
                    ? "Prune is active before any dry run"
                    : null);
            if (before != null) {
                throw new IllegalStateException(before);
            }
            pressAndCheckLocked(game, "chunkpruner.screen.dry_run");
            await(game, "the end of the dry run", () -> shows(Game.screen(game), "chunkpruner.screen.dry_run_done")
                    || shows(Game.screen(game), "chunkpruner.screen.failed"));
            screenshot(game, "chunkpruner-dry-run.png");
            signal(signals, "dry-run-done", screenText(game));
            await(game, "the go-ahead to prune", () -> Files.exists(signals.resolve("go-prune")));
            press(game, "chunkpruner.screen.prune");
            await(game, "the backup prompt", () -> Game.screen(game) instanceof BackupConfirmScreen);
            if (Game.BACKUP_IN_BACKGROUND) {
                press(game, Game.BACKUP_CONFIRM);
                awaitRunAndCheckLocked(game);
            } else {
                pressAndCheckLocked(game, Game.BACKUP_CONFIRM);
            }
            // A prune of a small world can end within a frame, so the bar is captured only when seen.
            long seenUntil = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < seenUntil) {
                if (onGameThread(game, () -> shows(Game.screen(game), "chunkpruner.screen.prune_running"))) {
                    Thread.sleep(100);
                    screenshot(game, "chunkpruner-progress.png");
                    break;
                }
                if (onGameThread(game, () -> !shows(Game.screen(game), "chunkpruner.screen.prune_preparing")
                        && isPrunerScreen(Game.screen(game)))) {
                    break;
                }
                Thread.sleep(20);
            }
            await(game, "the end of the prune", () -> isPrunerScreen(Game.screen(game))
                    && (shows(Game.screen(game), "chunkpruner.screen.prune_done")
                            || shows(Game.screen(game), "chunkpruner.screen.prune_done_no_backup")
                            || shows(Game.screen(game), "chunkpruner.screen.failed")));
            screenshot(game, "chunkpruner-prune.png");
            String after = onGameThread(game, () -> active(Game.screen(game), "chunkpruner.screen.prune")
                    ? "Prune is active again after a prune, without a new dry run"
                    : null);
            if (after != null) {
                throw new IllegalStateException(after);
            }
            signal(signals, "prune-done", screenText(game));
            press(game, "gui.done");
            await(game, "the Edit World screen again", () -> Game.screen(game) instanceof EditWorldScreen);
            press(game, "gui.cancel");
            await(game, "the title screen again", () -> Game.screen(game) instanceof TitleScreen);
            signal(signals, "closed", "");
        } catch (Exception e) {
            LOGGER.error("Chunk Pruner screen driver stopped", e);
            signal(signals, "failed", String.valueOf(e));
        } finally {
            game.execute(game::stop);
        }
    }

    private static boolean isPrunerScreen(Screen screen) {
        return screen != null && screen.getClass().getName().equals(PRUNER_SCREEN);
    }

    private static <T> T onGameThread(Minecraft game, Supplier<T> action) throws Exception {
        return game.submit(action).get(30, TimeUnit.SECONDS);
    }

    private static void await(Minecraft game, String what, BooleanSupplier done) throws Exception {
        long deadline = System.currentTimeMillis() + STEP_MILLIS;
        while (!onGameThread(game, done::getAsBoolean)) {
            if (System.currentTimeMillis() > deadline) {
                throw new IllegalStateException("Timed out waiting for " + what + " on " + Game.screen(game));
            }
            Thread.sleep(250);
        }
        LOGGER.info("Chunk Pruner screen driver: reached {}", what);
    }

    /** Presses the active button whose label is the translation key, as a click does. */
    private static void press(Minecraft game, String key) throws Exception {
        String problem = onGameThread(game, () -> pressNow(game, key));
        if (problem != null) {
            throw new IllegalStateException(problem);
        }
        LOGGER.info("Chunk Pruner screen driver: pressed {}", key);
    }

    /**
     * Presses a button that starts a run and, in the same task on the game thread, checks that the
     * screen can no longer be left: the Edit World screen's access holds the world's session lock
     * for the whole run.
     */
    private static void pressAndCheckLocked(Minecraft game, String key) throws Exception {
        String problem = onGameThread(game, () -> {
            String pressed = pressNow(game, key);
            if (pressed != null) {
                return pressed;
            }
            if (!isPrunerScreen(Game.screen(game))) {
                return "the Chunk Pruner screen is not shown after " + key + " but " + Game.screen(game);
            }
            return lockedProblem(game);
        });
        if (problem != null) {
            throw new IllegalStateException(problem);
        }
        LOGGER.info("Chunk Pruner screen driver: pressed {}, the screen is locked during the run", key);
    }

    /**
     * Where the world backup runs behind the game's own waiting screen (26.3), the prune starts in
     * the game thread task that shows the Chunk Pruner screen again. The driver looks at the screen
     * in a task of its own every frame, so it sees it in the first frame after that task, while the
     * prune is still reading the world.
     */
    private static void awaitRunAndCheckLocked(Minecraft game) throws Exception {
        long deadline = System.currentTimeMillis() + STEP_MILLIS;
        while (true) {
            Optional<String> problem = onGameThread(game, () -> isPrunerScreen(Game.screen(game))
                    ? Optional.of(Objects.requireNonNullElse(lockedProblem(game), ""))
                    : null);
            if (problem != null) {
                if (!problem.get().isEmpty()) {
                    throw new IllegalStateException(problem.get());
                }
                LOGGER.info("Chunk Pruner screen driver: back after the world backup, the screen is locked");
                return;
            }
            if (System.currentTimeMillis() > deadline) {
                throw new IllegalStateException("Timed out waiting for the end of the world backup on "
                        + Game.screen(game));
            }
        }
    }

    /** On the game thread: null when no button and no Escape leaves the screen of a running run. */
    private static String lockedProblem(Minecraft game) {
        Screen screen = Game.screen(game);
        for (String done : List.of(
                "chunkpruner.screen.dry_run_done",
                "chunkpruner.screen.prune_done",
                "chunkpruner.screen.prune_done_no_backup",
                "chunkpruner.screen.failed")) {
            if (shows(screen, done)) {
                return "the run had already ended (" + done + ") when the screen was checked";
            }
        }
        for (String button : List.of("chunkpruner.screen.dry_run", "chunkpruner.screen.prune", "gui.done")) {
            if (active(screen, button)) {
                return "the button " + button + " is active during a run";
            }
        }
        return screen.shouldCloseOnEsc() ? "Escape closes the screen during a run" : null;
    }

    /** On the game thread: presses the button, or says why it could not. */
    private static String pressNow(Minecraft game, String key) {
        for (AbstractWidget widget : widgets(Game.screen(game))) {
            if (widget instanceof AbstractButton button && key.equals(keyOf(button))) {
                if (!button.active) {
                    return "the button " + key + " is not active";
                }
                Game.press(button);
                return null;
            }
        }
        return "no button " + key + " on " + Game.screen(game);
    }

    private static boolean active(Screen screen, String key) {
        return widgets(screen).stream()
                .anyMatch(widget -> widget instanceof AbstractButton && widget.active && key.equals(keyOf(widget)));
    }

    private static boolean shows(Screen screen, String key) {
        return widgets(screen).stream().anyMatch(widget -> key.equals(keyOf(widget)));
    }

    private static String screenText(Minecraft game) throws Exception {
        return onGameThread(game, () -> {
            StringBuilder text = new StringBuilder();
            for (AbstractWidget widget : widgets(Game.screen(game))) {
                if (widget instanceof MultiLineTextWidget) {
                    text.append(widget.getMessage().getString()).append('\n');
                }
            }
            return text.toString();
        });
    }

    private static List<AbstractWidget> widgets(Screen screen) {
        List<AbstractWidget> widgets = new ArrayList<>();
        if (screen != null) {
            for (GuiEventListener child : screen.children()) {
                if (child instanceof AbstractWidget widget) {
                    widgets.add(widget);
                }
            }
        }
        return widgets;
    }

    private static String keyOf(AbstractWidget widget) {
        return widget.getMessage().getContents() instanceof TranslatableContents translatable
                ? translatable.getKey()
                : null;
    }

    private static void screenshot(Minecraft game, String name) throws Exception {
        onGameThread(game, () -> {
            Game.screenshot(game, name);
            return null;
        });
    }

    private static void signal(Path signals, String name, String text) {
        try {
            Files.createDirectories(signals);
            Path temp = signals.resolve(name + ".tmp");
            Files.writeString(temp, text, StandardCharsets.UTF_8);
            Files.move(temp, signals.resolve(name));
        } catch (Exception e) {
            LOGGER.error("Chunk Pruner screen driver could not write the signal {}", name, e);
        }
    }
}
