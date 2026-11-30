package fr.palawi.chunkpruner.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fr.palawi.chunkpruner.core.config.Json;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The singleplayer screen of every band shows its texts from {@code en_us.json}, with that English
 * as the fallback where the game does not load the file (Fabric without Fabric API): a key the code
 * uses and the file lacks would show as the key itself.
 */
class ScreenTextsTest {
    private static final Path VERSIONS = Path.of("..", "versions");
    private static final Path ENGLISH = VERSIONS.resolve("shared/resources/assets/chunkpruner/lang/en_us.json");
    // Two dots at least, which leaves out file names such as chunkpruner.json.
    private static final Pattern KEY = Pattern.compile("\"(chunkpruner\\.[a-z_]+\\.[a-z_.]+)\"");

    @Test
    void everyKeyTheBandsUseHasItsEnglishTextAndNoTextIsLeftOver() throws Exception {
        Object parsed = Json.parse(Files.readString(ENGLISH, StandardCharsets.UTF_8));
        assertTrue(parsed instanceof Map<?, ?>, "en_us.json is an object");
        Map<?, ?> english = (Map<?, ?>) parsed;
        english.forEach((key, value) -> assertTrue(value instanceof String, key + " has a text"));

        Set<String> used = new TreeSet<>();
        try (Stream<Path> files = Files.walk(VERSIONS)) {
            List<Path> sources = files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !VERSIONS.relativize(p)
                            .toString()
                            .replace('\\', '/')
                            .contains("/build/"))
                    .toList();
            for (Path file : sources) {
                Matcher matcher = KEY.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (matcher.find()) {
                    used.add(matcher.group(1));
                }
            }
        }
        assertTrue(used.contains("chunkpruner.edit_world.button"), "the scan found the screen's keys: " + used);
        Set<String> missing = new TreeSet<>(used);
        missing.removeAll(english.keySet());
        assertEquals(Set.of(), missing, "keys without an English text");
        Set<String> unused = new TreeSet<>();
        english.keySet().forEach(key -> unused.add(String.valueOf(key)));
        unused.removeAll(used);
        assertEquals(Set.of(), unused, "English texts no code uses");
    }
}
