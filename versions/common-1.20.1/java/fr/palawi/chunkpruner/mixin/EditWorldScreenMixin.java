package fr.palawi.chunkpruner.mixin;

import fr.palawi.chunkpruner.client.PrunerScreen;
import fr.palawi.chunkpruner.client.Texts;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.EditWorldScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * E2: the "Prune unvisited chunks" button of the Edit World screen. 1.20.1 places its buttons in
 * {@code init}, every 24 pixels, with a free row between Optimize World and the Save and Cancel
 * row: the button goes there, so the screen keeps its height.
 */
@Mixin(EditWorldScreen.class)
abstract class EditWorldScreenMixin extends Screen {
    @Shadow
    @Final
    private LevelStorageSource.LevelStorageAccess levelAccess;

    private EditWorldScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void chunkpruner$addButton(CallbackInfo ci) {
        this.addRenderableWidget(Button.builder(
                        Texts.of("chunkpruner.edit_world.button"),
                        b -> this.minecraft.setScreen(new PrunerScreen(this, levelAccess)))
                .bounds(this.width / 2 - 100, this.height / 4 + 120 + 5, 200, 20)
                .build());
    }
}
