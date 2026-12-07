package fr.palawi.chunkpruner.core.fixture;

import fr.palawi.chunkpruner.core.config.Config;
import fr.palawi.chunkpruner.core.engine.Engine;
import fr.palawi.chunkpruner.core.engine.RunContext;
import fr.palawi.chunkpruner.core.engine.RunListener;
import fr.palawi.chunkpruner.core.engine.RunMode;
import fr.palawi.chunkpruner.core.engine.RunSettings;
import fr.palawi.chunkpruner.core.fixture.ReferenceWorld.Chunk;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Test-only entry point for {@code scripts/check-pruned-world.ps1}, which opens a pruned copy on a
 * real server. It lives in the test sources, so it is never in a mod JAR, and
 * {@code check-release-artifacts.ps1} refuses any JAR that contains it.
 *
 * <ul>
 *   <li>{@code prune <world>}: prunes with the default config and prints {@code target <x> <z>},
 *       a pruned chunk whose neighbours were all pruned too.
 *   <li>{@code prune-interrupted <world>}: the same, but the prune runs in a second process that
 *       is killed after its first region (S5); the next run finishes it from the journal.
 *   <li>{@code interrupt <world>}: only the killed prune, which leaves the world with its journal
 *       for {@code scripts/check-singleplayer-screen.ps1}.
 *   <li>{@code absent <world> <x> <z>} and {@code generated <world> <x> <z>}: exit 0 when the
 *       overworld chunk is absent, or present and fully generated, as the test reader sees it.
 *   <li>{@code startup-pruned <source> <reference> <world>}: exit 0 when the overworld chunks that
 *       the prune of {@code reference}, a copy of {@code source}, removed are gone from {@code world}
 *       too, a copy of {@code source} pruned at startup and then opened by the game, and that the
 *       chunks it kept are there and readable, unchanged unless the game saved them again. A
 *       removed chunk the game saved again after it loaded or generated it proves nothing either
 *       way and is only counted; one still holding the save time it had in {@code source} was
 *       never pruned.
 * </ul>
 */
public final class FixturePruneTool {
    private FixturePruneTool() {}

    public static void main(String[] args) throws Exception {
        String command = args.length == 0 ? "" : args[0];
        int needed =
                command.equals("absent") || command.equals("generated") || command.equals("startup-pruned") ? 4 : 2;
        if (args.length < needed) {
            System.err.println(
                    "usage: prune <world> | prune-interrupted <world> | interrupt <world> | absent <world> <x> <z>"
                            + " | generated <world> <x> <z> | startup-pruned <source> <reference> <world>");
            System.exit(2);
        }
        Path world = Path.of(args[1]);
        switch (command) {
            case "prune" -> System.exit(prune(world, false));
            case "prune-interrupted" -> System.exit(prune(world, true));
            case "interrupt" -> System.exit(interrupt(world));
            case "absent" -> System.exit(find(world, args) == null ? 0 : 1);
            case "startup-pruned" -> System.exit(startupPruned(world, Path.of(args[2]), Path.of(args[3])));
            case "generated" -> {
                Chunk chunk = find(world, args);
                boolean ok = chunk != null
                        && chunk.readable()
                        && "minecraft:full".equals(chunk.nbt().get("Status"));
                System.out.println(
                        chunk == null
                                ? "missing"
                                : "status " + chunk.nbt().get("Status") + ", InhabitedTime " + chunk.inhabitedTime());
                System.exit(ok ? 0 : 1);
            }
            default -> {
                System.err.println("unknown command " + args[0]);
                System.exit(2);
            }
        }
    }

    private static int prune(Path world, boolean interrupted) throws Exception {
        List<Chunk> before = ReferenceWorld.read(world).chunks("region", true);
        if (interrupted && interrupt(world) != 0) {
            return 1;
        }
        Engine.RunResult result = Engine.run(RunSettings.of(world, Config.defaults(), RunMode.PRUNE, RunContext.E3));
        System.out.println((result.resumed() ? "resumed: " : "") + result.summary());
        Set<Long> remaining = new HashSet<>();
        for (Chunk c : ReferenceWorld.read(world).chunks("region", true)) {
            remaining.add(c.key());
        }
        Set<Long> existed = new HashSet<>();
        before.forEach(c -> existed.add(c.key()));
        for (Chunk c : before) {
            if (remaining.contains(c.key())) {
                continue;
            }
            boolean surrounded = true;
            for (int dx = -1; dx <= 1 && surrounded; dx++) {
                for (int dz = -1; dz <= 1 && surrounded; dz++) {
                    long key = (long) (c.x() + dx) << 32 | ((c.z() + dz) & 0xFFFFFFFFL);
                    surrounded = existed.contains(key) && !remaining.contains(key);
                }
            }
            if (surrounded) {
                System.out.println("target " + c.x() + " " + c.z());
                return 0;
            }
        }
        System.err.println("no pruned chunk with pruned neighbours");
        return 1;
    }

    /** Leaves a prune killed after its first region: exit 0 only when it paused there and left a journal. */
    static int interrupt(Path world) throws Exception {
        if (!killAfterFirstRegion(world)) {
            System.err.println("the prune process ended before it paused after its first region");
            return 1;
        }
        if (!Files.exists(world.resolve("chunkpruner/journal.json"))) {
            System.err.println("the killed run left no journal");
            return 1;
        }
        return 0;
    }

    private static boolean killAfterFirstRegion(Path world) throws Exception {
        Path javaExe = Path.of(System.getProperty("java.home"), "bin", "java");
        Process child = new ProcessBuilder(
                        javaExe.toString(),
                        "-cp",
                        System.getProperty("java.class.path"),
                        PruneChild.class.getName(),
                        world.toString(),
                        RunListener.REGION_DONE,
                        "1")
                .redirectErrorStream(true)
                .start();
        boolean paused = false;
        try (BufferedReader out =
                new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while (!paused && (line = out.readLine()) != null) {
                paused = line.equals("paused");
                if (!paused) {
                    System.out.println("  child: " + line);
                }
            }
        } finally {
            child.destroyForcibly();
            child.waitFor();
        }
        if (paused) {
            System.out.println("killed the prune process after its first region");
        }
        return paused;
    }

    /** The check of {@code startup-pruned}; see the class comment. */
    static int startupPruned(Path source, Path reference, Path world) throws Exception {
        List<Chunk> sourceChunks = ReferenceWorld.read(source).chunks("region", true);
        int sourceSaved = 0;
        for (Chunk c : sourceChunks) {
            sourceSaved = Math.max(sourceSaved, c.timestamp());
        }
        Map<Long, Chunk> kept = new HashMap<>();
        for (Chunk c : ReferenceWorld.read(reference).chunks("region", true)) {
            kept.put(c.key(), c);
        }
        Map<Long, Chunk> opened = new HashMap<>();
        for (Chunk c : ReferenceWorld.read(world).chunks("region", true)) {
            opened.put(c.key(), c);
        }
        int pruned = 0;
        int absent = 0;
        int savedAgain = 0;
        for (Chunk c : sourceChunks) {
            Chunk now = opened.get(c.key());
            Chunk keptChunk = kept.get(c.key());
            String where = "chunk " + c.x() + " " + c.z();
            if (keptChunk != null) {
                if (now == null || !now.readable()) {
                    System.err.println(where + " was kept by the reference but is missing or unreadable after startup");
                    return 1;
                }
                if (now.timestamp() <= sourceSaved && !Arrays.equals(now.sectors(), keptChunk.sectors())) {
                    System.err.println(where + " was kept by the reference but changed without being saved again");
                    return 1;
                }
                continue;
            }
            pruned++;
            if (now == null) {
                absent++;
            } else if (now.timestamp() > sourceSaved) {
                savedAgain++;
            } else {
                System.err.println(where + " was pruned by the reference but not at startup");
                return 1;
            }
        }
        System.out.println(absent + " of " + pruned + " chunks pruned by the reference are absent, " + savedAgain
                + " saved again by the game; the " + kept.size() + " kept chunks are there");
        if (absent == 0) {
            System.err.println("no chunk pruned by the reference is absent, so nothing shows a prune at startup");
            return 1;
        }
        return 0;
    }

    private static Chunk find(Path world, String[] args) throws Exception {
        int x = Integer.parseInt(args[2]);
        int z = Integer.parseInt(args[3]);
        for (Chunk c : ReferenceWorld.read(world).chunks("region", true)) {
            if (c.x() == x && c.z() == z) {
                return c;
            }
        }
        return null;
    }
}
