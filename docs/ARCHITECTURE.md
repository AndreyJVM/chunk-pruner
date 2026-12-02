# Architecture

This document describes what the code does and where it hooks into the game. The folder layout follows ADR-001 in [DECISIONS.md](DECISIONS.md), which also records how the bands include the core.

## Overview

```text
core/        Pure Java, no Minecraft imports, JUnit tests:
               anvil/   region header, chunk reader, compression codecs
               nbt/     read-only streaming NBT reader that picks fields or whole subtrees
               world/   level.dat and player files, folder layout, session lock, forced chunks
               rules/   keep rules K1 to K8, structure graph, player entities
               engine/  preflight, scan, decide, backup, journal, rewrite, resume, retention,
                        the run on its own thread and the flow of the singleplayer screen
               report/  JSON and text reports
               config/  JSON reader and writer, config file (no library, ADR-CP-005)
               cli/     command-line entrypoint (E3)
versions/    One standalone project per band and loader: startup hook (E1), commands,
             world and dimension paths, and the optional client screen (E2).
testmod/     Test tools that never ship: the headless join client (join-bot/), the driver of the
             singleplayer screen in the real client (screen-driver/).
scripts/     Build of every band, production-JAR smoke test, release artifact checks,
             fixture worlds on vanilla servers, the played world and singleplayer screen checks
             with the real client.
```

The engine is plain Java, so it behaves the same on every band, can be tested against fixture worlds, and runs from the command line. Only the startup hook, the commands and the singleplayer screen touch Minecraft or loader APIs.

## Anvil format (in the core)

Checked on 2026-11-16 in the decompiled sources of 1.20.1, 1.21.1 and 26.3 (`RegionFile`, `RegionFileVersion`), and on the files the vanilla servers of those versions wrote for the fixture worlds:

- A region file starts with 1024 location entries (a 3-byte sector offset and a 1-byte sector count) and 1024 timestamps, followed by 4 KiB sectors. The game writes empty (0-byte) files too, mostly in `entities/` and `poi/`; they hold no chunk. The game ignores an entry whose offset points into the header, whose count is 0, or whose first sector starts past the end of the file.
- A chunk payload is a 4-byte big-endian length (the data plus the type byte), a 1-byte compression type, then the data. The root of the data is a named compound (type 10, empty name), as written by `NbtIo.writeUnnamedTag`.
- Bit `0x80` in the type byte means the data is in `c.<chunkX>.<chunkZ>.mcc` next to the region file, with the compression id in the low 7 bits. The game does this when a chunk needs 256 sectors (1 MiB) or more; the entry then has one sector with a 5-byte stub (length 1, type id plus `0x80`). The `.mcc` file holds the compressed data without the 5-byte header. That file is pruned with the chunk. If it is missing, the chunk is kept under K7.
- The writer rebuilds a region by copying the raw sectors of kept chunks byte for byte, one chunk after the other in the order of their location entries, and only rebuilds the location table (timestamps are kept). It closes the old file before it moves the new one over it or deletes it. Kept chunks are never decompressed or recompressed. A region whose file, or whose `entities/` or `poi/` counterpart, has an entry outside the file or a truncated header is not rewritten: its chunks are kept under K7.
- LZ4 uses `net.jpountz.lz4.LZ4BlockInputStream`, found by reflection: Minecraft bundles lz4-java from 1.20.5 (`org.lz4:lz4-java` 1.8.0 on 1.21.1, `at.yawk.lz4:lz4-java` 1.10.1 on 26.3, same package). The command line tool finds it only when it is on the class path. Without it, LZ4 chunks count as unreadable and are kept.

Compression ids, from `RegionFileVersion`:

| Id | Meaning | 1.20.1 | 1.21.1 | 26.3 |
|---|---|---|---|---|
| 1 | gzip | yes | yes | yes |
| 2 | zlib (default, `deflate`) | yes | yes | yes |
| 3 | none | yes | yes | yes |
| 4 | LZ4 (`region-file-compression=lz4`) | no | yes | yes |
| 127 | custom, followed by a namespaced id string; the game itself cannot read it | no | yes | yes |

Any other id is unknown to the game and to the engine (K7).

Chunk keys read by the engine, the same on the three versions (`ChunkSerializer` on 1.20.1 and 1.21.1, `SerializableChunkData` on 26.3): `xPos` and `zPos` (int, checked against the entry's position), `InhabitedTime` (long), `Status` (string such as `minecraft:full`), and the `structures` compound (K4, below). Section palettes are compounds with `Name` on 1.20.1 and 1.21.1 and plain strings on 26.3 (the engine does not read them; the test reader does).

An `entities/` entry (`EntityStorage`, same keys on the three versions) holds `Position` (int array of two, checked against the entry's position), `Entities` (a list of entity compounds, each with its `Passengers` inside it) and `DataVersion`.

## World data per version

Checked on 2026-11-16 in the decompiled sources (`DimensionType.getStorageFolder`, `LevelResource`, `PrimaryLevelData`, `ServerPlayer`, the 26.3 file fixes) and in the fixture worlds:

| | 1.20.1 and 1.21.1 | 26.3 |
|---|---|---|
| Dimension folders | overworld at the world root, `DIM-1`, `DIM1`, others in `dimensions/<namespace>/<path>/` | every dimension in `dimensions/<namespace>/<path>/` |
| Storages in a dimension folder | `region/`, `entities/`, `poi/` | same |
| Player files | `playerdata/<uuid>.dat` (gzip) | `players/data/<uuid>.dat` (gzip) |
| World spawn in `level.dat` | `Data.SpawnX`, `SpawnY`, `SpawnZ` (overworld) | `Data.spawn` with `dimension` and `pos` (int array of 3) |
| Host player | `Data.Player` in `level.dat` (singleplayer) | moved to `players/data/`, `level.dat` keeps `singleplayer_uuid` |
| Player last position | `Pos` (3 doubles; the vehicle's x and z when riding) and `Dimension` | same |
| Player respawn | `SpawnX`, `SpawnY`, `SpawnZ`, `SpawnDimension` (overworld when absent), `SpawnForced` | `respawn` with `dimension`, `pos` (int array), `yaw`, `pitch`, `forced` |
| Data version written | 3465 (1.20.1), 3955 (1.21.1) | 5023 |

The 26.3 layout comes with data version 4772 (a 26.1 snapshot): `DimensionStorageFileFix` and `PlayerStorageFileFix` move the folders before the game loads an older world, and `LevelDatToSavedDataFileFix` moves the host player out of `level.dat`. The engine picks the layout from `Data.DataVersion` in `level.dat`: 4772 or later uses the 26.3 column. It reads both kinds of spawn and respawn keys, whichever the file has.

`session.lock` is taken by `DirectoryLock`: the game writes a snowman character to the file and holds an exclusive `FileChannel.tryLock()` on it while the world is open, on the three versions.

## Keep rule data per version (K3, K4, K5)

Checked on 2026-11-16 in the decompiled sources of 1.20.1, 1.21.1 and 26.3 (Mojang names, Vineflower through Loom), in the Forge 47.4.28, NeoForge 21.1.266 and NeoForge 26.3.0.102 JARs (bytecode), and in the files the vanilla servers wrote for the keep fixture worlds (`/forceload`, entities summoned over RCON).

Forced chunks (K3), one file per dimension folder, gzip NBT with the saved data in `data` and a `DataVersion` next to it:

| | 1.20.1 and 1.21.1 | 26.3 |
|---|---|---|
| File | `data/chunks.dat` (`ForcedChunksSavedData`) | `data/minecraft/chunk_tickets.dat` (`TicketStorage`; `DimensionStorageFileFix` moves `chunks.dat` there) |
| Vanilla content | `Forced`: long array of packed chunk positions | `tickets`: list of `{chunk_pos: [x, z], type, level, ticks_left}`; only ticket types with the persist flag are saved (`minecraft:forced` from `/forceload`, `minecraft:portal`) |
| Loader content | Forge `ForgeForced` and Forge and NeoForge `ModForced`: lists of owners (`Mod` or `Controller`), each with a list of entries holding a `Chunk` long | NeoForge `neo_ticket_data` (`ForcedChunkManager.OwnedChunks`, written only when a mod forces chunks): a list of `{controller, block_chunks: [{position, tickets}], entity_chunks: [{uuid, tickets}]}`, where `tickets` is `{normal, natural_spawning}`, two long arrays of packed chunk positions |

Packed positions follow `ChunkPos.pack`: x in the low 32 bits, z in the high ones. The engine keeps every chunk of `Forced`, of a `Chunk` long under `ForgeForced` or `ModForced`, of every saved ticket, whatever its type, and of the `normal` and `natural_spawning` lists of `neo_ticket_data`. The NeoForge 26.3 layout comes from its sources (`neoforge-26.3.0.102-sources.jar`) and is tested on the real 26.3 file with such an entry added, not on a file NeoForge wrote. When the file cannot be read, holds any other key in `data`, or a `neo_ticket_data` of another shape, every chunk of the dimension counts as forced and the report warns (`forced-chunks-unknown`).

Structures (K4), in the chunk's `structures` compound, the same on the three versions:

- `starts`: one compound per structure id that starts in the chunk, with `id`, `ChunkX`, `ChunkZ`, `references` and `Children` (the pieces and their `BB`). The game writes only valid starts (`ChunkGenerator.tryGenerateStructure`); a start with `id` `INVALID` is a placeholder and does not count.
- `References`: one long array per structure id, the packed positions of the chunks that hold its start. The game drops a reference more than 8 chunks away when it loads the chunk; the engine keeps them all.

The structure graph stores, per dimension, the start ids of each chunk and its references as packed longs. Between the two passes it is resolved against the chunks the other rules keep: a start chunk referenced for its own structure by another kept chunk is kept (K4), and its own references count in turn. A start within 8 chunks of a chunk whose `region/` entry or file cannot be read is kept too, since that chunk's references are unknown.

Entities (K5):

| Key | 1.20.1 | 1.21.1 | 26.3 |
|---|---|---|---|
| Custom name | `CustomName`, a JSON string | `CustomName`, a JSON string | `CustomName`, a text component (a plain string for plain text) |
| Owner (`TamableAnimal`, `AbstractHorse`) | `Owner`, UUID as int array of four | same | same (`EntityReference`) |
| Leash | `Leash`: `{UUID}` or `{X, Y, Z}` (`Mob`) | `leash`: `{UUID}` or an int array of three (`Leashable`) | same as 1.21.1 |
| Persistence | `PersistenceRequired` (byte, always written by `Mob`) | same | same |
| Other marks | `Trusted` (fox), `Brain.memories."minecraft:liked_player"` (allay), `FromBucket` (fish, axolotl), `PlayerCreated` (iron golem) | same | same |
| Boat ids | `boat`, `chest_boat` | same | one per wood (`oak_boat`, `oak_chest_boat`, ...), `bamboo_raft`, `bamboo_chest_raft` |

`Owner` also exists on projectiles, items, area effect clouds and evoker fangs, where it is not a tamer; only an `Owner` next to `Health` (written by every `LivingEntity`) counts. World generation also places entities that K5 keeps (SPEC section 2, ADR-CP-009), from the structure code (`SwampHutPiece`, `OceanMonumentPieces`, `OceanRuinPieces`, `WoodlandMansionPieces`, the elytra item frame of `EndCityPieces`, `MineshaftPieces`, `EndSpikeFeature`/`SpikeFeature`) and from the entities of the structure templates in the server JAR (`data/minecraft/structures/` on 1.20.1, `structure/` from 1.21): the same entities on 1.20.1 and 1.21.1, plus cushions in abandoned camps and the zombie nautilus ridden by ocean ruin drowned on 26.3. The shulkers of end cities are not persistent and keep no chunk. Their chunks are kept like the others. The only leash vanilla adds without a player is the wandering trader's to its llamas (`WanderingTraderSpawner`), which K5 leaves out.

## NBT reader

A streaming, read-only parser that extracts only the requested paths (`InhabitedTime`, `Status`, `xPos`, `zPos`, the spawn and player keys above, the `structures` compound, the `Entities` list, the saved data of the forced chunks) and skips every other payload without building a tree. A requested compound or list is kept whole, as maps, lists and arrays; any list or array in it longer than 65,536 elements makes the data unreadable, so a rule never works on part of it. It reads each chunk to its end, so a checksum or format error anywhere in the data makes the chunk unreadable. It refuses nesting deeper than 512, negative lengths, unknown tag types and data that ends early. A malformed chunk is kept under K7, and the parser never throws past the engine.

## Keep rules and run flow

A dimension is scanned in two passes. The first reads every chunk of `region/` (K1, K7 and the structure graph) and, when K5 is on, every entry of `entities/`, and reads the forced chunks (K3). Between the passes the structure graph is resolved (K4). The second pass decides each chunk (K8 needs the whole K1 set) and plans which entries leave `region/`, `entities/` and `poi/`. The plan, the free space check and the report are the same in a dry run and in a prune run.

A prune run then writes, in `<world>/chunkpruner/`:

1. `backups/<run-id>/<namespace>/<path>/<storage>/`: a copy of every file to change and of the `.mcc` files of the chunks that go, each forced to disk and its size compared with the original (unless `backup` is false).
2. `journal-plan.json`: for each affected region and storage file, the entries to remove (a 1024-bit set in hex), the size and modification time before, the size after, the external files to delete; and the report of the run. Written once.
3. `journal.json`: the state of each region, `pending` or `done`, written again after each region. The plan is kept apart so that this file stays small (about 80 bytes per region).
4. The rewrite of each region, its `region/` file first. Before each file, `Rewrite` tells apart a file as planned (same size and modification time: rewritten), as the plan leaves it (same size after and none of the removed entries: already done) and anything else (changed: the run stops, keeping its journal and backup).
5. The report, then the journal is deleted, the schedule cleared and the backup retention applied. When one of these last two steps fails, the run is done: `CleanupException` carries its result, and its message says the run happened.

When `journal.json` exists, `Engine.run` finishes that run instead of starting one, whatever the mode, and writes the recorded report with a `resumed` warning, unless the interrupted run had already written its report. The end of a run deletes the `.tmp` files a killed process may have left in `chunkpruner/` and `chunkpruner/reports/`. A backup that fails is deleted before the run stops. A complete backup ends with `restore.txt` (which folder of the backup goes back where, since the overworld is at the world root before data version 4772); a process killed while it copies leaves a folder without it, which the next retention deletes without counting it (so does any `*-prune` folder whose `restore.txt` was removed). A run with a journal that stops, because a file changed since the plan, the journal cannot be read or a rewrite failed (a full disk, a file Windows keeps locked), throws `UnfinishedRunException`, whose message says how to leave that state; the next run tries again. The retention never deletes the backup of the run that just finished. The region writer is package-private in `engine/` (ADR-CP-008), so `Engine.run` is the only way to rewrite a region. A `RunListener` hears each step (backup written, journal written, temporary file written, file rewritten, region done); the S5 tests use it to stop a second process at those points, and the startup hook logs the regions rewritten with it.

## Hook points

Checked on 2026-11-26 in the decompiled sources of 1.20.1, 1.21.1 and 26.3 (Mojang names, Loom `genSources`) and on the eight Tier A bands with the production-JAR smoke test:

| Concern | Location | Notes |
|---|---|---|
| E1: run before levels load | A mixin at the head of `MinecraftServer.loadLevel()` (`versions/shared/java/.../mixin/MinecraftServerMixin`), the same method on the three versions and every loader. Dedicated servers call it from `DedicatedServer.initServer`, integrated servers from `IntegratedServer.initServer`, after the world storage is open and before `createLevels` and `prepareLevels`. The smoke test only starts dedicated servers: the integrated server path is read from the sources, not run in game yet | No level exists yet and no chunk was read. The server already holds the world's `session.lock` (its `LevelStorageAccess`), so the engine runs with `takeSessionLock` false (ADR-CP-008). |
| Commands | A mixin at the end of the `Commands` constructor registers `/chunkpruner` on its dispatcher (`CommandsMixin`), as Player Data Rescue does: Fabric has no command event without Fabric API, and Forge and NeoForge fire theirs from the same constructor | Permission level 4: `CommandSourceStack.hasPermission(4)` on 1.20.1 and 1.21.1, `Commands.LEVEL_OWNERS` on 26.3 (`versions/common-<minecraft>/java/.../mc/Game`). |
| World folder | `MinecraftServer.getWorldPath(LevelResource.ROOT)` in E1 and the commands, `LevelStorageAccess.getLevelPath(LevelResource.ROOT)` in E2 | Dimension folders come from the core's documented layout, as in E3. |
| Config file | `config/chunkpruner.json` in the loader's config folder: `FabricLoader.getConfigDir()`, Forge and NeoForge `FMLPaths.CONFIGDIR` | Written with the defaults when it does not exist. |
| Forced chunks (K3) | Read from the files in the core (Keep rule data per version) | In E1 the levels are not loaded yet, so the file on disk is all there is. |
| Player positions (K2) | The player files and, before 26.1, the host player in `level.dat` (see World data per version) | Read with the core NBT reader (gzip). |
| Edit World button (E2) | A client mixin on `EditWorldScreen` (`versions/common-<minecraft>/java/.../mixin/EditWorldScreenMixin`): on 1.21.1 and 26.3, where the constructor builds a vertical layout that already fills a 240 pixel high window, the button takes the place of the empty spacer above the Save and Cancel row (a `ModifyArg` on the layout's `addChild`); on 1.20.1, whose buttons are placed in `init` every 24 pixels, at the end of `init`, in the free row between Optimize World and Save and Cancel. Either way the screen keeps its height | The mixin is in the `client` list of `chunkpruner.mixins.json`, which no loader applies on a dedicated server, and the screen classes (`.../client/PrunerScreen`) are only reached from it, so a dedicated server never loads a client class. The texts are translation keys with the English of `assets/chunkpruner/lang/en_us.json` as their fallback (`.../client/Texts`): Fabric without Fabric API loads no mod resources, so the game never reads that file there. Messages from the engine (errors, a resumed run's recorded summary) are shown as they are, in English (SPEC section 8). What the screen offers and says (Prune only after a dry run finished there, a failed world backup stopping the prune, a run that finishes an interrupted prune) is decided in the core by `ScreenFlow`, shared by the three versions. The run happens on a daemon thread of its own (`BackgroundRun` in the core, started by `SingleplayerRun`), so the screen keeps drawing and reads the run's state every tick: the run ends done or failed whatever it throws, and a run whose last step failed (the schedule or the retention) is done, with that problem shown after its result. During a prune the screen draws a progress bar from the number of regions the engine announces (`RunListener.regionsToRewrite`). |

Code shared by the bands sits in `versions/shared/java` (every band) and `versions/common-<minecraft>/java` (every loader of one Minecraft version); each band compiles both with the core. The mixins are listed in `chunkpruner.mixins.json` of each band (Fabric `mixins` in `fabric.mod.json`, Forge `MixinConfigs` in the manifest, NeoForge `[[mixins]]`). Forge 1.20.1 runs with SRG names and gets a refmap from the mixin annotation processor; the Forge 1.21.1 JAR is not reobfuscated, since Forge 52 runs with the Mojang names.

At startup (E1) the order is: an unfinished run when `chunkpruner/journal.json` exists, otherwise the schedule in `chunkpruner/schedule.json`, otherwise auto-prune when it is on and `autoPrune.intervalDays` have passed since `chunkpruner/auto-prune.json`. A world without `level.dat` has nothing due. A new singleplayer world already has one when its integrated server starts (the client saves it first, read in the 1.20.1 and 26.3 sources), so with auto-prune on, its first load runs auto-prune on a world with no chunk yet. One run per startup. `StartupRun.atStartup` decides and runs it in the core, and `StartupHook` only logs the outcome, so the core tests cover every case on fixture worlds:

- The journal is looked at before the config: with an unfinished run and a config file that is not valid or cannot be read or written, the startup stops, since the world would load with old and new region files mixed.
- A run that fails before it wrote its journal, or a config file that is not valid without a journal, is logged and the server starts; nothing was changed.
- A run that leaves its journal stops the startup with the engine's message.
- A done run logs its report. A prune, resumed or not, clears the schedule (the engine does it) and, when auto-prune is on, counts as its last run, so neither runs it a second time. Clearing the schedule and the retention are both tried even when the other fails. When clearing the schedule, the retention or the auto-prune record then fails, the log says the run happened and what runs again at the next startup.

## Concurrency and safety

- The scan reads region files in parallel: each region file and its `entities/` counterpart are read on one of `scanThreads` threads (`RunSettings`, by default every hardware thread up to 8; `ParallelReads`), with no state shared between the reads. What each read found is added to the dimension on the calling thread in the order of the files, so the decisions, the plan, the warnings and the report are the same as with one thread (`ParallelScanFixtureTest` compares 1, 2 and 4 threads on every committed fixture world, the LZ4 one included, and on the generated worlds in the `Fixture worlds` CI job, also with an unreadable region file and damaged chunks). At most twice the thread count of read results wait at a time. A region file whose reading fails partway (its channel cannot be opened or closed; a chunk that cannot be decoded is only kept, K7) still adds the played chunks and structures it read, as with one thread.
- Everything after the scan runs on the calling thread, one file after the other: the free space check, the backup, the journal, the rewrite, the report and the retention. No write ever happens on a scan thread.
- In E2 the Edit World screen's `LevelStorageAccess` already holds the world's `session.lock` (the game takes it when it opens the world folder for that screen, through `DirectoryLock`) and keeps it until the player leaves the screen, so the engine runs with `takeSessionLock` false, as in E1; the game cannot open the world while the Chunk Pruner screen is shown. The run happens on its own thread (`SingleplayerRun`), so the screen keeps drawing.
- In E3 the engine takes the world's `session.lock` the way the game does (an exclusive `tryLock` on the file) and holds it for the whole run, so the game cannot open the world meanwhile. When another process holds it, the run is refused. Taking the lock does not change the file. A dry run does not create a missing `session.lock`; a run that rewrites files (a prune, or any run that finishes a journal) creates it as `DirectoryLock` does (the snowman character, then the lock), since the game would otherwise open the world and write region files the engine is replacing. On Linux and macOS this is an advisory `fcntl` lock, which the game and the tool both honour; this is what the S7 test checks with a second process. On Windows, Java locks with `LockFileEx`, which is mandatory: while the game holds the lock, the tool can open the file but its `tryLock` fails, and reading the locked bytes fails too. The engine never reads the file, so it refuses in the same way. That Windows behaviour was checked by hand on 2026-11-26, with the S7 test and with a vanilla dedicated server holding the world ([TESTING.md](TESTING.md#checks-on-windows)); no Windows runner runs the core tests in CI.
- All writes are atomic: `.tmp`, `force`, move with `ATOMIC_MOVE`, then a best-effort force of the folder (Linux and macOS; Windows cannot open a folder this way). The backup is finished and checked (sizes compared) before any rewrite.
- The journal is written before the first rewrite and updated after each region. A process killed at any point leaves each file old or new; the S5 tests kill a second process with `destroyForcibly` at seven chosen steps and after four delays, on the three versions.
- In E1, server startup waits until the run is done, with the regions rewritten so far logged at most every 10 seconds. The scan, and so a dry run, logs nothing until it ends.

## Side and metadata

The server part holds the startup hook and the commands, and the client part holds the optional E2 screen. Each loader's metadata declares the mod as not required on clients that join a server. The key names differ per loader and per band and are checked there.

## Performance and measurements

- The scan reads only headers and the needed fields, but decodes each payload to its end (a checksum or format error anywhere makes the chunk unreadable, K7). Memory stays bounded: at most twice `scanThreads` region files read or waiting to be added at once, a few decision bits per chunk, and the structure graph as packed longs.
- Scan speed, measured on 2026-11-16 with `fr.palawi.chunkpruner.core.fixture.ScanBenchmark` (test sources; to run it again today: `java -cp "$(cat core/build/fixture-classpath.txt)" fr.palawi.chunkpruner.core.fixture.ScanBenchmark 10 1 <world>...`, the second argument, the scan thread counts, having been added later): dry runs with the default config, after one warm-up run, so the files are in the page cache and the numbers measure the engine, not the disk. Linux container, Intel Xeon at 2.10 GHz, OpenJDK 21.0.12, one thread.

| World | Region files | Chunks | Mean dry run | Region files per second | Chunks per second |
|---|---|---|---|---|---|
| normal terrain 1.20.1 | 8 | 3,719 | 497 to 771 ms | 10 to 16 | 4,800 to 7,500 |
| normal terrain 1.21.1 | 8 | 3,230 | 371 to 378 ms | 21 | 8,500 |
| normal terrain 26.3 | 8 | 3,548 | 414 to 417 ms | 19 | 8,500 |
| superflat 1.20.1 (committed) | 8 | 3,912 | 157 ms | 51 | 25,000 |
| superflat 26.3 (committed) | 8 | 3,691 | 135 ms | 59 | 27,300 |

  The region files of these worlds are not full (400 to 500 chunks each). On normal terrain the time splits about evenly between zlib inflation and the NBT walk (about 200 ms each for the 57 MB the 1.21.1 world decompresses to); the structures and the entities add under 10 percent. A full region of normal terrain, 1,024 chunks, takes about 0.12 s on one thread, so about 8 full regions per second.
- Parallel scan, measured on 2026-11-27 with `ScanBenchmark` and the thread counts 1, 2, 4 and 8 (`java -Djava.io.tmpdir=build/benchmark/tmp -cp "$(cat core/build/fixture-classpath.txt)" fr.palawi.chunkpruner.core.fixture.ScanBenchmark 3 1,2,4,8 <world>`; the benchmark first copies the world, 3.6 GB here, into `java.io.tmpdir`, so that folder must be on a disk with room for it, not on a small RAM disk) on a large normal-terrain world made by the game with `scripts/make-benchmark-world.ps1 -Minecraft 1.21.1 -Side 20` (vanilla 1.21.1 dedicated server, seed 20261126, no player; the 20 by 20 square of regions around region (0, 0) force-loaded until every chunk is full, 4 regions at a time). The world has 484 region files: the 400 full regions of the square (each region file holds its 1,024 chunks, and all 409,600 of them have the status `minecraft:full`), and 84 partial ones at its edge, 443,556 chunks in all, 3.6 GB on disk. This world was made by an earlier version of the script, over interrupted runs that each resumed from the region headers; the status of every chunk of the square was then read back, as above. Laptop with an Intel Core i7-13650HX (20 threads) and 30 GB of RAM, Arch Linux, OpenJDK 21.0.13.1, nothing else running; the world fits in the page cache, so the numbers measure the engine, not the disk. Means of three dry runs after one warm-up run:

| Scan threads | Mean dry run | Region files per second | Chunks per second | Speed-up |
|---|---|---|---|---|
| 1 | 54.5 s | 8.9 | 8,100 | 1.0 |
| 2 | 27.8 s | 17.4 | 16,000 | 2.0 |
| 4 | 14.9 s | 32.5 | 29,800 | 3.7 |
| 8 (the default on this machine) | 9.8 s | 49.4 | 45,300 | 5.6 |

  The region files per second count the 84 partial files too (916 chunks per file on average); in full regions of 1,024 chunks the rates are 8, 15.6, 29.1 and 44.2 per second.

  With K5 off the times are under 3 percent shorter. Scan target, corrected: about 7 to 8 full normal-terrain regions per second per scan thread up to 4 threads, and about 44 per second with the default 8 threads, on a machine with at least 8 hardware threads (`availableProcessors()`; a machine with fewer, or with 8 threads on 4 cores, was not measured). The former target of about 50 regions per second held, on one thread, only for superflat or sparse regions. A server world of 2,000 full regions would take about 45 s at startup on this machine with 8 threads, and about 4 min on one thread (estimates from this table, not measured).
- What K4 and K5 keep, measured by `KeepShareMeasurementTest` with the test reader on the normal-terrain worlds made in CI (the job prints the numbers): the share of the overworld chunks that K1 and K8 alone would prune that each rule keeps. Local runs of 2026-11-26 on a laptop, same script and seed as CI, with K5 keeping what world generation placed (ADR-CP-009):

| World | Prunable by K1 and K8 | Kept by K4 | Kept by K5 |
|---|---|---|---|
| normal terrain 1.20.1 | 3,050 | 3 (0.10 %) | 7 (0.23 %): 6 chest minecarts, 1 item on the ground |
| normal terrain 1.21.1 | 2,828 | 3 (0.11 %) | 3 (0.11 %): 3 chest minecarts |
| normal terrain 26.3 | 2,779 | 4 (0.14 %) | 0 |

  The script and seed are those of M2, but world generation is not deterministic across runs, so these worlds differ slightly from the M2 ones (for example 3,090 prunable chunks on 1.20.1 in M2). With the world generation exception of ADR-CP-007, K5 kept 0 to 0.06 percent of those chunks in M2. Nothing in the prunable chunks of these worlds is a persistent entity of a structure, so the table does not show what structures with persistent entities cost: their chunks with such entities are always kept now, and in the End the ten end spike chunks and the end city chunks with the elytra item frame too. K4 is measured with K5 off, so the start chunks that K4 keeps because K5 keeps a chunk of the same structure are not counted. On the committed 1.20.1 superflat world, K5 keeps one chunk of village cows.
  The test fails when K5 keeps more than 10 percent of those chunks on a world that was not made for K5.
