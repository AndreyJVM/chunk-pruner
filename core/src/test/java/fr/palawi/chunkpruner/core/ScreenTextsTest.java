package fr.palawi.chunkpruner.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fr.palawi.chunkpruner.core.config.Json;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The singleplayer screen of every band shows its texts from {@code en_us.json}, with that English
 * as the fallback where the game does not load the file (Fabric without Fabric API): a key the code
 * uses and the file lacks would show as the key itself, and a text that asks for more values than the
 * code gives would fail when the screen formats it.
 */
class ScreenTextsTest {
    private static final Path VERSIONS = Path.of("..", "versions");
    private static final Path ENGLISH = VERSIONS.resolve("shared/resources/assets/chunkpruner/lang/en_us.json");
    // Two dots at least, which leaves out file names such as chunkpruner.json.
    private static final Pattern KEY = Pattern.compile("\"(chunkpruner\\.[a-z_]+\\.[a-z_.]+)\"");
    private static final Pattern SPECIFIER = Pattern.compile("%(?:(\\d+)\\$)?(.)");
    private static final String CALL = "Texts.of(";

    @Test
    void everyKeyTheBandsUseHasItsEnglishTextAndNoTextIsLeftOver() throws Exception {
        Object parsed = Json.parse(Files.readString(ENGLISH, StandardCharsets.UTF_8));
        assertTrue(parsed instanceof Map<?, ?>, "en_us.json is an object");
        Map<?, ?> english = (Map<?, ?>) parsed;
        english.forEach((key, value) -> assertTrue(value instanceof String, key + " has a text"));

        Set<String> used = new TreeSet<>();
        for (Path file : sources()) {
            Matcher matcher = KEY.matcher(Files.readString(file, StandardCharsets.UTF_8));
            while (matcher.find()) {
                used.add(matcher.group(1));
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

    @Test
    void noTextAsksForMoreValuesThanTheCodeGives() throws Exception {
        Map<?, ?> english = (Map<?, ?>) Json.parse(Files.readString(ENGLISH, StandardCharsets.UTF_8));
        Map<String, Integer> given = new TreeMap<>();
        for (Path file : sources()) {
            String source = Files.readString(file, StandardCharsets.UTF_8);
            for (int at = source.indexOf(CALL); at >= 0; at = source.indexOf(CALL, at + 1)) {
                List<String> arguments = arguments(source, at + CALL.length());
                Matcher keys = KEY.matcher(arguments.get(0));
                while (keys.find()) {
                    // Where two calls show the same text, the one that gives fewer values decides.
                    given.merge(keys.group(1), arguments.size() - 1, Math::min);
                }
            }
        }
        assertTrue(given.containsKey("chunkpruner.screen.settings_threshold"), "the scan found the calls: " + given);
        given.forEach((key, values) -> {
            String text = String.valueOf(english.get(key));
            Matcher specifiers = SPECIFIER.matcher(text);
            int plain = 0;
            int highest = 0;
            while (specifiers.find()) {
                assertEquals("s", specifiers.group(2), key + " only uses %s and %n$s: " + text);
                if (specifiers.group(1) == null) {
                    plain++;
                } else {
                    highest = Math.max(highest, Integer.parseInt(specifiers.group(1)));
                }
            }
            assertTrue(plain == 0 || highest == 0, key + " does not mix %s and %n$s: " + text);
            assertTrue(Math.max(plain, highest) <= values, key + " gets " + values + " values: " + text);
        });
    }

    /** The arguments of the call whose opening parenthesis ends at {@code from}, split at its commas. */
    private static List<String> arguments(String source, int from) {
        List<String> arguments = new ArrayList<>();
        int depth = 0;
        int start = from;
        boolean quoted = false;
        for (int i = from; i < source.length(); i++) {
            char c = source.charAt(i);
            if (quoted) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    quoted = false;
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == '(') {
                depth++;
            } else if (c == ')' && depth-- == 0) {
                arguments.add(source.substring(start, i));
                return arguments;
            } else if (c == ',' && depth == 0) {
                arguments.add(source.substring(start, i));
                start = i + 1;
            }
        }
        throw new AssertionError("a call that does not end");
    }

    private static List<Path> sources() throws Exception {
        try (Stream<Path> files = Files.walk(VERSIONS)) {
            return files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !VERSIONS.relativize(p)
                            .toString()
                            .replace('\\', '/')
                            .contains("/build/"))
                    .toList();
        }
    }
}
