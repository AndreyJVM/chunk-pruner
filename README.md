# Chunk Pruner

### Deletes unused chunks to reduce Minecraft world size, with dry runs and backups

[![Minecraft](https://img.shields.io/badge/Minecraft-1.20.1%20%7C%201.21.1%20%7C%2026.3-62B47A?logo=minecraft&logoColor=white)](docs/SUPPORT.md)
[![Loaders](https://img.shields.io/badge/Loaders-Forge%20%7C%20Fabric%20%7C%20NeoForge-2d6a4f)](docs/SUPPORT.md)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

![Chunk Pruner screen after a dry run: a prune would remove 3,116 unvisited chunks (12.8 MB) and keep 586](https://cdn.modrinth.com/data/vEAhY53v/images/5a87da82f81cdecf58acc27273dda9ccfe48664c.png)

Chunk Pruner is a mod for Forge, NeoForge and Fabric that trims a world by deleting the chunks nobody played in, while the world is not loaded. It runs at server startup, from the singleplayer Edit World screen, or as a command-line tool. Status: beta, first release 0.1.0.

## Why worlds get big

Every chunk records how long players have spent near it, its `InhabitedTime`. Chunks that were only seen from a distance, while flying with a high view distance or during pregeneration, stay at zero and usually make up most of a world's size, and of its backups. The game generates them again from the same seed when someone goes there. Areas pruned after new worldgen mods were added get the new generation.

The usual way is to open the world in MCA Selector, filter on `InhabitedTime` and delete the selection by hand. Chunk Pruner does the same job inside the server with fixed rules. A dry run writes a report before anything changes, and a prune backs up every file it rewrites.

## What it keeps

A chunk is deleted only if no rule keeps it. It is kept when:

- its `InhabitedTime` is above the threshold (0 by default), or it is right next to such a chunk. The game does not always save `InhabitedTime`, so a chunk next to a player can still read zero ([MC-127407](https://bugs.mojang.com/browse/MC-127407));
- it is near the world spawn or a player's last or respawn position;
- it is force-loaded;
- it holds a structure start that another kept chunk references;
- it has an entity a player cares about or may have placed: a named or tamed mob, a persistent mob, an armor stand, an item frame, a minecart, a boat, an item on the ground, and others;
- it is inside a protected area from the config;
- it cannot be read.

The full rules are in [docs/SPEC.md](docs/SPEC.md).

## What it does not do

- It never prunes a running world. On a server the run happens at the next startup, before the world loads.
- It does not regenerate chunks itself, convert a world or pregenerate one.
- It only reads Anvil region files (`.mca`). A dimension stored in another format is skipped with a warning and left untouched.
- It is not a Paper or Spigot plugin, and it does not work on Bedrock worlds.

## Installation

1. Download the file for your Minecraft version and loader from the [releases page](https://github.com/Palawizard/chunk-pruner/releases):

   | Minecraft | Forge | Fabric | NeoForge |
   | --- | --- | --- | --- |
   | 1.20.1 | yes | yes | no |
   | 1.21.1 | yes | yes | yes |
   | 26.3 | yes | yes | yes |

2. Put it in the server's `mods` folder. On a client it is optional: it adds the singleplayer screen, and the commands and startup runs also work in singleplayer.
3. Start the server once to create `config/chunkpruner.json`.

Java 17 for 1.20.1, 21 for 1.21.1 and 25 for 26.3, as Minecraft itself requires. Support for more Minecraft versions is planned in [docs/SUPPORT.md](docs/SUPPORT.md).

## Usage

Always start with a dry run: it only writes a report to `<world>/chunkpruner/reports/`. A prune copies every file it changes to `<world>/chunkpruner/backups/<run>` first. To undo a run, follow the `restore.txt` of its backup. If a run is interrupted, the next one finishes it first.

On a server, schedule a run and restart:

| Command | Purpose |
| --- | --- |
| `/chunkpruner schedule dry-run` | Report what would be removed at the next startup |
| `/chunkpruner schedule prune` | Prune at the next startup (needs a dry run from the last 7 days) |
| `/chunkpruner cancel` | Cancel the pending run |
| `/chunkpruner status` | Show the pending run and the last result |
| `/chunkpruner report [run-id]` | Show a report summary |

Commands require permission level 4. Runs can also happen at startup every `autoPrune.intervalDays` days (off by default, and a dry run unless `autoPrune.mode` is `prune`).

In singleplayer, use the "Prune unvisited chunks" button on the Edit World screen.

From a terminal, with the world closed:

```sh
java -jar chunk-pruner-<minecraft>-<loader>-<version>.jar --world <path-to-world> --dry-run
java -jar chunk-pruner-<minecraft>-<loader>-<version>.jar --world <path-to-world>
```

Use the Java version of the file's Minecraft version (17, 21 or 25). Without `--config <file>` the tool uses the default settings, not the server's `config/chunkpruner.json`: pass `--config <server>/config/chunkpruner.json` to keep your protected areas and other settings.

## Status

Beta. Every file is built and tested on its own, on worlds made by the real game for each supported version, and CI runs each release JAR on a real dedicated server before it ships ([docs/TESTING.md](docs/TESTING.md)). Please report a problem in the [issues](https://github.com/Palawizard/chunk-pruner/issues), with the report of the run.

## Documentation

- [docs/SPEC.md](docs/SPEC.md): keep rules, run flow and acceptance scenarios
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): code layout, region format and hook points
- [docs/SUPPORT.md](docs/SUPPORT.md): supported versions and loaders
- [docs/TESTING.md](docs/TESTING.md): test strategy
- [docs/DECISIONS.md](docs/DECISIONS.md): decision records
- [CONTRIBUTING.md](CONTRIBUTING.md), [CHANGELOG.md](CHANGELOG.md) and [docs/release-checklist.md](docs/release-checklist.md)

## License

Distributed under the [MIT License](LICENSE).
