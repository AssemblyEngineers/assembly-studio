# Assembly Studio

Assembly Studio is a Java 25 desktop app for Assembly Engine sites. Edit `.ae` design files beside a preview, inspect findings and plans, and review proposed edits from tools or agents.

## Run Studio

From the repository root, launch the bundled demo or open a local site that contains a `site.ae` file.

```sh
./launch --demo-site demo/sites/neotrains-east
./launch --site /path/to/site
```

The Gradle wrapper builds the app and uses a Java 25 toolchain. The read-only demo uses recorded data. The packaged 3D preview currently includes native libraries for macOS on Apple silicon.

For live checks and commands, choose a runnable `ae` executable in **Settings > Engine**, or use `./studio --site /path/to/site` to install the pinned Engine before launching. The installer uses Git, Python 3 and an [Assembly Engine](https://github.com/AssemblyEngineers/assembly-engine) checkout named `assembly-engine` beside this one. Set `AE_ENGINE_CHECKOUT` to select a different checkout. The installed runtime goes under `~/.config/assembly-studio/runtimes/`. Studio also discovers `ae` on `PATH`.

New installations include the Vanilla 1.20.1 physics pack beside the launcher at `packs/vanilla-1.20.1/vanilla-1.20.1.jar`. The installer records SHA-256 hashes for the launcher, libraries and bundled pack and checks them before reusing that installation. Earlier installations use their saved module inventory.

Run `./gradlew :installDist` to build the distribution in `build/install/assembly-studio/`. On macOS, `tools/macos-app/install.sh` installs a launcher in `~/Applications`.

## Work in a site

- Open **Explore** or the command palette to find actions and extension tools. Edit design files beside the preview and use **Findings** to return to the affected source.
- Use **Plans** to review the current design and open history for earlier plans and receipts. Use **Notes** to pin a comment to a cell or discuss it with an agent.
- Studio delegates server access and world changes to `ae`. Review the effective command and confirm before it runs. Studio checks and previews designs through `ae serve`.
- Studio loads an extension's Studio module after you review its identity and fingerprints and give consent. Modules run in the Studio process. Agents run in separate processes with their own permissions.

## Build and verify

```sh
./gradlew assemble
./gradlew spotlessCheck javaQuality :test :app:offlineTest :studio-api:check :studio-testkit:check
```

The commands above use the bundled fixtures. With Python 3, run `python3 -B -m unittest discover -s tools/engine-runtime` to check the Engine installer and launcher.

To build a pinned Engine candidate with Python 3.12 or later, run `python3 tools/engine-runtime/build.py --help` for the source, JDK, profile and output arguments. The selected profile pins the platform and build inputs.

For live Engine tests, install the pinned runtime with `./gradlew :app:installEngine`, then run `./gradlew check` from a desktop session. Use `-PskipDisplayTests=true` on a headless machine and `-PrealTerrain=absent` when the optional terrain captures are unavailable. Screenshots go to `app/build/screenshots/`. See [the test extension fixture](fixtures/test-extension/README.md) for its independently pinned runtime.

## Project layout

- [Desktop application](src/main/java/org/assemblyengine/studio) and [shared Studio library](app) contain the workspace, editor, previews and command integration.
- [Studio API](studio-api) defines extension contributions. [Studio testkit](studio-testkit) checks module cleanup, token use and pane rendering. Use matching versions of both. Run `./gradlew publishAllPublicationsToStagingRepository` to stage them in `build/api-repository/`.
- [Contracts](contracts) contains the annotations schema and the Engine schemas used by Studio.
- [Design tokens](app/src/main/resources/org/assemblyengine/studio/theme/tokens.json) define colors, typography, spacing and sizes for all three themes.

Assembly Studio is licensed under the [Apache License 2.0](LICENSE).
