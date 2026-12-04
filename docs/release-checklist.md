# Release checklist

Releases follow the same flow as Pala's Item Clear: the version lives in the repository, and pushing a `v<version>` tag publishes everything.

## Before the release

1. On `dev`, move the `CHANGELOG.md` entries from `Unreleased` to the new version.
2. Write `.github/release-notes/v<version>.md`.
3. Bump `mod_version` in the root `gradle.properties`. The core and every band read it from there.
4. Run the full checks: build of every band, unit tests, `check-release-artifacts`, and the production-JAR smoke test on every band and loader (`prod-smoke-all`).
5. Open a pull request from `dev` to `main` so CI runs on the exact commit to release. It is never merged through GitHub: the next step closes it.

## Release

6. Fast-forward `main` to `dev` (`git push origin dev:main`), only on the maintainer's explicit request. `main` never gets a merge commit.
7. Tag the same commit `v<version>` and push the tag, only on the maintainer's explicit request.

## What the tag does

- The usual CI jobs run on the tagged commit, production-JAR smoke test included.
- The `release-check` job runs first and fails before anything is published when the tag does not match `mod_version`, when `.github/release-notes/v<version>.md` or the `CHANGELOG.md` section of the version is missing, or when a store variable or secret is not set or not accepted by its store.
- The `release` job creates the GitHub release, marked as a pre-release, with every JAR (`release/**/*.jar`) and the release notes as its text.
- The `publish-mods` job publishes one file per band and loader to Modrinth and CurseForge with `Kir-Antipov/mc-publish@v3`, release type beta. The version string is `<version>+<compile target>-<loader>`, for example `0.1.0+1.21.1-neoforge`. Each file is listed for the band's `declaredRange` in `versions/version-matrix.json`, the patches that passed the smoke test; a range of more than one patch fails the `bands` job until `ci.yml` lists its patches.
- The `finalize-modrinth-metadata` job sets each new Modrinth version's environment (`server_only_client_optional`: required on the server, optional on the client) through the Modrinth v3 API, because mc-publish cannot set it, and fails when Modrinth does not have one version per band and loader.
- If a job fails after a file was published, nothing is deleted or uploaded again by hand: a store refuses a file or a version number it already has. Rerun only the failed jobs when the log shows a cause outside the code.

## Store setup (once)

- Create the Modrinth and CurseForge projects.
- Store their ids in the repository variables `MODRINTH_ID` and `CURSEFORGE_ID`.
- Set the secrets `MODRINTH_TOKEN` and `CURSEFORGE_TOKEN` with `gh secret set`. Never commit them. The Modrinth token needs the scopes Read projects, Create versions, Read versions and Write versions. The CurseForge upload token comes from `legacy.curseforge.com/account/api-tokens`.
- Modrinth categories must describe the mod accurately. A mod that changes world or player state is not an optimization mod.

## Notes

- CurseForge rejects a file it has already received, even after deletion. A new upload always needs a new version.
- Each loader gets its own file. CurseForge rejects multi-loader bundles.
