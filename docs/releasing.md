# Releasing

A release goes in this order: `ae` and the sync mod, then Studio, then the site. Studio comes with a
published `ae`, and the site describes both. Each command here stops at a draft or a local change. A
maintainer reads it and publishes it.

## What you need

- An Apple silicon Mac with Python 3.12 or later, a Developer ID Application certificate in the
  keychain, [GitHub CLI](https://cli.github.com) and [Tart](https://tart.run)
- Apple's notarization credentials, saved once with
  `xcrun notarytool store-credentials assembly-studio`
- About 40 GB free. The first run downloads a clean macOS image if this Mac does not have it.

## 1. `ae` and the sync mod

These are in [assembly-engine](https://github.com/AssemblyEngineers/assembly-engine).

1. Check that `releaseVersion` in `engine/gradle.properties` on `main` is the version you want.
2. Start the Release workflow on `main`. It packages `ae` for each system and plans a world
   with each package. Then it plans, applies and rolls back on a new Minecraft server with the
   packaged `ae` and mod, and drafts `ae-<version>` only if all of that works.
3. The workflow only knows a new server. If the release changes the mod, the protocol, the format of
   a world's files or the conversion, also try the drafted files on a copy of a world that an
   earlier release built. Convert or open it, then plan, apply and roll back. Always use a copy of
   both the world's folder and the Minecraft world, never the originals.
4. Publish the draft.
5. Raise `releaseVersion` on `main`, so that no later build has the number of this one.

## 2. Studio

1. Move the pinned Engine to the commit of the `ae` you published, as
   [Working on Assembly Studio](development.md#build-and-verify) describes. Studio's live tests then run with the engine
   that people get.
2. Check that `studioVersion` in `gradle.properties` on `main` is the version you want, and wait for
   the checks of that commit.
3. Prepare the release from the end of `main`:

   ```sh
   git fetch origin && git checkout --detach origin/main
   tools/macos-app/release.py --ae <version>
   ```

   It refuses a version that is released already, a commit whose checks have not passed, and an `ae`
   that is not published. Then it builds the app, has Apple notarize it, tries the disk image on a
   clean virtual Mac, and drafts `studio-<version>`.
4. Open the app from `build/mac-app` on your own Mac, choose **Open sample**, and look at the 3D
   view. The virtual Mac has no graphics hardware, so it does not test that.
5. Read the notes of the draft and publish it.
6. Raise `studioVersion` on `main`.

## 3. The site

In `assembly-site`:

1. Start the documentation of the new version, and update the reference from a checkout of the
   engine at the tag `ae-<version>`:

   ```sh
   node scripts/new-version.mjs <major.minor>
   node scripts/sync-engine.mjs ../assembly-engine
   ```

   A patch release, such as 0.6.1, stays in the documentation of its version, and the first script
   refuses it. Set `release` in `src/docs/latest/version.json` instead, then run the second script.

2. Set the new versions in `src/docs/latest/downloads.ts`, which the install pages and the home page
   link to, and follow each link.
3. Run the site's checks, then deploy it.

## 4. The Homebrew tap

[homebrew-tap](https://github.com/AssemblyEngineers/homebrew-tap) installs both. In a checkout of
it, run this after each of the two is public, then commit and push to `main`:

```sh
git pull
./update.py ae <version>
./update.py studio <version>
```

The Check workflow installs them on macOS and Linux. Wait for it to pass.

## If something is wrong after publishing

Leave the published files as they are, because people have them already. Raise the version, fix the
problem on `main`, and release again from step 1 or 2.
