package fr.palawi.chunkpruner.driver.neoforge;

import fr.palawi.chunkpruner.driver.ScreenDriver;
import net.neoforged.fml.common.Mod;

@Mod("chunkpruner_screen_driver")
public final class NeoForgeEntry {
    public NeoForgeEntry() {
        ScreenDriver.start();
    }
}
