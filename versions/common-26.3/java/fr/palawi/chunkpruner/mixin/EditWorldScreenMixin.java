package fr.palawi.chunkpruner.mixin;

import fr.palawi.chunkpruner.client.PrunerScreen;
import fr.palawi.chunkpruner.client.Texts;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.layouts.LayoutElement;
import net.minecraft.client.gui.layouts.SpacerElement;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.EditWorldScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * E2: the "Prune unvisited chunks" button of the Edit World screen. The screen's vertical layout
 * already fills a 240 pixel high window, so the button takes the place of the empty 20 pixel
 * spacer above the Save and Cancel row (the second spacer the constructor adds) instead of adding
 * a row.
 */
@Mixin(EditWorldScreen.class)
abstract class EditWorldScreenMixin extends Screen {
    @Shadow
    @Final
    private LevelStorageSource.LevelStorageAccess levelAccess;

    @Unique
    private int chunkpruner$spacers;

    private EditWorldScreenMixin(Component title) {
        super(title);
    }

    @ModifyArg(
            method = "<init>",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/gui/layouts/LinearLayout;addChild(Lnet/minecraft/client/gui/layouts/LayoutElement;)Lnet/minecraft/client/gui/layouts/LayoutElement;"))
    private LayoutElement chunkpruner$replaceSpacer(LayoutElement child) {
        if (!(child instanceof SpacerElement) || ++chunkpruner$spacers != 2) {
            return child;
        }
        return Button.builder(
                        Texts.of("chunkpruner.edit_world.button"),
                        b -> this.minecraft.gui.setScreen(new PrunerScreen(this, levelAccess)))
                .width(200)
                .build();
    }
}
