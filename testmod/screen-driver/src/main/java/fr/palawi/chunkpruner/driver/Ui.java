package fr.palawi.chunkpruner.driver;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What the driver does on the game thread: it waits for a screen, presses a button the way a click
 * does ({@link AbstractButton#onPress}), reads the texts of the screen and takes screenshots. It
 * also writes the signal files the script waits for.
 */
final class Ui {
    static final Logger LOGGER = LoggerFactory.getLogger("chunkpruner-driver");
    static final long STEP_MILLIS = TimeUnit.MINUTES.toMillis(5);
    private static final String PRUNER_SCREEN = "fr.palawi.chunkpruner.client.PrunerScreen";

    private final Minecraft game;
    private final Path signals;

    Ui(Minecraft game, Path signals) {
        this.game = game;
        this.signals = signals;
    }

    Minecraft game() {
        return game;
    }

    Screen screen() {
        return Game.screen(game);
    }

    static boolean isPrunerScreen(Screen screen) {
        return screen != null && screen.getClass().getName().equals(PRUNER_SCREEN);
    }

    // Forge and NeoForge load mods while the game thread is still busy, so a task can wait long.
    <T> T onGameThread(Supplier<T> action) throws Exception {
        return game.submit(action).get(STEP_MILLIS, TimeUnit.MILLISECONDS);
    }

    void await(String what, BooleanSupplier done) throws Exception {
        long deadline = System.currentTimeMillis() + STEP_MILLIS;
        while (!onGameThread(done::getAsBoolean)) {
            if (System.currentTimeMillis() > deadline) {
                throw new IllegalStateException(
                        "Timed out waiting for " + what + " on " + onGameThread(() -> String.valueOf(screen())));
            }
            Thread.sleep(250);
        }
        LOGGER.info("Chunk Pruner screen driver: reached {}", what);
    }

    /** Presses the active button whose label is the translation key, as a click does. */
    void press(String key) throws Exception {
        String problem = onGameThread(() -> pressNow(key));
        if (problem != null) {
            throw new IllegalStateException(problem);
        }
        LOGGER.info("Chunk Pruner screen driver: pressed {}", key);
    }

    /** On the game thread: presses the button, or says why it could not. */
    String pressNow(String key) {
        for (AbstractWidget widget : widgets(screen())) {
            if (widget instanceof AbstractButton button && key.equals(keyOf(button))) {
                if (!button.active) {
                    return "the button " + key + " is not active";
                }
                Game.press(button);
                return null;
            }
        }
        return "no button " + key + " on " + screen();
    }

    /** Whether the screen's button with that key is active; a missing button is an error, not inactive. */
    static boolean active(Screen screen, String key) {
        for (AbstractWidget widget : widgets(screen)) {
            if (widget instanceof AbstractButton && key.equals(keyOf(widget))) {
                return widget.active;
            }
        }
        throw new IllegalStateException("No button " + key + " on " + screen);
    }

    static boolean shows(Screen screen, String key) {
        return widgets(screen).stream().anyMatch(widget -> key.equals(keyOf(widget)));
    }

    /** The arguments of the first widget showing one of the keys, or null when none shows them. */
    static Object[] argsOf(Screen screen, String... keys) {
        for (AbstractWidget widget : widgets(screen)) {
            if (widget.getMessage().getContents() instanceof TranslatableContents translatable
                    && List.of(keys).contains(translatable.getKey())) {
                return translatable.getArgs();
            }
        }
        return null;
    }

    String screenText() throws Exception {
        return onGameThread(() -> {
            StringBuilder text = new StringBuilder();
            for (AbstractWidget widget : widgets(screen())) {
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

    /**
     * On the game thread: the regions done and to rewrite of the Chunk Pruner screen's run while the
     * screen draws its progress bar (its own {@code ScreenFlow.showsProgress}), else null. The screen
     * keeps its run and flow private, so they are read by reflection; the mod's own names are never
     * remapped.
     */
    static long[] progress(Screen screen) {
        if (!isPrunerScreen(screen)) {
            return null;
        }
        try {
            Object run = field(screen, "run");
            if (run == null) {
                return null;
            }
            Object state = call(run, "state");
            Object mode = call(run, "mode");
            long total = (Long) call(run, "regionsToRewrite");
            Object flow = field(screen, "flow");
            Method shows = null;
            for (Method method : flow.getClass().getMethods()) {
                if (method.getName().equals("showsProgress")) {
                    shows = method;
                }
            }
            if (shows == null) {
                throw new NoSuchMethodException("ScreenFlow.showsProgress");
            }
            boolean drawn = (Boolean) shows.invoke(flow, state, mode, total);
            return drawn ? new long[] {(Long) call(run, "regionsDone"), total} : null;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("The Chunk Pruner screen's run cannot be read: " + e, e);
        }
    }

    /** A private int field of the Chunk Pruner screen, such as the size and colour of its bar. */
    static int intField(Screen screen, String name) {
        try {
            return (Integer) field(screen, name);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("The Chunk Pruner screen has no field " + name + ": " + e, e);
        }
    }

    private static Object field(Screen screen, String name) throws ReflectiveOperationException {
        Field field = screen.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(Modifier.isStatic(field.getModifiers()) ? null : screen);
    }

    private static Object call(Object target, String method) throws ReflectiveOperationException {
        return target.getClass().getMethod(method).invoke(target);
    }

    /** The screenshot pixel in the middle of an interface pixel. */
    static int toPixel(int gui, double scale) {
        return (int) ((gui + 0.5) * scale);
    }

    /** The screenshot file; {@link Game#screenshot} writes it in the client's screenshots folder. */
    Path screenshotFile(String name) {
        return game.gameDirectory.toPath().resolve("screenshots").resolve(name);
    }

    /** Takes a screenshot and waits for the game to say it saved it. */
    void screenshot(String name) throws Exception {
        CompletableFuture<Component> written = new CompletableFuture<>();
        onGameThread(() -> {
            Game.screenshot(game, name, written::complete);
            return null;
        });
        requireSaved(name, written.get(STEP_MILLIS, TimeUnit.MILLISECONDS));
    }

    /** Throws with the game's message unless it says the screenshot was saved. */
    static void requireSaved(String name, Component message) {
        if (!(message.getContents() instanceof TranslatableContents translatable)
                || !translatable.getKey().equals("screenshot.success")) {
            throw new IllegalStateException(
                    "The game did not save the screenshot " + name + ": " + message.getString());
        }
    }

    void signal(String name, String text) {
        signal(signals, name, text);
    }

    /**
     * Writes a signal for the script. A step signal that cannot be written stops the driver, which
     * then reports why in the failed signal; only a failed signal that cannot be written is logged
     * and left, since nothing else can tell the script.
     */
    static void signal(Path signals, String name, String text) {
        try {
            Files.createDirectories(signals);
            Path temp = signals.resolve(name + ".tmp");
            Files.writeString(temp, text, StandardCharsets.UTF_8);
            Files.move(temp, signals.resolve(name));
        } catch (IOException e) {
            if (!name.equals("failed")) {
                throw new UncheckedIOException("Could not write the signal " + name, e);
            }
            LOGGER.error("Chunk Pruner screen driver could not write the signal {}", name, e);
        }
    }

    /** Waits for the file the script writes once it has checked or prepared what comes next. */
    void awaitGoAhead(String name) throws Exception {
        long deadline = System.currentTimeMillis() + STEP_MILLIS;
        while (!Files.exists(signals.resolve(name))) {
            if (System.currentTimeMillis() > deadline) {
                throw new IllegalStateException("Timed out waiting for the go-ahead " + name);
            }
            Thread.sleep(250);
        }
    }
}
