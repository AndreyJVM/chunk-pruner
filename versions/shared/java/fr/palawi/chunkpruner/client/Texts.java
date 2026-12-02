package fr.palawi.chunkpruner.client;

import fr.palawi.chunkpruner.core.ModInfo;
import fr.palawi.chunkpruner.core.config.Json;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The texts of the singleplayer screen. Fabric without Fabric API loads no mod resources, so the
 * game never reads {@code assets/chunkpruner/lang} there: each text carries the English of that
 * file as its fallback, and where the game loads the file (Forge, NeoForge, a resource pack) its
 * translation wins. Client only, like the screen.
 */
public final class Texts {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModInfo.MOD_ID);
    private static final String ENGLISH_FILE = "/assets/chunkpruner/lang/en_us.json";
    private static final Map<String, String> ENGLISH = english();

    private Texts() {}

    public static MutableComponent of(String key, Object... args) {
        String fallback = ENGLISH.get(key);
        if (fallback == null) {
            LOGGER.error("Chunk Pruner: no English text for {} in {}", key, ENGLISH_FILE);
        }
        return Component.translatableWithFallback(key, fallback, args);
    }

    private static Map<String, String> english() {
        try (InputStream in = Texts.class.getResourceAsStream(ENGLISH_FILE)) {
            if (in == null) {
                LOGGER.error(
                        "Chunk Pruner: {} is missing from the mod, the screen shows translation keys", ENGLISH_FILE);
                return Map.of();
            }
            Map<String, String> texts = new HashMap<>();
            if (Json.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)) instanceof Map<?, ?> entries) {
                entries.forEach((key, value) -> {
                    if (value instanceof String text) {
                        texts.put(String.valueOf(key), text);
                    }
                });
            }
            return Map.copyOf(texts);
        } catch (Exception e) {
            LOGGER.error("Chunk Pruner: {} cannot be read, the screen shows translation keys", ENGLISH_FILE, e);
            return Map.of();
        }
    }
}
