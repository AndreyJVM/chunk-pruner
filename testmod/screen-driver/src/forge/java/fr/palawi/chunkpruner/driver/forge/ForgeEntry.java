package fr.palawi.chunkpruner.driver.forge;

import fr.palawi.chunkpruner.driver.ScreenDriver;
import net.minecraftforge.fml.common.Mod;

@Mod("chunkpruner_screen_driver")
public final class ForgeEntry {
    public ForgeEntry() {
        ScreenDriver.start();
    }
}
