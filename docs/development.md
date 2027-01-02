# Working on Assembly Studio

## Run it from a checkout

From the repository root, run `./launch` and choose **Open sample** in Welcome. Explore the
pavilion in 3D and Top, and inspect its elements beside their source. The preview uses recorded
Engine data and stays fixed as you edit. Saved edits live in a temporary copy until you quit.
You can also open a world of your own, which is a folder with a `world.ae` file. That needs `ae`
0.6.0 or later, and the next paragraphs say how Studio gets it. A site from Studio 0.5 still opens,
but convert it with **Convert site…** in the File menu before you plan or apply.

```sh
./launch
./launch --site /path/to/world
```

The Gradle wrapper builds the app and uses a Java 25 toolchain. Gradle itself runs on Java 25 too,
set in `gradle/gradle-daemon-jvm.properties`. On Java 21 the formatter does not know `///` comments
and removes the imports that only they use. To replay recorded data from a
named folder, use `./launch --demo-site demo/sites/neotrains-east`. The packaged 3D preview currently
includes native libraries for macOS on Apple silicon.

To open a world, and for live checks and commands, choose a runnable `ae` executable in **Settings > Engine**, or use `./studio --site /path/to/world` to install the pinned Engine before launching. The installer uses Git, Python 3 and an [Assembly Engine](https://github.com/AssemblyEngineers/assembly-engine) checkout named `assembly-engine` beside this one. Set `AE_ENGINE_CHECKOUT` to select a different checkout. The installed runtime goes under `~/.config/assembly-studio/runtimes/`. Studio also discovers `ae` on `PATH`.

New installations include the Vanilla 1.20.1 physics pack beside the launcher at `packs/vanilla-1.20.1/vanilla-1.20.1.jar`. The installer records SHA-256 hashes for the launcher, libraries and bundled pack and checks them before reusing that installation. Earlier installations use their saved module inventory.

Run `./gradlew :installDist` to build the distribution in `build/install/assembly-studio/`.

On macOS, run `tools/macos-app/install.sh` from the checkout you want to open from Finder,
Spotlight or the Dock. The installer signs the app bundle in `~/Applications`, and its launcher
opens the distribution in that checkout. Ordinary builds refresh the distribution and leave the
app bundle alone. Rerun the installer after moving the checkout or changing the native launcher,
bundle metadata or Java toolchain. To point the app at a different checkout, run the installer there.

### The Mac app people download

`tools/macos-app/package.py` builds an app that needs no checkout and no Java, for Macs with Apple
silicon on macOS 12 or later. It takes the packaged `ae` for `macos-arm64` from an
[Assembly Engine release](https://github.com/AssemblyEngineers/assembly-engine/releases), and Studio
runs on the Java runtime in that package. `studioVersion` in `gradle.properties` is its version.

```sh
tools/macos-app/package.py --engine ae-0.6.0-macos-arm64.tar.gz
```

This writes an app for trying the packaging to `build/mac-app`. For a disk image that opens on any
Mac, sign with a Developer ID Application certificate and have Apple notarize it. Save the
credentials for that in your keychain once with `xcrun notarytool store-credentials assembly-studio`.

```sh
tools/macos-app/package.py --engine ae-0.6.0-macos-arm64.tar.gz \
  --sign "Developer ID Application" --notarize assembly-studio
```

The downloaded app uses the `ae` it comes with unless you choose another in **Settings > Engine**.

`tools/macos-app/try_download.py` tries a notarized disk image on a clean virtual Mac. To release the
app, follow [Releasing](releasing.md).

## Work in a world

- Open **Explore** or the command palette to find actions and extension tools. Edit design files beside the preview and use **Findings** to return to the affected source.
- Use **Plan** to see what the plan would change, and its History for what was applied to the world. Use **Notes** to pin a comment to a cell or discuss it with an agent.
- Studio delegates server access and world changes to `ae`. Review the effective command and confirm before it runs. Studio checks and previews designs through `ae serve`.
- Studio loads an extension's Studio module after you review its identity and fingerprints and give consent. Modules run in the Studio process. Agents run in separate processes with their own permissions.

## Build and verify

```sh
./gradlew assemble
./gradlew spotlessCheck javaQuality :test :app:offlineTest :studio-api:check :studio-testkit:check
```

The commands above use the bundled fixtures. With Python 3, run `python3 -B -m unittest discover -s tools/engine-runtime` to check Engine runtime tooling.

Compiling main source also runs [NullAway](https://github.com/uber/NullAway). A value in Studio's own
packages is non-null unless marked with `@Nullable`, and the build fails where null can reach one
that isn't marked. Tests and test fixtures aren't checked.

To build a pinned Engine candidate with Python 3.12 or later, run `python3 tools/engine-runtime/build.py --help` for the source, JDK, profile and output arguments. The selected profile pins the source archive, build inputs and the hashes of the runtime it must produce. Any host with a JDK of the profile's `jdk_feature` release can build and verify it.

The following command prepares a source pin on any platform.

```sh
python3 -B tools/engine-runtime/update_pin.py --engine-repo "$engine_repo" \
  --revision "$engine_commit" > engine-pin.patch
```

Use a full Engine commit SHA. The script compares every schema under `contracts/engine/schemas` byte for byte with that commit before proposing the source and schema revision pins. Schema changes need their own review. The candidate profile and test extension keep their separately verified runtime in this mode.

Studio's log is written by the Engine's own logging code, so that both logs look the same. The
original is the Engine module `engine/logging`. The patch also brings Studio's copy of it, in
`app/src/main/java/org/assemblyengine/logging`, to the new commit. Never edit the copy: make the
change in the Engine, then move the pin. `./gradlew :app:loggingCopy`, which is part of `check`,
fails when the copy differs from the pinned commit and prints the command that restores it. Studio
depends on the same version of `slf4j-api` as the Engine.

Studio also reads guarded offers from engines that support `ae check-solve`. In
`app/src/main/resources/org/assemblyengine/studio/serve/schemas/guarded`, the `solve-events`
and `serve-tool-session` schemas match the pinned Engine. The `check-solve` and `serve-job`
schemas also cover guarded world surveys. Check these contracts when updating the pin and
keep the survey rules for engines that support them. To accept such an offer, keep the same engine, world
snapshot and block list. Studio checks the entire review against the open documents and world
before saving any files. If it refuses, resolve the reported condition and solve again.

For a candidate and test extension update, add `--runtime "$installed_runtime" --work build/engine-pin-review` to the same command. Use Python 3.12 or a Python release with the tar data filter. The work directory must be new. The script checks that the installation's JDK is of the pinned feature release and that its launcher is the approved one, rebuilds the exact Engine archive with the approved wrapper, distribution and dependency verification metadata, and compares the JARs and physics pack with the supplied installation. It emits a patch only after verification passes. The build log and archive stay in the work directory.

Review the patch, then run `git apply --check engine-pin.patch` and `git apply engine-pin.patch`. Run the test extension lifecycle with `AE_TEST_RUNTIME` set to the verified installation and `./gradlew :app:test --tests '*RealToolSessionTest' -PrealTerrain=absent`. Use the strict candidate builder for independent verification of the reviewed candidate profile.

For live Engine tests, install the pinned runtime with `./gradlew :app:installEngine`. It lands in
the directory under `~/.config/assembly-studio/runtimes/` that
`tools/engine-runtime/runtime-revision` names, which is where the tests look for it.

Studio still opens a `site.ae` folder with an Engine that reads one, and the pinned Engine no longer
does. The tests of such a folder run on the last release that does, named in
`tools/engine-runtime/old-site-revision`. Install it with `./gradlew :app:installOldSiteEngine`. It
goes in `~/.config/assembly-studio/test-runtimes/`, apart from the engines that Studio offers.
`AE_OLD_SITE_TEST_RUNTIME` names another copy. Those tests are skipped without it.

### Fixture sites

Some tests run against a fixture that a sibling extension checkout generates. Each test copies it
first and never writes to it. Both builds need a Java 25 JDK, Python 3.10 or newer, the pinned
Engine runtime and the Engine and Studio API packages.

| Fixture | Build it | Studio finds it in | Or name it with |
| --- | --- | --- | --- |
| Earthworks | `./gradlew fixtureSite` in `assembly-earthworks` | `../assembly-earthworks/build/fixture` | `AE_EARTHWORKS_FIXTURE` |
| Urban Infrastructure, which also holds Earthworks | `./gradlew fixtureSite` in `assembly-urban-infrastructure` | `../assembly-urban-infrastructure/build/fixture` | `AE_URBAN_INFRASTRUCTURE_FIXTURE` |

The sibling builds a world with one assembly: `world.ae`, `world.lock`, the assembly's folder with
`assembly.ae`, its design files and `data`, and the components and saved inputs in `.ae-world`. A
folder from an older build, with `site.ae`, `ae.lock` and `.ae`, still works.

Tests that open a world mostly take it as built. Tests that need a `site.ae` folder, such as those
of the old Engine or of the conversion itself, get the world turned back into one by `FixtureSite`.
`FixtureSiteTest` converts that folder again and fails if the design files, `data`, the
declarations or the pinned components differ from the world. The world must have exactly one
assembly folder.

A test that needs a fixture you have not built is skipped. A variable that names a missing
directory, or a fixture whose component does not match the digest in its `world.lock` (`ae.lock` in
an older one), fails the test instead. The two paths under `../` are relative to the Studio
checkout, so set the variables when you work in a Git worktree somewhere else. For each sibling's
package credentials and runtime setup, see
[Earthworks integration checks](https://github.com/AssemblyEngineers/assembly-earthworks/blob/main/docs/reference.md#offline-integration-checks)
and [Urban Infrastructure build and check](https://github.com/AssemblyEngineers/assembly-urban-infrastructure/blob/main/docs/reference.md#build-and-check).

`AE_TEST_RUNTIME` names another runtime directory for the live tests, and `AE_EARTHWORKS_RUNTIME`
does so for the Earthworks tests when `AE_TEST_RUNTIME` is unset. `AE_EARTHWORKS_COMPONENT` names
an Earthworks component jar for the tests that only load its Studio module.

The app's `:app:shellScreenshots` suite and workspace responsiveness benchmark both need the
Earthworks site.

`./gradlew check` leaves out the tests that open windows, because they cover the screen and take the
keyboard focus. On an Apple silicon Mac they can run in a hidden virtual machine instead:

```sh
tools/window-tests/run.py --setup   # once: downloads a clean macOS image of about 34 GB
tools/window-tests/run.py           # runs :app:shellScreenshots
```

Any arguments are passed to Gradle in the machine, such as `screenshots -Pscenario=selected`.
The 3D view is drawn without graphics hardware there, so its captures are slow and can time out.
Reports and images come back to `build/window-tests/`. `--setup` needs [Tart](https://tart.run) and
leaves a machine named `studio-window-tests`; `tart delete` removes it.

Runs take turns: a second one waits, whichever checkout or `TMPDIR` it starts from. A run whose tasks
have not finished 90 minutes after it got the machine is ended, and `--limit MINUTES` sets another
limit. It exits with 124 and brings back only the threads of its Java processes, in
`build/window-tests/thread-dump.txt`.
Ending a run with Ctrl+C or SIGTERM, or at its limit, also ends its Gradle client and test processes
inside the machine and leaves the idle Gradle daemon. If the machine no longer answers, the runner
says so and gives a command that lists what may still be running. It cannot do any of this when it
is killed with SIGKILL.

To run everything on your own screen, with keyboard focus available, run
`./gradlew check -PstudioDisplay`.
The root `:test` suite defaults to headless even in a desktop session. `-PstudioDisplay` enables
its window tests. Tests that require environment variables can still skip. Optional root
Earthworks tests read `STUDIO_NEXT_EARTHWORKS` for the fixture directory and `AE_TEST_RUNTIME`
for the Engine runtime directory. The app's `:app:test` runs headless, and with
`-PstudioDisplay` the `check` task runs the app's window tests through `:app:shellScreenshots`.
Screenshots go to `app/build/screenshots/`.

On a headless machine, run `./gradlew check`. If the optional saved terrain captures are unavailable, add
`-PrealTerrain=absent` to either `check` command to skip and report tests with missing captures.
The `:app:test` task still schedules terrain asset preparation, which can download the Minecraft
client on a cold cache. See [the test extension fixture](../fixtures/test-extension/README.md) for its
independently pinned runtime.

`:app:queuedTest` runs the same tests as `:app:test`, about four times as fast on a computer with
many cores:

```sh
./gradlew check -x :app:test :app:queuedTest -PtestForks=20
```

Its processes each take the next test class when they are free, and share three running engines and,
on macOS, a disk in memory for temporary files. The engines can take 40 GB of memory between them.
A class that fails runs once more with engines of its own. The task fails if the class fails again,
and otherwise names it as unreliable. `:app:test` starts an engine for each test and stays the one
to believe when the two disagree. An installed Engine without a `test-host` folder has no engine to
share, and its tests start their own.

A run ends its engines and removes that disk when it is done or cancelled, and also when the Gradle
daemon is stopped. A disk can still be left when every process is killed at once. While no run is
going, `hdiutil info` lists such a disk as a `ram://` image, and `hdiutil detach /dev/diskN -force`
removes it.

Run the opt-in workspace responsiveness benchmark separately from `check` in the Studio checkout.

```sh
./gradlew :app:workspaceResponsiveness
```

The benchmark measures Swing event dispatch latency offscreen on a temporary copy of the fixture.

## Project layout

- [Desktop application](../src/main/java/org/assemblyengine/studio) and [shared Studio library](../app) contain the workspace, editor, previews and command integration.
- [Studio API](../studio-api) defines extension contributions. [Studio testkit](../studio-testkit) checks module cleanup and token use, runs actions, answers a module's questions, reads back overlays and profiles, and renders panes, profiles, overlays and pictures without a window. Use matching versions of both. Run `./gradlew publishAllPublicationsToStagingRepository` to stage them in `build/api-repository/`.
- [Contracts](../contracts) contains the annotations schema and the Engine schemas used by Studio.
- [Design tokens](../app/src/main/resources/org/assemblyengine/studio/theme/tokens.json) define colors, typography, spacing and sizes for all three themes. The [design system](design-system.md) explains how to use them, and [visual review](visual-review.md) covers the screenshot tasks.
