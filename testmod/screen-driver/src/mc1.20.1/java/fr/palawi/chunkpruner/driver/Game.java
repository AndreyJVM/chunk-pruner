package fr.palawi.chunkpruner.driver;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.EditWorldScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelStorageSource;

/** What the driver does differently on 1.20.1. */
final class Game {
    static final String BACKUP_CONFIRM = "selectWorld.backupJoinConfirmButton";

    // The world backup runs on the game thread, before the backup prompt's callback returns.
    static final boolean BACKUP_IN_BACKGROUND = false;

    private Game() {}

    static Screen screen(Minecraft game) {
        return game.screen;
    }

    static void setScreen(Minecraft game, Screen screen) {
        game.setScreen(screen);
    }

    static boolean loaded(Minecraft game) {
        return game.getOverlay() == null;
    }

    static Screen editWorld(Minecraft game, LevelStorageSource.LevelStorageAccess access, Runnable onClose)
            throws Exception {
        return new EditWorldScreen(changed -> onClose.run(), access);
    }

    static void close(LevelStorageSource.LevelStorageAccess access) {
        try {
            access.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void press(AbstractButton button) {
        button.onPress();
    }

    static void screenshot(Minecraft game, String name) {
        screenshot(game, name, message -> {});
    }

    /** Calls {@code written} with the game's message once the file is written. */
    static void screenshot(Minecraft game, String name, Consumer<Component> written) {
        Screenshot.grab(game.gameDirectory, name, game.getMainRenderTarget(), written);
    }

    /** The ARGB colours of a screenshot at x, y pairs of interface coordinates. */
    static int[] pixels(Path png, int guiWidth, int... guiPoints) throws IOException {
        try (InputStream in = Files.newInputStream(png);
                NativeImage image = NativeImage.read(in)) {
            double scale = image.getWidth() / (double) guiWidth;
            int[] colours = new int[guiPoints.length / 2];
            for (int i = 0; i < colours.length; i++) {
                int abgr = image.getPixelRGBA(
                        Ui.toPixel(guiPoints[2 * i], scale), Ui.toPixel(guiPoints[2 * i + 1], scale));
                // getPixelRGBA returns the bytes in ABGR order.
                colours[i] = (abgr & 0xFF00FF00) | (abgr & 0xFF) << 16 | (abgr >> 16 & 0xFF);
            }
            return colours;
        }
    }

    /** As the Play Selected World button of the world list does. */
    static void openWorld(Minecraft game, String world) {
        game.createWorldOpenFlows().loadLevel(new TitleScreen(), world);
    }
}
