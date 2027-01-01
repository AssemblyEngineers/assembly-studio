#!/usr/bin/env python3
"""Prepares a release of the Assembly Studio app, as a draft on GitHub for a maintainer to publish.

    tools/macos-app/release.py --ae <version>

It releases the commit at the end of main, under studioVersion in gradle.properties, with the `ae`
of a published engine release inside. It builds the app, has Apple notarize it, and tries the disk
image on a clean Mac before it drafts anything. See docs/releasing.md for the whole order.
"""

import argparse
import hashlib
import json
import pathlib
import subprocess
import sys
import tempfile

import package
import try_download

ROOT = package.ROOT
STUDIO = "AssemblyEngineers/assembly-studio"
ENGINE = "AssemblyEngineers/assembly-engine"
PASSED = {"success", "neutral", "skipped"}

NOTES = """\
For Macs with Apple silicon, on macOS 12 or later. The app comes with `ae` {ae} and needs nothing \
else installed.

Open the disk image, drag Assembly Studio to Applications, and open it from there.
"""


def output(*command):
    done = subprocess.run([str(part) for part in command], cwd=ROOT, capture_output=True, text=True)
    if done.returncode:
        sys.exit(f"{command[0]} {command[1]} failed.\n{done.stderr.strip()}")
    return done.stdout


def commit_to_release():
    """The commit at the end of main, which has to be the one checked out here."""
    if output("git", "status", "--porcelain").strip():
        sys.exit("This checkout has changes that are not committed.")
    output("git", "fetch", "--quiet", "origin", "main")
    here = output("git", "rev-parse", "HEAD").strip()
    if here != output("git", "rev-parse", "origin/main").strip():
        sys.exit("This checkout is not at the end of main. Run: git checkout --detach origin/main")
    return here


def require_new(tag):
    releases = json.loads(output("gh", "release", "list", "--repo", STUDIO, "--limit", "1000",
                                 "--json", "tagName,isDraft"))
    for release in releases:
        if release["tagName"] == tag:
            sys.exit(f"{tag} is a draft already. Publish or delete it first." if release["isDraft"]
                     else f"{tag} is released already. Raise studioVersion in gradle.properties.")
    if output("git", "ls-remote", "--tags", "origin", f"refs/tags/{tag}").strip():
        sys.exit(f"The tag {tag} exists already. Raise studioVersion in gradle.properties.")


def require_checks(commit):
    pages = output("gh", "api", "--paginate", f"repos/{STUDIO}/commits/{commit}/check-runs",
                   "--jq", ".check_runs[] | [.name, .status, .conclusion] | @json")
    checks = [json.loads(line) for line in pages.splitlines()]
    if not checks:
        sys.exit("The checks of this commit have not started on GitHub.")
    waiting = [name for name, status, _ in checks if status != "completed"]
    if waiting:
        sys.exit("These checks are still running on GitHub: " + ", ".join(waiting))
    failed = [name for name, _, conclusion in checks if conclusion not in PASSED]
    if failed:
        sys.exit("These checks failed on GitHub: " + ", ".join(failed))


def download_engine(version, folder):
    tag, name = f"ae-{version}", f"ae-{version}-macos-arm64.tar.gz"
    release = json.loads(
        output("gh", "release", "view", tag, "--repo", ENGINE, "--json", "isDraft"))
    if release["isDraft"]:
        sys.exit(f"{tag} is still a draft. Publish it first, so that Studio comes with a released ae.")
    output("gh", "release", "download", tag, "--repo", ENGINE, "--dir", folder,
           "--pattern", name, "--pattern", "SHA256SUMS")
    archive = folder / name
    actual = hashlib.sha256(archive.read_bytes()).hexdigest()
    listed = [line.split() for line in (folder / "SHA256SUMS").read_text().splitlines()]
    if [actual, name] not in listed:
        sys.exit(f"{name} is not the file SHA256SUMS lists.")
    return archive


def draft(tag, version, commit, engine, image, folder):
    sums = folder / "SHA256SUMS"
    sums.write_text(f"{hashlib.sha256(image.read_bytes()).hexdigest()}  {image.name}\n")
    return output(
        "gh", "release", "create", tag, "--repo", STUDIO, "--draft", "--target", commit,
        "--title", f"Assembly Studio {version}", "--notes", NOTES.format(ae=engine),
        "--generate-notes", image, sums).strip()


def main():
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--ae", required=True, metavar="VERSION",
                        help="the published engine release to put in the app, such as 0.5.0")
    parser.add_argument("--sign", default="Developer ID Application", metavar="IDENTITY",
                        help="the signing identity in the keychain (default: %(default)s)")
    parser.add_argument("--notarize", default="assembly-studio", metavar="PROFILE",
                        help="the notarytool credentials in the keychain (default: %(default)s)")
    options = parser.parse_args()
    version = package.version()
    tag = f"studio-{version}"
    commit = commit_to_release()
    require_new(tag)
    require_checks(commit)
    with tempfile.TemporaryDirectory(prefix="studio-release-") as temp:
        folder = pathlib.Path(temp)
        (folder / "engine").mkdir()
        archive = download_engine(options.ae, folder / "engine")
        image = package.build(archive, options.sign, options.notarize)
        try_download.try_download(image)
        address = draft(tag, version, commit, options.ae, image, folder)
    print(f"Drafted {tag}. Read it and publish it: {address}")


if __name__ == "__main__":
    main()
