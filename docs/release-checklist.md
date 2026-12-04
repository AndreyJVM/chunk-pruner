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
- The `release-check` job runs beside the builds, and the release and store jobs wait for it. It fails before anything is published when the tagged commit is not on `main`, when the tag does not match `mod_version`, when `.github/release-notes/v<version>.md` or the `CHANGELOG.md` section of the version is missing, when a store variable or secret is not set, when Modrinth refuses `MODRINTH_TOKEN` or does not show `MODRINTH_ID` to it, or when CurseForge refuses `CURSEFORGE_TOKEN`. It does not check `CURSEFORGE_ID` or the scopes of the Modrinth token.
- The `release` job creates the GitHub release, marked as a pre-release, with every JAR (`release/**/*.jar`) and the release notes as its text.
- The `publish-curseforge` and `publish-modrinth` jobs publish one file per band and loader, each to its store, with mc-publish v3.3.2 (`Kir-Antipov/mc-publish`, pinned by commit SHA), release type beta. `publish-modrinth` skips a file whose version is already on Modrinth. The version string is `<version>+<compile target>-<loader>`, for example `0.1.0+1.21.1-neoforge`. Each file is listed for the band's `declaredRange` in `versions/version-matrix.json`, the patches that passed the smoke test; a range of more than one patch fails the `bands` job until its jq in `ci.yml` lists the patches.
- The `finalize-modrinth-metadata` job sets each new Modrinth version's environment (`server_only_client_optional`: required on the server, optional on the client) through the Modrinth v3 API, because mc-publish takes it from each JAR's metadata or leaves it unset, and fails when Modrinth does not have one version per band and loader. It also runs after a failed `publish-modrinth` cell, so the versions already published get their environment.
- If a job fails, nothing is deleted or uploaded again by hand. Rerun a failed job only when the log shows a cause outside the code (network, store outage). Before rerunning a failed `publish-curseforge` cell, check on CurseForge that its file is not there: mc-publish uploads again on a rerun without checking. Once a store has received a file from the run, rerun each failed cell on its own with "Re-run job", which also reruns the jobs that need it, and never use "Re-run failed jobs" or "Re-run all jobs". Rerun a failed `release` job only when it attached no JAR to the release; otherwise stop and look. A failed `publish-modrinth` cell can be rerun even if it uploaded its file, because it looks for its version on Modrinth first and skips it; `finalize-modrinth-metadata` then runs again. Otherwise, stop and look at the store before doing anything.

## Store setup (once)

- Create the Modrinth and CurseForge projects.
- Store their ids in the repository variables `MODRINTH_ID` and `CURSEFORGE_ID`.
- Create the `release` environment, limited to tags matching `v*` (Settings > Environments, deployment branches and tags: selected, tag rule `v*`).
- Set the secrets `MODRINTH_TOKEN` and `CURSEFORGE_TOKEN` in that environment with `gh secret set <name> --env release`. Never commit them. The Modrinth token needs the scopes Read user data, Read projects, Create versions, Read versions and Write versions. The CurseForge upload token comes from `legacy.curseforge.com/account/api-tokens`.
- Modrinth categories must describe the mod accurately. A mod that changes world or player state is not an optimization mod.

## Notes

- CurseForge rejects a file it has already received, even after deletion. A new upload always needs a new version.
- Each loader gets its own file. CurseForge rejects multi-loader bundles.
