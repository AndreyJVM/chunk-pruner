# Testing

Chunk Pruner handles world region files. A regression can destroy someone's data, so tests are part of every change.

## Layers

| Layer | Covers | Runs |
|---|---|---|
| Unit tests (JUnit 6) | Pure logic in the shared core | Every pull request |
| Fixture tests | Behaviour against real files produced by the game | Every pull request |
| Production-JAR smoke test | The packaged JAR on a real dedicated server for each band and loader | Every band on every pull request and every push to `dev` or `main` |
| Dev-only test mod | Deliberately triggers the failures the mod handles, so the smoke test can reproduce them | Loaded only by the smoke harness, never published |
| Real client checks | The played world path and the singleplayer screen in the real Minecraft client (`check-played-world.ps1`, `check-singleplayer-screen.ps1`) | By hand on a desktop, never in CI |

The smoke test installs the loader's real dedicated server, drops the packaged JAR (and the dev-only test mod when a scenario needs it), boots the server, runs the scenario and checks the result in the files and logs. Dev runs (`runServer`, `runGameTestServer`) are not used as a release gate: they gave non-reproducible results across loader toolchains on Pala's Item Clear.

## Rules

- Every bug fix comes with a test that fails without the fix.
- Fixtures are real files captured from the game, kept small, each with a short note saying how it was made (Minecraft version, loader, steps).
- Tests use temporary directories and never touch a real user directory.
- Destructive operations are tested in dry-run and in real mode, and the result is compared with the expected state.
- Smoke runs longer than five minutes run in the background.

## Fixture worlds

Fixture worlds are made by `scripts/make-fixture-world.ps1` on the vanilla dedicated server of each version, downloaded from Mojang and checked against the SHA-1 of the version manifest. The headless join client in `testmod/join-bot/` is the only player, and RCON moves it: a short stay at spawn, an explored strip (four stops of 15 s, each followed by a 5 by 5 glass `fill` under the player, as a player's block changes), a flown-over area (seven stops of 1 s), a respawn point set with `/spawnpoint`, and a last stop back in the strip. `view-distance` is 5 and `simulation-distance` 2, so the outer rings of the loaded area are generated but never simulated. Nothing is edited after the game writes it.

There are two layers:

| Layer | Worlds | Where | Checked by |
|---|---|---|---|
| Committed | Superflat 1.20.1, 1.21.1 and 26.3, a small 1.21.1 world saved with `region-file-compression=lz4`, and one keep world per version (`<version>-keep`, made with `-Plan keep`) | `core/src/test/fixtures/worlds/<name>/world`, with a `NOTE.md` per world | the core tests, on every pull request |
| Generated | One normal-terrain world per version, same script with `-LevelType normal` | `build/generated-worlds/`, made in the `Fixture worlds` CI job and never committed | the same S1, S2 and S6 tests, `ParallelScanFixtureTest`, and the server check below |

A committed world is at most 2 MB as a zip archive. On disk they are about 15 MB each, because every chunk takes at least one 4 KiB sector and the start region of a vanilla server alone writes more than 2,000 chunks; git stores them compressed. The generated worlds have chunks over several sectors (up to 4 sectors in the local 1.21.1 run) and points of interest. The game writes a `.mcc` file only for a chunk of 1 MiB or more. None of the worlds made so far has one, and the CI job lists any it finds. A missing `.mcc` file is tested on a damaged copy (S6). `RegionEdgeFixtureTest` moves the data of real chunks to `.mcc` files the way the game stores a large chunk, and checks that they are read, pruned with their file or kept with it; it also covers a region whose entities file is cut and a region file cut inside its last chunk.

The keep worlds (`-Plan keep`) are set up over RCON: the player stands in chunk (8, 14) and places glass in chunk (5, 14), a street of the plains village that starts in chunk (0, 14), so that start stays unvisited (S4); chunk row z=-10 is force-loaded while the player is away, one setup is summoned per chunk (a tamed wolf for S3, a named pig, a leashed sheep, a persistent cow, an armor stand, an item frame, a minecart, a boat, two end crystals, an item, a chest minecart with a loot table, a plain cow), then the row is released except chunk (-9, -10), which stays force-loaded (K3); a datapack written before the first start adds the dimension `examplemod:mining`, which gets chunks from a short forceload (S8). A second row, z=-12, holds a fox that trusts the player, an allay that likes the player, an axolotl released from a bucket, an iron golem built by a player and one that is not, a horse ridden by a named pig and one ridden by a plain pig, a wandering trader with its llama leashed to it and a trader llama leashed to a fence. In the End, a forceload of the main island makes the game place the ten end spike crystals itself, and chunk row z=20 holds a crystal with its base shown, one without, and an item frame with an elytra. They are 1.60 to 1.70 MB zipped.

Each `NOTE.md` gives the server, the properties, the moves and their times, the RCON commands with the answers, and what the game wrote (files, chunks, statuses, `InhabitedTime` in three groups: 0, 1 to 199 ticks, 200 or more), measured with a script independent of the engine.

## Expected values

Expected counts and decisions never come from the engine. `core/src/test/java/.../fixture/ReferenceWorld` is a separate reader: it finds the dimension folders from what is on disk, decodes chunks with the JDK and lz4-java directly, and parses the whole NBT tree. `Expected` applies the rules of SPEC section 2 to what it reads. Reports are read back with Gson (a test dependency), not with the core's JSON code. `ReferenceWorldTest` checks that reader against the counts in the notes and against how the worlds were made (the chunks with placed glass have a high `InhabitedTime`, the player data has three overworld points).

## Scenarios

The acceptance scenarios are listed in [SPEC.md](SPEC.md). Each one maps to at least one automated test. In this version:

| Scenario | Test |
|---|---|
| S1 | `DryRunFixtureTest`: every file of the world keeps its SHA-256 except the two new reports, and the report counts and sizes match `Expected`, with K8 at radius 0, 1 and 3 and with a K6 box. |
| S2 | `PruneFixtureTest` (every committed and generated world, keep worlds included): prune on a copy by calling the engine, with the K2 radius at 0 and K8 off (K2 still keeps the chunk of each point), with K8 alone at radius 1, and with the defaults. The removed chunks are gone from `region`, `entities` and `poi`, every kept chunk has the same sector bytes, sizes match, other files are untouched. `scripts/check-pruned-world.ps1` then opens a pruned copy on the vanilla server of the same version, teleports the join client into a pruned area, checks that a `fill` there answers "Successfully filled" (the area is loaded) and that the client logs its kick with the reason, checks the log for region errors and that the chunk was generated again. |
| S3, S4 | `KeepRulesFixtureTest` on the keep worlds: the test reader sees each setup as it was made, the expected reasons are K5 for the tamed wolf (S3) and the other player entities and marks, K4 for the village start (S4), K3 for the forced chunk, and nothing for the plain cow, the empty chunk, the golem not built by a player, the plain rider and the trader's llama; a prune with the engine keeps exactly those chunks, and with `protectForcedChunks`, `protectStructures` and `protectPlayerEntities` off it removes them. In the End, every chunk with an end crystal (the end spike ones the game placed, and the two summoned) or the elytra frame is kept, and every other chunk goes. On the committed 1.20.1 world, the chunk with the village's persistent cows is kept (K5, ADR-CP-009). K4 and K5 also run through `Expected` on every world in S1 and S2, including the mineshaft minecarts of the generated worlds. `ReviewFixesFixtureTest` covers a start next to an unreadable chunk (K4), the NeoForge and unknown forced chunk data on real files changed in a known way, the session lock a prune creates and holds, and a retention that keeps the backup of the run that finished. |
| S5 | `InterruptedPruneFixtureTest` on the three superflat worlds: a second Java process (`PruneChild`) prunes a copy and is killed with `destroyForcibly` after the backup, after the journal, with a `.tmp` file written and not moved (first and third), after the first rewritten file, after the first and second regions, and after 0, 2, 10 and 40 ms past the journal. Each storage file is then byte for byte the old file or the one an uninterrupted prune makes, which the test first checks against the chunks `Expected` prunes; the next run (a dry run when a journal exists) finishes the run, and the world then matches the uninterrupted prune, with no journal and no `.tmp` file left. `scripts/check-pruned-world.ps1 -Interrupt` kills the prune after its first region, resumes it and opens the world on the vanilla server (CI, committed world of each version). `BackupJournalFixtureTest` checks the backup (every changed file, restoring it gives the world back), `backup` false, a backup that cannot be written (nothing changes), the order backup, journal, first rewrite, the retention, and a resume that stops on a file changed since the plan. |
| S6 | `DamagedRegionFixtureTest`: on a copy of a real region file, one chunk gets an unknown compression id, one gets its data overwritten, one points to a missing `.mcc` file, one gets the custom id 127. They are kept (K7), warned about, and the rest is pruned. `Lz4FixtureTest` covers LZ4 with and without the library. |
| S7 | `SafetyFixtureTest`: a second Java process holds `session.lock` and the command line, with and without `--dry-run`, refuses with exit code 3 and writes nothing; a lock held in the same process is refused too. On Windows the lock is mandatory and the locked bytes cannot be read, so the test compares the world's checksums once the second process has let it go (see Checks on Windows). `scripts/check-played-world.ps1` checks it with the world open in the real client (below). |
| S8 | `KeepRulesFixtureTest`: with the default config every file of `examplemod:mining` keeps its SHA-256 after a prune; with the dimension in `dimensions.include` its files change. |
| S9, S10 | `prod-smoke.ps1`, boot 1 (In-game scenarios below), on the eight Tier A bands; `ServerCommandsTest` checks the command replies, S10 included, on a copy of a committed world. |
| S11 | `SafetyFixtureTest`: free space is injected (`FreeSpace`); one byte under the size of the files to change plus the largest of them, plus 10 percent, stops the prune before any change, a dry run warns, and the exact amount lets it run. |
| S12 | `prod-smoke.ps1`, boot 3, on the six bands of 1.21.1 and 26.3 (1.20.1 has no LZ4 setting); `Lz4FixtureTest` covers the engine with and without the library. |

`SafetyFixtureTest` also prunes through the command line, and `check-release-artifacts.ps1` runs a dry run and a prune with each release JAR on a copy of the committed world of its version. `NbtFieldReaderTest` covers the NBT nesting limit (512 levels read, 513 refused, through skipped and kept compounds and lists). `KeepShareMeasurementTest` writes what K4 and K5 keep to `core/build/measurements/` (ARCHITECTURE, Performance and measurements). `ParallelScanFixtureTest` runs a dry run and a prune with 1, 2 and 4 scan threads on every committed world, the LZ4 one included, and on the generated ones when they are given, and compares the reports and the files; it does it again with a region file whose header is cut short and one with garbage in its middle, after checking that both made something unreadable. `ParallelReadsTest` covers the order of the results, the window of waiting results, an error in one read and the scan threads ending with the reads.

## In-game scenarios (production-JAR smoke test)

`scripts/prod-smoke.ps1` runs the scenarios of `scripts/smoke-scenarios.ps1` on each band's real dedicated server with the release JAR, over five boots of the same world, on every pull request:

| Boot | Checks |
|---|---|
| 1 | S9: the headless join client, a vanilla client without the mod, joins, is teleported 800 blocks away, a `fill` there succeeds, and it logs its kick. `/chunkpruner status` shows nothing scheduled. S10: with a dry run scheduled and no dry-run report, `/chunkpruner schedule prune` is refused with the message asking for a dry run, and the dry run stays scheduled. The mod wrote `config/chunkpruner.json`. The server runs with `function-permission-level=3`. |
| 2 | E1: the scheduled dry run runs at startup, its log lines come before the server is ready, `/chunkpruner report` shows "Would remove", and `/chunkpruner schedule prune` is accepted. Permission level 4: a data pack added after boot 1 has two functions, which the game loads at level 3; the one that runs `say` loads and runs, the one that runs `chunkpruner status` does not load. With RCON (level 4) running the command, this shows the command needs level 4 exactly. |
| 3 | E1: the scheduled prune runs at startup and removes chunks, the schedule is cleared, the backup has its `restore.txt`, the report warns of no unreadable chunk, and the world then loads with no region error. S12: on 1.21.1 and 26.3 the server writes LZ4 regions (`region-file-compression=lz4`; the compression byte of the first chunk in the overworld region files is 4 before the prune), the engine finds the game's LZ4 codec (`lz4Available` in the report) and prunes them. |
| 4 | Auto-prune, turned on in the config, runs a dry run at startup, records it in `chunkpruner/auto-prune.json`, and `/chunkpruner status` shows when it runs next. |
| 5 | An unfinished run that cannot be finished (`chunkpruner/journal.json` with no plan): the server stops before it loads the world, never logs that it is ready, logs the reason, and every file of the world keeps its SHA-256, region files included, except `chunkpruner/`, `session.lock`, `level.dat` and `level.dat_old`, which the check leaves out: the game saves `level.dat` as it stops (seen on the eight bands in a run that compared it). On 1.20.1 and 1.21.1 the stop also logs a `NullPointerException`, since no level exists to save. |

The smoke test only starts dedicated servers. E1 on the integrated server of singleplayer goes through the same `loadLevel` hook (ARCHITECTURE, Hook points), but it has not run in game yet.

On every boot the smoke test also fails when the server log has a warning about `mod:chunkpruner`: Forge builds a resource pack from each mod file and warns when its `pack.mcmeta` is missing or not valid, which the Forge bands logged until they got one.

## Played world with the real client

`scripts/check-played-world.ps1 -Jar <1.21.1 band JAR>` checks the whole path on a world played with the real Minecraft client. It needs a desktop: it starts the real 1.21.1 client with the portablemc launcher 5.0.6 and an offline account (path in `-Launcher` or `CHUNKPRUNER_PORTABLEMC`, game files in `-ClientRoot` or `CHUNKPRUNER_CLIENT_ROOT`, by default `build/real-client/.minecraft`), so it never runs in CI. Install portablemc 5.0.6 by hand from its GitHub releases (one executable) and point `CHUNKPRUNER_PORTABLEMC` at it. Its functions for the real client are in `scripts/real-client.ps1`.

1. Played world. On the vanilla 1.21.1 dedicated server (normal terrain, `view-distance` 6), the real client joins as `Player` and stands 40 s in a glass room that RCON builds on a stone floor, with a chest holding 7 diamonds and 2 golden apples, a cow named Daisy, a pig named Bacon, an armor stand with a diamond helmet and an item frame holding an emerald. The join client joins as `Builder`, stands 400 blocks east and RCON builds a cobblestone tower next to it. The real client then flies over a line of chunks 600 blocks south, one second per stop, and comes back to the room.
2. Dry run and prune of a copy with `java -jar <Jar>`: the dry run changes no region, entities or poi file; the prune removes chunks, keeps the four corners of the room and the tower chunks, and removes chunks at the edges of the flown-over area. A third copy is pruned with K2, K4, K5 and K8 turned off in a `--config` file, so that only the `InhabitedTime` the game wrote can keep the room and the tower: both stay, and the report keeps chunks under K1.
3. The pruned copy opened on the server with the real client: RCON finds the stone floor and the glass at the four corners of the room, the 7 diamonds and 2 golden apples in the chest, Daisy, Bacon, the helmet and the item frame next to the room, and the tower; the real client flies to a pruned chunk of the flown-over area, which the server generates again; the server log has no error (the failed request for Mojang's signing key, which an offline server logs without network, aside) and no region problem.
4. `restore.txt` followed on another pruned copy, line by line: every region, entities and poi file is byte for byte as before the prune.
5. Session lock on Linux (skipped on Windows, where `Get-FileHash` cannot open the region files the open game holds for writing): a copy of the played world is opened in singleplayer in the real client; the command line, with and without `--dry-run`, exits with code 3 and the message that the world is open, creates no `chunkpruner` folder and leaves every region, entities and poi file as it was. Once the game is closed, the dry run exits with code 0.

Run on 2026-11-30 from 09:54 to 09:58 on Arch Linux with Hyprland, with the 1.21.1 Fabric JAR (parallel scan included): all five steps passed. The prune removed 3,881 chunks (20.2 MB) and kept 832 (600 played in, 8 near players or spawn, 6 holding structure starts, 2 with player entities, 216 next to played chunks), 22 of the removed chunks lay at the edges of the flown-over area, and the pruned chunk 2, 46 generated again when the real client flew there. With only K1, the room and the tower stayed and 600 chunks were kept as played in. Following `restore.txt` took 3 copy steps. The session lock and an interrupted prune on Windows are in Checks on Windows below.

## Singleplayer screen with the real client

`scripts/check-singleplayer-screen.ps1 -Jar <1.21.1 Fabric band JAR>` checks E2 in the real 1.21.1 Fabric client, with the same launcher and client folder as the played world check above. The client loads the band JAR and the test mod `testmod/screen-driver`, built by the script with the band's Gradle wrapper and never published (`check-release-artifacts.ps1` refuses its classes). The driver waits for the title screen, opens the Edit World screen of a copy of the committed 1.21.1 world the way the world list does, and presses the buttons the way a click does, on the game thread. It tells the script where it is with files in `build/singleplayer-screen/signals`, and takes screenshots in the client's `screenshots` folder.

1. The Chunk Pruner button of the Edit World screen opens the screen, with its texts in English, and its dry run reports what a prune would remove and changes no region, entities or poi file.
2. With the screen open, the command line refuses the world with exit code 3: the Edit World screen holds its session lock.
3. Prune, then "Skip backup" on the vanilla backup prompt: the screen reports the chunks removed and the backup folder, no journal is left, and the region, entities and poi files are the same as after a command line prune of another copy of the world.

Run on 2026-11-30 at 10:44 on Arch Linux with Hyprland, with the JAR and driver of this branch: all three steps passed. Every passing run that day removed 3,116 chunks (12.8 MB) and kept 586. The first run found the screen showing translation keys: without Fabric API, Fabric loads no mod resources, so the texts now carry the English of `en_us.json` as their fallback (ARCHITECTURE, Hook points).

Not covered: the screens of 1.20.1 and 26.3 and the Forge and NeoForge loaders (read from the sources and built only; on 26.3 the vanilla backup runs in the background behind its own waiting screen, and the Chunk Pruner screen comes back when it ends), the "Back up and continue" choice of the backup prompt and a failed world backup, a world holding an interrupted run, and the progress bar on screen, since the prune of this world ends before the screen updates its text. `BackupJournalFixtureTest` checks the region count the bar is drawn from.

## Checks on Windows

CI runs the core tests on Linux only; on Windows it only parses the scripts with Windows PowerShell 5.1. The following was run by hand on Windows 11 (PowerShell 7.6 and Windows PowerShell 5.1, Temurin 17, 21 and 25) on 2026-11-26:

- `build-all-version-bands.ps1 -SkipSmoke` under Windows PowerShell 5.1: the core (217 tests, 0 failures, S5 and S7 included) and the 8 bands pass, in 13 min 35 s. S7 compares the checksums once the second process releases the lock, because reading `session.lock` while it is held fails on Windows.
- The session lock with the game holding it: a vanilla dedicated server (1.20.1, 1.21.1 and 26.3) runs on a copy of the committed world with `save-off`, and `java -jar` with the production JAR of the same version runs on that world, once to prune and once with `--dry-run`. Both exit with code 3 and the "is open in another program" message, every file of the world has the same SHA-256 before and after (29 to 37 files, read with read and write sharing since the server keeps region files open; `session.lock` compared by size and time), and no `chunkpruner/` folder is created. Once the server stops, the dry run exits with code 0.
- An interrupted prune: `check-pruned-world.ps1 -Interrupt` on the committed 1.21.1 world under PowerShell 7, and on the 1.20.1 and 26.3 worlds under Windows PowerShell 5.1. Each prune process is killed after its first region, the next run finishes it from the journal (its summary had the same counts as the dry runs of the lock check above on the same worlds, compared by hand), and the vanilla server opens the copy without region errors and generates the target chunk again.
- Under Windows PowerShell 5.1: `check-release-artifacts.ps1 -SkipBuild` (8 JARs), `check-powershell-compat.ps1` (it failed when run with `powershell -File` until its default folder was set in the script body), `check-commit-messages.ps1`, `prod-smoke-all.ps1 -SkipBuild` (8 of 8 real dedicated servers, 5 min 17 s) and `make-fixture-world.ps1 -Minecraft 1.21.1` (101 s).

Windows PowerShell 5.1 started from a PowerShell 7 session inherits its `PSModulePath` and then cannot find `Get-FileHash`: start it from a new console, or clear `PSModulePath` first.

## CI time

The `Fixture worlds` job runs once per version, in parallel with the band jobs, on `ubuntu-latest`. Measured on 2026-11-16 (run 43852032461): 7 min 24 s for 1.20.1 (normal-terrain world 2 min 21 s, S1, S2 and S6 on both worlds 3 min 9 s, the two server checks 1 min 39 s), 6 min 44 s for 1.21.1 and 5 min 35 s for 26.3. The band jobs take 1 min 30 s to 4 min 20 s, so a pull request now waits about 7 min 45 s for its checks, about 3 min more than before the job existed.
