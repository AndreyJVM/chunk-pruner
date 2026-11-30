package fr.palawi.chunkpruner.driver;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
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
 * Test tool for scripts/check-singleplayer-screen.ps1: in the real 1.21.1 client, opens the Edit
 * World screen of one world, presses the Chunk Pruner button, runs a dry run, waits for the
 * script's go-ahead, prunes after the vanilla world backup, then closes the screens and the game. It
 * presses buttons the way a click does ({@link AbstractButton#onPress}), on the game thread, and
 * tells the script where it is with files in a signal folder. Does nothing unless the system
 * properties {@code chunkpruner.driver.world} and {@code chunkpruner.driver.signals} are set.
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
            await(game, "the title screen", () -> game.screen instanceof TitleScreen && game.getOverlay() == null);
            onGameThread(game, () -> {
                try {
                    LevelStorageSource.LevelStorageAccess access =
                            game.getLevelSource().createAccess(world);
                    // As the world list does: the screen's callback closes the world access.
                    game.setScreen(EditWorldScreen.create(game, access, changed -> {
                        access.safeClose();
                        game.setScreen(new TitleScreen());
                    }));
                } catch (Exception e) {
                    throw new IllegalStateException("The Edit World screen did not open: " + e, e);
                }
                return null;
            });
            await(game, "the Edit World screen", () -> game.screen instanceof EditWorldScreen);
            Thread.sleep(500);
            screenshot(game, "chunkpruner-edit-world.png");
            press(game, "chunkpruner.edit_world.button");
            await(game, "the Chunk Pruner screen", () -> isPrunerScreen(game.screen));
            signal(signals, "screen-open", screenText(game));
            String before = onGameThread(game, () -> active(game.screen, "chunkpruner.screen.prune")
                    ? "Prune is active before any dry run"
                    : null);
            if (before != null) {
                throw new IllegalStateException(before);
            }
            pressAndCheckLocked(game, "chunkpruner.screen.dry_run");
            await(game, "the end of the dry run", () -> shows(game.screen, "chunkpruner.screen.dry_run_done")
                    || shows(game.screen, "chunkpruner.screen.failed"));
            screenshot(game, "chunkpruner-dry-run.png");
            signal(signals, "dry-run-done", screenText(game));
            await(game, "the go-ahead to prune", () -> Files.exists(signals.resolve("go-prune")));
            press(game, "chunkpruner.screen.prune");
            await(game, "the backup prompt", () -> game.screen instanceof BackupConfirmScreen);
            pressAndCheckLocked(game, "selectWorld.backupJoinConfirmButton");
            // A prune of a small world can end within a frame, so the bar is captured only when seen.
            long seenUntil = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < seenUntil) {
                if (onGameThread(game, () -> shows(game.screen, "chunkpruner.screen.prune_running"))) {
                    Thread.sleep(100);
                    screenshot(game, "chunkpruner-progress.png");
                    break;
                }
                if (onGameThread(game, () -> !shows(game.screen, "chunkpruner.screen.prune_preparing")
                        && isPrunerScreen(game.screen))) {
                    break;
                }
                Thread.sleep(20);
            }
            await(game, "the end of the prune", () -> isPrunerScreen(game.screen)
                    && (shows(game.screen, "chunkpruner.screen.prune_done")
                            || shows(game.screen, "chunkpruner.screen.prune_done_no_backup")
                            || shows(game.screen, "chunkpruner.screen.failed")));
            screenshot(game, "chunkpruner-prune.png");
            String after = onGameThread(game, () -> active(game.screen, "chunkpruner.screen.prune")
                    ? "Prune is active again after a prune, without a new dry run"
                    : null);
            if (after != null) {
                throw new IllegalStateException(after);
            }
            signal(signals, "prune-done", screenText(game));
            press(game, "gui.done");
            await(game, "the Edit World screen again", () -> game.screen instanceof EditWorldScreen);
            press(game, "gui.cancel");
            await(game, "the title screen again", () -> game.screen instanceof TitleScreen);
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
                throw new IllegalStateException("Timed out waiting for " + what + " on " + game.screen);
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
            if (!isPrunerScreen(game.screen)) {
                return "the Chunk Pruner screen is not shown after " + key + " but " + game.screen;
            }
            for (String button : List.of("chunkpruner.screen.dry_run", "chunkpruner.screen.prune", "gui.done")) {
                if (active(game.screen, button)) {
                    return "the button " + button + " is active during a run";
                }
            }
            return game.screen.shouldCloseOnEsc() ? "Escape closes the screen during a run" : null;
        });
        if (problem != null) {
            throw new IllegalStateException(problem);
        }
        LOGGER.info("Chunk Pruner screen driver: pressed {}, the screen is locked during the run", key);
    }

    /** On the game thread: presses the button, or says why it could not. */
    private static String pressNow(Minecraft game, String key) {
        for (AbstractWidget widget : widgets(game.screen)) {
            if (widget instanceof AbstractButton button && key.equals(keyOf(button))) {
                if (!button.active) {
                    return "the button " + key + " is not active";
                }
                button.onPress();
                return null;
            }
        }
        return "no button " + key + " on " + game.screen;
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
            for (AbstractWidget widget : widgets(game.screen)) {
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
            Screenshot.grab(game.gameDirectory, name, game.getMainRenderTarget(), message -> {});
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
