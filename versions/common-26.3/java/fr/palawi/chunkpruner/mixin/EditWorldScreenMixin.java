package fr.palawi.chunkpruner.mixin;

import fr.palawi.chunkpruner.client.PrunerScreen;
import it.unimi.dsi.fastutil.booleans.BooleanConsumer;
import fr.palawi.chunkpruner.client.Texts;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.layouts.LinearLayout;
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

/** E2: the "Prune unvisited chunks" button, under the vanilla buttons of the Edit World screen. */
@Mixin(EditWorldScreen.class)
abstract class EditWorldScreenMixin extends Screen {
    @Shadow
    @Final
    private LinearLayout layout;

    @Shadow
    @Final
    private LevelStorageSource.LevelStorageAccess levelAccess;

    private EditWorldScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "<init>", at = @At("TAIL"))
    private void chunkpruner$addButton(
            Minecraft minecraft,
            LevelStorageSource.LevelStorageAccess access,
            String name,
            BooleanConsumer callback,
            CallbackInfo ci) {
        Button button = Button.builder(
                        Texts.of("chunkpruner.edit_world.button"),
                        b -> minecraft.gui.setScreen(new PrunerScreen(this, levelAccess)))
                .width(200)
                .build();
        this.layout.addChild(button);
        this.addRenderableWidget(button);
    }
}
