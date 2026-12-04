package fr.palawi.chunkpruner.driver;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.EditWorldScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelStorageSource;

/**
 * What the driver does differently on 26.3: the screen moved to {@code Minecraft.gui}, and a button
 * press takes the input that pressed it.
 */
final class Game {
    // 26.3 lets the mod name the confirm button of the backup prompt.
    static final String BACKUP_CONFIRM = "chunkpruner.backup.confirm";
    private static final int ENTER = 257;

    // 26.3 makes the world backup on another thread, behind its own waiting screen.
    static final boolean BACKUP_IN_BACKGROUND = true;

    private Game() {}

    static Screen screen(Minecraft game) {
        return game.gui.screen();
    }

    static void setScreen(Minecraft game, Screen screen) {
        game.gui.setScreen(screen);
    }

    static boolean loaded(Minecraft game) {
        return game.gui.overlay() == null;
    }

    static Screen editWorld(Minecraft game, LevelStorageSource.LevelStorageAccess access, Runnable onClose)
            throws Exception {
        return EditWorldScreen.create(game, access, changed -> onClose.run());
    }

    static void close(LevelStorageSource.LevelStorageAccess access) {
        access.safeClose();
    }

    static void press(AbstractButton button) {
        button.onPress(new KeyEvent(ENTER, 0, 0));
    }

    static void screenshot(Minecraft game, String name) {
        screenshot(game, name, message -> {});
    }

    /** Calls {@code written} with the game's message once the file is written. */
    static void screenshot(Minecraft game, String name, Consumer<Component> written) {
        Screenshot.grab(game.gameDirectory, name, game.gameRenderer.mainRenderTarget(), 1, written);
    }

    /** The ARGB colours of a screenshot at x, y pairs of interface coordinates. */
    static int[] pixels(Path png, int guiWidth, int... guiPoints) throws IOException {
        try (InputStream in = Files.newInputStream(png);
                NativeImage image = NativeImage.read(in)) {
            double scale = image.getWidth() / (double) guiWidth;
            int[] colours = new int[guiPoints.length / 2];
            for (int i = 0; i < colours.length; i++) {
                colours[i] =
                        image.getPixel(Ui.toPixel(guiPoints[2 * i], scale), Ui.toPixel(guiPoints[2 * i + 1], scale));
            }
            return colours;
        }
    }

    /** As the Play Selected World button of the world list does. */
    static void openWorld(Minecraft game, String world) {
        game.createWorldOpenFlows().openWorld(world, () -> game.gui.setScreen(new TitleScreen()));
    }
}
