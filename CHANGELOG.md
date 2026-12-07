# Changelog

All notable changes to Chunk Pruner are listed here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and versions follow [Semantic Versioning](https://semver.org/).

## [Unreleased]

## [0.1.0] - 2026-12-07

First release, for Minecraft 1.20.1 (Forge, Fabric), 1.21.1 and 26.3 (Forge, Fabric, NeoForge).

### Added

- Pruning of unused chunks: a chunk is removed from `region/`, `entities/` and `poi/` when no keep rule keeps it, and the game generates it again from the seed when someone goes there.
- Keep rules: `InhabitedTime` above a threshold and the chunks right next to those, the area around the world spawn and the players' last and respawn positions, force-loaded chunks, structure starts referenced by kept chunks, chunks with entities a player cares about or may have placed, protected areas from the config, and chunks that cannot be read.
- Dry runs that only write a report, and a prune at the next server startup that needs a dry run from the last 7 days.
- A backup of every file a prune changes, with a `restore.txt` that says how to undo the run, and backup retention.
- A journal that lets the next run finish an interrupted prune, and a free disk space check before any change.
- `/chunkpruner schedule`, `cancel`, `status` and `report` on servers, optional automatic runs at startup (dry run unless set to prune), the "Prune unvisited chunks" button on the singleplayer Edit World screen, and a command-line tool for closed worlds, which refuses a world whose `session.lock` is held.
- Parallel reading of region files during the scan.
- `config/chunkpruner.json` for the thresholds and radii, the switches of the force-loaded, structure and entity rules, protected areas, dimensions, backups and automatic runs.

### Known limitations

- Only Anvil region files are read. A dimension stored in another format is skipped with a warning and left untouched.
- The command-line tool (`java -jar`) keeps LZ4-compressed chunks, and the report warns about them.
- No NeoForge build for 1.20.1.

[Unreleased]: https://github.com/Palawizard/chunk-pruner/compare/v0.1.0...HEAD
[0.1.0]: https://github.com/Palawizard/chunk-pruner/releases/tag/v0.1.0
