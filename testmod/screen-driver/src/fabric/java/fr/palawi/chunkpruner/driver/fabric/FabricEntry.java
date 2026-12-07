package fr.palawi.chunkpruner.driver.fabric;

import fr.palawi.chunkpruner.driver.ScreenDriver;
import net.fabricmc.api.ClientModInitializer;

public final class FabricEntry implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ScreenDriver.start();
    }
}
