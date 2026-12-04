package fr.palawi.chunkpruner.driver;

import java.io.IOException;
import java.io.UncheckedIOException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.EditWorldScreen;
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
        Screenshot.grab(game.gameDirectory, name, game.getMainRenderTarget(), message -> {});
    }

    /** As the Play Selected World button of the world list does. */
    static void openWorld(Minecraft game, String world) {
        game.createWorldOpenFlows().loadLevel(new TitleScreen(), world);
    }
}
