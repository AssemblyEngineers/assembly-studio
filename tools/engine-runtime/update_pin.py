#!/usr/bin/env python3
"""Prepare a reviewable Studio Engine pin patch on standard output."""

import argparse
import difflib
import io
import json
import os
import re
import shutil
import subprocess
import sys
import tarfile
from pathlib import Path

import build
import logging_copy

TOOLS = Path("tools/engine-runtime")
SCHEMAS = Path("contracts/engine/schemas")
SOURCE_PIN = logging_copy.SOURCE_PIN
SCHEMA_PIN = SCHEMAS / "ENGINE-REVISION.txt"
FIXTURE_PIN = Path("fixtures/test-extension/runtime.json")


def git(repo, *args, **kwargs):
    return subprocess.run(["git", "--no-replace-objects", "-C", str(repo), *args], **kwargs)


def verify_schemas(studio, repo, revision):
    schemas = sorted((studio / SCHEMAS).rglob("*.schema.json"))
    if not schemas:
        raise ValueError("No shipped Engine schemas found")
    mismatches = []
    for schema in schemas:
        name = schema.relative_to(studio / SCHEMAS).as_posix()
        upstream = git(repo, "cat-file", "blob", f"{revision}:contracts/schemas/{name}",
                       capture_output=True)
        if upstream.returncode or upstream.stdout != schema.read_bytes():
            mismatches.append(name)
    if mismatches:
        raise ValueError(f"Shipped schemas {', '.join(mismatches)} differ from the Engine commit")


def verify_build_inputs(runtime, profile, fixture):
    # Any host with a JDK of the pinned feature release can verify a pin: the rebuild below
    # reproduces the runtime JARs from the exact source and compares them byte for byte.
    for path in (runtime / "ae", runtime / "jdk/bin/java", runtime / "jdk/bin/javac"):
        if not path.is_file() or not os.access(path, os.X_OK):
            raise ValueError(f"Runtime executable {path} is missing or cannot run")
    for path in (runtime / "ae", runtime / "jdk", runtime / "lib"):
        if path.is_symlink() or any(child.is_symlink() for child in path.rglob("*")):
            raise ValueError(f"Found a symbolic link in the runtime input at {path}")
    launcher = build.digest(runtime / "ae")
    if launcher != profile["launcher_sha256"] or launcher != fixture["launcher_sha256"]:
        raise ValueError("Launcher differs from the approved pins")
    if profile["jdk_feature"] != fixture["jdk_feature"]:
        raise ValueError("The candidate profile and test extension pin different JDK releases")
    build.require_jdk(runtime / "jdk", profile)


def rebuild(studio, repo, revision, java, profile, work):
    if not hasattr(tarfile, "data_filter"):
        raise ValueError("Candidate preparation requires Python 3.12 or a backported tar data filter")
    work.mkdir(parents=True)
    archive = work / "source.tar"
    with archive.open("wb") as stream:
        git(repo, "archive", "--format=tar", revision, stdout=stream, check=True)
    source = work / "source"
    with tarfile.open(archive) as tar:
        tar.extractall(source, filter="data")
    engine = source / "engine"
    wrapper = engine / "gradle/wrapper/gradle-wrapper.jar"
    if build.digest(wrapper) != profile["wrapper_jar_sha256"]:
        raise ValueError("Wrapper JAR differs from the approved pin")
    properties = wrapper.with_name("gradle-wrapper.properties")
    with properties.open("a") as stream:
        stream.write("\ndistributionSha256Sum=" + profile["gradle_distribution_sha256"] + "\n")
    metadata = profile.get("verification_metadata", build.DEFAULT_METADATA)
    if Path(metadata).name != metadata:
        raise ValueError("Verification metadata must be a file name in the engine-runtime directory")
    shutil.copy2(studio / TOOLS / metadata, engine / "gradle/verification-metadata.xml")

    # A fresh wrapper cache makes Gradle check the approved distribution before using it.
    command, env = build.engine_build(
        source, java, profile.get("modules", build.DEFAULT_MODULES), work / "gradle-home",
        strict=True,
    )
    env["HOME"] = str(work)
    log = work / "build.log"
    print(f"Rebuilding Engine {revision[:9]} with output in {log}", file=sys.stderr)
    with log.open("wb") as stream:
        result = subprocess.run(
            [*command, "--max-workers=2"], cwd=engine, env=env, stdout=stream,
            stderr=subprocess.STDOUT,
        )
    if result.returncode:
        raise ValueError(f"Engine rebuild failed. See {log}")
    return archive, engine


def verify_build_outputs(engine, runtime, profile):
    jars = build.runtime_jars(engine, profile.get("modules", build.DEFAULT_MODULES))
    if ["lib/" + name for name in jars] != profile["launch"]["module_path"]:
        raise ValueError("Rebuilt jar order differs from the approved launcher module path")
    expected = {name: build.digest(path) for name, path in sorted(jars.items())}
    actual = build.inventory(runtime / "lib")
    mismatches = sorted(name for name in expected.keys() | actual.keys()
                        if expected.get(name) != actual.get(name))
    if mismatches:
        raise ValueError(f"Runtime files {', '.join(mismatches)} differ from the exact-source rebuild")
    source_pack = engine / build.PHYSICS_PACK
    installed_pack = runtime / build.PHYSICS_PACK
    if source_pack.exists() != installed_pack.exists() or (
        source_pack.exists() and build.digest(source_pack) != build.digest(installed_pack)
    ):
        raise ValueError("Runtime physics pack differs from the exact-source rebuild")
    return expected


def candidate_updates(studio, repo, revision, runtime, work, original):
    profile_path = TOOLS / build.PINNED_PROFILE
    profile, fixture = (json.loads(original[path]) for path in (profile_path, FIXTURE_PIN))
    verify_build_inputs(runtime, profile, fixture)
    archive, engine = rebuild(studio, repo, revision, runtime / "jdk", profile, work)
    hashes = verify_build_outputs(engine, runtime, profile)

    # The approved profile supplies the inputs. Only source identity and reproduced outputs move.
    profile.update(
        profile_id=f"engine-{revision[:9]}-source-candidate-v1",
        source_revision=revision,
        source_archive_sha256=build.digest(archive),
        runtime_sha256=hashes,
    )
    fixture.update(source_revision=revision, runtime_sha256=hashes)
    return {
        profile_path: json.dumps(profile, indent=2, sort_keys=True) + "\n",
        FIXTURE_PIN: json.dumps(fixture, indent=2) + "\n",
    }


def logging_updates(studio, repo, revision):
    """The text before and after of every file of the logging copy. None means there is no file."""
    copies = logging_copy.copied_files(repo, revision)
    after = {path: content.decode("utf-8") for path, content in copies.items()}
    after[logging_copy.DIGESTS] = logging_copy.digest_list(revision, copies)
    before = {path: content.decode("utf-8")
              for path, content in logging_copy.present_files(studio).items()}
    digests = studio / logging_copy.DIGESTS
    if digests.is_file():
        before[logging_copy.DIGESTS] = digests.read_text(encoding="utf-8")
    paths = sorted(before.keys() | after.keys())
    return {path: before.get(path) for path in paths}, {path: after.get(path) for path in paths}


def git_lines(text):
    """Lines as git counts them. `splitlines` also ends one at a form feed, for example."""
    return io.StringIO(text or "", newline="\n").readlines()


def file_patch(path, before, after):
    """A patch for `git apply`. None as the text before or after means there is no file."""
    return "".join(
        line if line.endswith("\n") else line + "\n\\ No newline at end of file\n"
        for line in difflib.unified_diff(
            git_lines(before), git_lines(after),
            fromfile="/dev/null" if before is None else f"a/{path.as_posix()}",
            tofile="/dev/null" if after is None else f"b/{path.as_posix()}",
        )
    )


def prepare_patch(studio, repo, revision, runtime=None, work=None):
    if not re.fullmatch("[0-9a-f]{40}", revision) or git(
        repo, "rev-parse", "--verify", revision + "^{commit}", capture_output=True
    ).stdout != (revision + "\n").encode("ascii"):
        raise ValueError("Expected a full Engine commit in the specified repository")
    updated = {SOURCE_PIN: revision + "\n", SCHEMA_PIN: revision + "\n"}
    paths = list(updated)
    if runtime is not None:
        paths += [TOOLS / build.PINNED_PROFILE, FIXTURE_PIN]
    original = {path: (studio / path).read_text(encoding="utf-8") for path in paths}
    verify_schemas(studio, repo, revision)
    if runtime is not None:
        updated.update(candidate_updates(studio, repo, revision, runtime, work, original))
    before, after = logging_updates(studio, repo, revision)
    original.update(before)
    updated.update(after)
    return "".join(file_patch(path, original[path], text) for path, text in updated.items())


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--engine-repo", type=Path, required=True)
    parser.add_argument("--revision", required=True, help="full Engine commit SHA")
    parser.add_argument("--runtime", type=Path, help="local installation to verify against a rebuild")
    parser.add_argument("--work", type=Path, help="new directory for candidate build evidence")
    args = parser.parse_args(argv)
    if (args.runtime is None) != (args.work is None):
        parser.error("--runtime and --work must be supplied together")
    repo = args.engine_repo.resolve()
    runtime = args.runtime.resolve() if args.runtime else None
    work = args.work.resolve() if args.work else None
    if work and (work.is_relative_to(repo) or work.is_relative_to(runtime)):
        parser.error("--work must be outside the Engine repository and supplied runtime")
    try:
        patch = prepare_patch(Path(__file__).resolve().parents[2], repo, args.revision, runtime, work)
    except (OSError, ValueError, KeyError, subprocess.CalledProcessError) as failure:
        parser.exit(1, f"{failure}\n")
    sys.stdout.write(patch)


if __name__ == "__main__":
    main()
