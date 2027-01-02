#!/usr/bin/env python3
"""Install the Engine revision Studio is pinned to where Studio looks for an engine.

The everyday install behind `./gradlew installEngine` uses a JDK of the feature release the
pinned profile names and the usual Gradle home. It builds the pinned Git archive and records hashes for later reuse checks.
The candidate builder additionally compares outputs to an independent profile.
"""

import argparse
import fcntl
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

import build


class InstallError(Exception):
    """A failure the user can act on, said in one line."""


# Studio's own Engine, and the last release that still serves a site.ae folder. Only tests use the
# second. It never goes in Studio's runtimes folder, where discovery would take it for the newest.
PIN = "runtime-revision"
OLD_SITE_PIN = "old-site-revision"


def pinned(pin=PIN):
    """The source pin moves independently of a platform-specific candidate build."""
    revision = (build.HERE / pin).read_text().strip()
    if not re.fullmatch("[0-9a-f]{40}", revision):
        raise InstallError(f"Expected a full Engine commit in {pin}.")
    # The last site.ae release predates the logging module. Its layout is independent
    # of the current candidate, including when the next candidate adds another module.
    if pin == OLD_SITE_PIN:
        return revision, ["cli", "engine", "sync-protocol", "canonical-json", "extension-api",
                          "authoring", "authoring-api", "lsp", "serve", "workspace", "world"]
    profile = json.loads((build.HERE / build.PINNED_PROFILE).read_text())
    return revision, profile.get("modules", build.DEFAULT_MODULES)


def pinned_jdk_feature():
    """The JDK feature release the pinned profile names, such as "25"."""
    return json.loads((build.HERE / build.PINNED_PROFILE).read_text())["jdk_feature"]


# Written into the stage last, just before the rename, so only a whole engine has it.
MARKER = ".installed"

# The program that serves many tests from one Engine process, which `queuedTest` starts. Studio does
# not use it, so an engine without it still counts as installed.
TEST_HOST = "test-host"


def installed(folder, revision, modules):
    """Accept complete legacy inventories and check all hashes in newer records."""
    if not all((folder / name).is_file() and os.access(folder / name, os.X_OK)
               for name in ("ae", "jdk/bin/java", "jdk/bin/javac")):
        return False
    try:
        candidate = folder / "candidate.json"
        if candidate.exists():
            record = json.loads(candidate.read_text())
            if record["source_revision"] != revision:
                return False
            if "launch" in record:
                names = _jar_names(record["launch"]["module_path"], "lib/")
            else:
                # Early candidates predate the explicit launch description.
                names = {jar.name for jar in (folder / "lib").glob("*.jar")}
        else:
            record = json.loads((folder / MARKER).read_text())
            if record["revision"] != revision:
                return False
            names = _jar_names(record["jars"])

        required = {module + ".jar" for module in modules}
        if not required.issubset(names) or not all((folder / "lib" / name).is_file()
                                                   for name in names):
            return False
        return _unchanged(folder, record, names)
    except (OSError, ValueError, KeyError, TypeError):
        return False


def _jar_names(entries, prefix=""):
    if not isinstance(entries, list):
        raise ValueError("Missing runtime jar list")
    names = set()
    for entry in entries:
        name = Path(entry).name
        if (not name.endswith(".jar") or name == ".jar" or entry != prefix + name
                or name in names):
            raise ValueError(f"Invalid runtime jar: {entry}")
        names.add(name)
    return names


def _unchanged(folder, record, names):
    if "runtime_sha256" in record:
        hashes = record["runtime_sha256"]
        if not isinstance(hashes, dict) or names != hashes.keys():
            return False
        if build.inventory(folder / "lib") != hashes:
            return False
    for key, path in (("launcher_sha256", "ae"), ("vanilla_sha256", build.PHYSICS_PACK)):
        if key in record and build.digest(folder / path) != record[key]:
            return False
    return True


def git(repo, *args, **kwargs):
    return subprocess.run(["git", "-C", str(repo), *args], **kwargs)


def has_commit(repo, revision):
    found = git(repo, "cat-file", "-e", revision + "^{commit}", capture_output=True)
    return found.returncode == 0


def export(repo, revision, source):
    """Writes the files of revision, and nothing else from the checkout, into source."""
    source.mkdir(parents=True)
    archive = source.parent / "source.tar"
    with archive.open("wb") as stream:
        result = git(repo, "archive", "--format=tar", revision, stdout=stream,
                     stderr=subprocess.PIPE)
    # The system tar extracts it: Python 3.9, the macOS default, has no tarfile extraction filter.
    if result.returncode != 0 or subprocess.run(
            ["/usr/bin/tar", "-xf", str(archive), "-C", str(source)],
            capture_output=True).returncode != 0:
        raise InstallError(f"Could not export Engine {revision[:9]} from {repo}.")
    archive.unlink()


# Passed through so the build can download its dependencies behind a proxy.
PROXY_VARIABLES = ("HTTPS_PROXY", "HTTP_PROXY", "NO_PROXY", "https_proxy", "http_proxy", "no_proxy")


def build_engine(source, java, modules, log):
    """Builds the runtime jars in source/engine as the candidate builder does, but with the usual
    Gradle home and no dependency verification."""
    command, env = build.engine_build(source, java, modules, os.environ.get("GRADLE_USER_HOME"))
    env.update({name: os.environ[name] for name in PROXY_VARIABLES if name in os.environ})
    with log.open("wb") as stream:
        def run(tasks):
            return subprocess.run(command + tasks, cwd=source / "engine", env=env, stdout=stream,
                                  stderr=subprocess.STDOUT).returncode == 0
        if not run([]):
            return False
        # Only this needs a C compiler, which a computer that just runs Studio may not have.
        run([":cli:testHost"])
    return True


def install(runtimes, repo, java, work, revision, modules, build_engine=build_engine,
            say=print):
    """Installs revision into runtimes/revision and returns that folder.

    Does nothing when the folder already holds an `ae` that runs. Otherwise the engine is built
    in a new folder inside work and staged in a hidden folder beside the target, then renamed
    into place, so a failure leaves nothing that discovery would take for an engine. One install
    of a revision runs at a time: the others wait for it, then find it installed.
    """
    runtimes = Path(runtimes).absolute()
    target = runtimes / revision
    if installed(target, revision, modules):
        say(f"Engine {revision[:9]} is installed at {target}.")
        return target
    if ":" in str(target):
        raise InstallError(f"The runtimes folder must not contain ':': {runtimes}")
    try:
        runtimes.mkdir(parents=True, exist_ok=True)
        lock = open(runtimes / (".install-" + revision + ".lock"), "w")
    except OSError as failure:
        raise InstallError(f"Could not write in the runtimes folder {runtimes}: "
                           f"{failure.strerror or failure}.")
    with lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            say(f"Waiting for another install of Engine {revision[:9]} to finish.")
            fcntl.flock(lock, fcntl.LOCK_EX)
        if installed(target, revision, modules):
            say(f"Engine {revision[:9]} is installed at {target}.")
            return target
        _install(runtimes, target, Path(repo).absolute(), java, Path(work).absolute(), revision,
                 modules, build_engine, say)
    return target


def _install(runtimes, target, repo, java, work, revision, modules, build_engine, say):
    feature = pinned_jdk_feature()
    if java is None or build.jdk_feature(Path(java)) != feature:
        raise InstallError(f"No Java {feature} JDK found. Install one, such as Temurin {feature}, "
                           "and try again.")
    java = Path(java).resolve()
    top = (git(repo, "rev-parse", "--show-toplevel", capture_output=True, text=True)
           if repo.is_dir() else None)
    # A folder inside some other repository is not a checkout.
    if top is None or top.returncode != 0 or Path(top.stdout.strip()).resolve() != repo.resolve():
        raise InstallError(
            f"No Engine checkout at {repo}. Clone assembly-engine there, or set "
            "AE_ENGINE_CHECKOUT or -PengineCheckout to one.")
    if not has_commit(repo, revision):
        say(f"Fetching Engine {revision[:9]} into {repo}.")
        git(repo, "fetch", "--quiet", "--all", capture_output=True)
    if not has_commit(repo, revision):
        raise InstallError(
            f"Engine {revision[:9]} is not in {repo}, and fetching did not get it.")

    # Each run has its own folder, so another run in the same checkout cannot remove its files.
    # The lock means no earlier run of this revision is still using its folder.
    try:
        work.mkdir(parents=True, exist_ok=True)
        for earlier in work.glob(revision[:9] + ".*"):
            shutil.rmtree(earlier, ignore_errors=True)
        work = Path(tempfile.mkdtemp(prefix=revision[:9] + ".", dir=work))
    except OSError as failure:
        raise InstallError(f"Could not write in the build folder {work}: "
                           f"{failure.strerror or failure}.")
    log = work / "build.log"
    try:
        _build_and_stage(runtimes, target, repo, java, work, log, revision, modules, build_engine,
                         say)
    except BaseException:
        # Only the log is worth keeping from a failed run; the source and its build are large.
        for path in work.iterdir():
            if path != log:
                shutil.rmtree(path) if path.is_dir() else path.unlink()
        raise
    shutil.rmtree(work)
    say(f"Installed Engine {revision[:9]} at {target}.")


def _build_and_stage(runtimes, target, repo, java, work, log, revision, modules, build_engine,
                     say):
    source = work / "source"
    export(repo, revision, source)
    say(f"Building Engine {revision[:9]}. This takes a few minutes; the log is {log}.")
    if not build_engine(source, java, modules, log):
        raise InstallError(f"The Engine build failed; see {log}.")
    engine = source / "engine"
    made = [engine / m / "build/libs" / (m + ".jar") for m in modules]
    test_host = engine / "cli/build" / TEST_HOST
    for path in made + [engine / "cli/build/library-jars"]:
        if not path.exists():
            raise InstallError(f"The Engine build did not make {path.name}; see {log}.")

    # A run killed before its rename leaves its stage behind. The lock means no other run of this
    # revision is staging now.
    for stale in runtimes.glob("." + revision + ".*"):
        shutil.rmtree(stale, ignore_errors=True)
    stage = Path(tempfile.mkdtemp(prefix="." + revision + ".", dir=runtimes))
    try:
        try:
            names = build.stage_runtime(stage, java, engine, modules)
            if test_host.is_dir():
                shutil.copytree(test_host, stage / TEST_HOST)
            else:
                say("The engine that tests share could not be built, which needs a C compiler (cc). "
                    "Studio does not use it. The tests of :app:queuedTest will each start their "
                    f"own engine. To add it, install cc, remove {target} and install again.")
            record = {"revision": revision, "jars": names, **build.runtime_hashes(stage)}
            (stage / MARKER).write_text(json.dumps(record, indent=2) + "\n")
        except shutil.Error as failure:
            # copytree gathers every file it could not copy; the first says enough.
            source_file, _, why = failure.args[0][0]
            raise InstallError(f"Could not copy {source_file} into the engine folder: {why}")
        except (OSError, ValueError) as failure:
            # ValueError: two runtime jars with one name.
            raise InstallError(f"Could not fill the engine folder {stage}: {failure}")
        try:
            os.rename(stage, target)
        except OSError:
            # Never removed here: it may be someone's own engine or files.
            raise InstallError(
                f"{target} is in the way and holds no whole engine of {revision[:9]}. "
                "Remove it and try again.")
    finally:
        if stage.exists():
            shutil.rmtree(stage)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runtimes", type=Path, required=True,
                        help="Studio's runtimes folder; the engine goes in <revision>/")
    parser.add_argument("--engine-repo", type=Path, required=True)
    parser.add_argument("--java-home", default="", help="a JDK of the pinned feature release; empty if none was found")
    parser.add_argument("--work", type=Path, required=True,
                        help="folder that holds one build folder per run, with its log")
    parser.add_argument("--pin", choices=(PIN, OLD_SITE_PIN), default=PIN,
                        help="the file that names the revision (default: %(default)s)")
    args = parser.parse_args(argv)
    revision, modules = pinned(args.pin)
    try:
        install(args.runtimes, args.engine_repo, args.java_home or None, args.work, revision,
                modules)
    except InstallError as failure:
        print(failure, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
