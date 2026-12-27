# Building, adding support and recovering a release

The Gradle target table owns the build inputs. Each row of `build/target-manifest.json` represents one runtime JAR, with the build Minecraft version, loader, Java level, filename, platform dependencies and an explicit `gameVersions` list. A version predicate in loader metadata controls admission. Only list versions verified with the same packaged JAR.

## Local checks

Use JDK 25 and Python 3.11 or newer. On Unix use `./gradlew` and `python3`. None of these commands publishes files.

```powershell
python -B -m unittest discover -s tests/release -v
.\gradlew.bat releaseChecks --no-parallel
python -B scripts/release.py bundle
```

Inspect `build/release-bundle/` for runtime files, SHA256SUMS, manifest.json and release notes. The manifest includes the checked-out commit, per-file SHA-256 and SHA-512, loader and exact game versions. Run on a clean source commit when preparing a release. The checks reject missing and extra distribution JARs or overlapping (loader, game) claims. Targeted builds replace the contents of the generated distributions directory. Run a full build again before preparing a full bundle.

For a one-file rehearsal, run the following on a commit with the matching Mod version. Select the **compiler** ID of the file. The second runtime of a shared file is not another upload target.

```powershell
.\gradlew.bat writeTargetManifest
python -B scripts/release.py plan --mode supplement --targets fabric-26.4
.\gradlew.bat releaseChecks "-PreleaseTargets=fabric-26.4" --no-parallel
python -B scripts/release.py bundle --mode supplement --targets fabric-26.4
```

## Release workflow

Manual runs start with `dry_run=true`. Keep it enabled for a preview. With a release tag, this checks existing GitHub assets and, when enabled, public Modrinth versions before either publishing job. Conflicting files stop the workflow. Check the differences between the base tag and the chosen source for unrelated changes before supplementing a release. Confirm the exact targets, file digests, changelog and source commit before enabling uploads. The selected workflow ref is resolved to a commit SHA. Never move a published tag. A new release that changes an existing binary needs a fresh Mod version.

| Mode         | Source                                                      | Result                                                                                                                                                                                                                                                                                                                                                               |
| ------------ | ----------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `release`    | The matching `vX.Y.Z` tag                                   | Build the full matrix, verify files, upload via a draft and publish it. Use a versioned changelog section.                                                                                                                                                                                                                                                           |
| `supplement` | Selected ref with the same Mod version                      | Set `tag` to the existing published release. Supply new build IDs separated by commas or a selector like `series-26.4` for that stable series. Append only the selected files, batch-specific manifest and checksums. No existing files are replaced.                                                                                                                |
| `extend`     | Current reviewed target table plus one original GitHub file | Add tested games to `gameVersions` first. Supply the existing tag, one binary ID, and `tested_sha256` of the previously published file. The workflow downloads that file, checks the pin, and appends a compatibility note. With Modrinth enabled, it updates the existing version by ID and verifies the union of supported games. No new JAR is built or uploaded. |
| `retry`      | Existing published GitHub assets                            | Recover original files by digest, optionally filtering by exact IDs. With Modrinth enabled, upload missing versions and skip matching ones. A remote superset of tested games is preserved. Conflicting identities or hashes fail.                                                                                                                                   |

Use a workflow ref whose `mod_version` and first released changelog section match the Mod version you are handling. For an older release, use a compatible maintenance ref. Retry trusts the published manifest. For legacy files without one it lists only the original Minecraft build target. Use extend with a tested SHA-256 to add more versions.

If GitHub upload itself failed, rerun the failed job with its original bundle. Use `retry` once the GitHub release is live. For locked releases, create a separate tag of the form `supplement-02-vX.Y.Z` on the supplemental source and dispatch `supplement` with that tag. It does not become Latest. Do not select a target already shipped under the base release. The previous `mc-26.4-vX.Y.Z` series tag is also recognized.

GitHub is checked before Modrinth. Enable `publish_modrinth` on manual runs to include it. Configure the repository variable `MODRINTH_PROJECT_ID` and secret `MODRINTH_TOKEN` for that project. Explicitly requesting an unconfigured destination fails before upload. The build has read-only repository access. Upload credentials are scoped to the publishing steps. Tag pushes follow the per-repository policy below.

## Project notes

Tags publish to GitHub and, when configured, Modrinth unless `MODRINTH_AUTO_PUBLISH=false`. The format library uses its own release workflow and tags. World Mirror 0.6.1 on Modrinth already lists both 26.4 and 26.4.1 for the 26.4 build. Retain each runtime's separate Bridge artifact and SHA-256 lock. Run the migration tests and exercise export and reload with and without the optional map integration.
