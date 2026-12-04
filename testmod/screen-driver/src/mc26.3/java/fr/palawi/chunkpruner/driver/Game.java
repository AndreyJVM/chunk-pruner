package fr.palawi.chunkpruner.driver;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.EditWorldScreen;
import net.minecraft.client.input.KeyEvent;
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
        Screenshot.grab(game.gameDirectory, name, game.gameRenderer.mainRenderTarget(), 1, message -> {});
    }

    /** As the Play Selected World button of the world list does. */
    static void openWorld(Minecraft game, String world) {
        game.createWorldOpenFlows().openWorld(world, () -> game.gui.setScreen(new TitleScreen()));
    }
}
