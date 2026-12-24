#!/usr/bin/env python3
"""Build a candidate external Engine runtime, not a compatibility attestation.

The profile pins the source archive, the Gradle wrapper and distribution, the dependency
verification metadata and the hashes of the launcher and runtime JARs. The JDK only has to be
of the profile's feature release; which one built the runtime is recorded in candidate.json.
"""

import argparse
import hashlib
import json
import os
import platform
import shutil
import subprocess
import tarfile
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
# The strict builder verifies a specific source archive, build inputs and runtime inventory.
PINNED_PROFILE = (HERE / "pinned-profile").read_text().strip()
# The first profile predates these keys, so its layout is the default for a profile without them.
DEFAULT_MODULES = ["cli", "engine", "sync-protocol", "canonical-json", "extension-api"]
DEFAULT_METADATA = "verification-metadata.xml"
MAIN = "org.assemblyengine.cli/org.assemblyengine.cli.Main"
PHYSICS_PACK = Path("packs/vanilla-1.20.1/vanilla-1.20.1.jar")


def digest(path):
    h = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest()


def inventory(root):
    return {
        str(p.relative_to(root)): digest(p)
        for p in sorted(root.rglob("*"))
        if p.is_file() and not p.is_symlink()
    }


def jdk_feature(java):
    """The JDK's feature release, such as "25", or None if java is not a JDK."""
    if not (java / "bin/java").is_file() or not (java / "bin/javac").is_file():
        return None
    try:
        for line in (java / "release").read_text().splitlines():
            if line.startswith("JAVA_VERSION="):
                return line.split("=", 1)[1].strip('"').split(".")[0]
    except OSError:
        return None
    return None


def require_jdk(java, profile):
    """Raise ValueError unless java is a JDK of the feature release the profile names.

    A profile pins the JDK by feature release, not by its bytes. The runtime JARs are pinned by
    hash, and builds of the same source with different JDK 25 updates or vendors give the same
    JARs, so a byte pin of the JDK only tied verification to the machine that wrote the profile.
    """
    wanted = profile["jdk_feature"]
    found = jdk_feature(java)
    if found != wanted:
        described = "no JDK" if found is None else f"JDK {found}"
        raise ValueError(f"Found {described} at {java}; the Engine runtime needs JDK {wanted}")


def _write_launcher(launcher, names):
    module_path = ":".join("$root/lib/" + name for name in names)
    launcher.write_text(
        "#!/bin/sh\nunset JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS CLASSPATH\n"
        'root=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd -P) || exit 1\n'
        'subcommand=${1-}\n'
        'if [ "$subcommand" = --json ]; then subcommand=${2-}; fi\n'
        f'set -- -p "{module_path}" -m {MAIN} "$@"\n'
        'if [ "$subcommand" = plan ]; then\n'
        '    set -- "-Xmx${AE_PLAN_MAX_HEAP:-6g}" "$@"\n'
        # A solver may load native code, which Java otherwise warns about on standard error.
        'elif [ "$subcommand" = solve ]; then\n'
        '    set -- --enable-native-access=org.assemblyengine.cli "$@"\n'
        'fi\n'
        'exec "$root/jdk/bin/java" "$@"\n'
    )
    launcher.chmod(0o755)


def engine_tasks(modules):
    """The Engine Gradle tasks that build the runtime jars of these modules."""
    return [":" + module + ":jar" for module in modules] + [":cli:libraryJars"]


def engine_build(source, java, modules, gradle_home=None, strict=False):
    """Build the runtime with the Engine's wrapper, verifying dependencies for strict builds."""
    env = {
        "HOME": os.environ["HOME"],
        "PATH": "/usr/bin:/bin:/usr/sbin:/sbin",
        "JAVA_HOME": str(java),
        "LANG": "C",
        "LC_ALL": "C",
        "TZ": "UTC",
    }
    if gradle_home is not None:
        env["GRADLE_USER_HOME"] = str(gradle_home)
    mode = ["--configure-on-demand"]
    if strict:
        mode.append("--dependency-verification=strict")
    command = [
        "./gradlew",
        *mode,
        "-Dorg.gradle.java.installations.auto-detect=false",
        "-Dorg.gradle.java.installations.auto-download=false",
        "-Dorg.gradle.java.installations.paths=" + str(java),
    ] + engine_tasks(modules)
    return command, env


def runtime_jars(engine, modules):
    """Map the runtime jar names to build outputs in launcher module-path order."""
    jars = {m + ".jar": engine / m / "build/libs" / (m + ".jar") for m in modules}
    for jar in sorted((engine / "cli/build/library-jars").glob("*.jar")):
        if jar.name in jars:
            raise ValueError("duplicate runtime jar name: " + jar.name)
        jars[jar.name] = jar
    return jars


def stage_runtime(stage, java, engine, modules):
    """Fills the empty folder stage with the launcher `ae`, a copy of the JDK java and the runtime
    jars built in the Engine folder engine, and returns the jar names in module-path order."""
    lib = stage / "lib"
    lib.mkdir()
    # Symbolic links are followed, so the copy never points back into the JDK it came from.
    shutil.copytree(java, stage / "jdk")
    jars = runtime_jars(engine, modules)
    for name, jar in jars.items():
        shutil.copy2(jar, lib / name)
    names = list(jars)
    _write_launcher(stage / "ae", names)
    # Extensions install the pack into a site. Putting it on the launcher's module
    # path instead would change the Engine's own dependencies.
    if (engine / PHYSICS_PACK).is_file():
        (stage / PHYSICS_PACK).parent.mkdir(parents=True)
        shutil.copy2(engine / PHYSICS_PACK, stage / PHYSICS_PACK)
    return names


def runtime_hashes(folder):
    """Describe runnable inputs independently of the bundled JDK."""
    hashes = {
        "launcher_sha256": digest(folder / "ae"),
        "runtime_sha256": inventory(folder / "lib"),
    }
    if (folder / PHYSICS_PACK).is_file():
        hashes["vanilla_sha256"] = digest(folder / PHYSICS_PACK)
    return hashes


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--profile",
        default=PINNED_PROFILE,
        help="candidate profile file name in this directory (default: %(default)s)",
    )
    parser.add_argument("--engine-repo", type=Path, required=True)
    parser.add_argument("--java-home", type=Path, required=True)
    parser.add_argument(
        "--output", type=Path, required=True, help="new destination; never overwritten"
    )
    parser.add_argument(
        "--work", type=Path, required=True, help="new external build and log directory"
    )
    args = parser.parse_args()
    if Path(args.profile).name != args.profile:
        parser.error("profile must be a file name in the engine-runtime directory")
    profile = json.loads((HERE / args.profile).read_text())
    rev = profile["source_revision"]
    archive_sha = profile["source_archive_sha256"]
    profile_id = profile["profile_id"]
    modules = profile.get("modules", DEFAULT_MODULES)
    metadata = profile.get("verification_metadata", DEFAULT_METADATA)
    if Path(metadata).name != metadata:
        parser.error("verification metadata must be a file name in the engine-runtime directory")
    repo, java = (
        args.engine_repo.resolve(strict=True),
        args.java_home.resolve(strict=True),
    )
    out, work = args.output.resolve(), args.work.resolve()
    if ":" in str(out):
        parser.error(
            "output path must not contain ':' because Java uses it as a module-path separator"
        )
    studio = Path(__file__).resolve().parents[2]
    if any(
        path == root or root in path.parents
        for path in (out, work)
        for root in (repo, studio)
    ):
        parser.error("output and work must be outside Engine and Studio repositories")
    if out == work or out in work.parents or work in out.parents:
        parser.error("output and work must be separate directories")
    if out.exists() or work.exists():
        parser.error("output and work must not already exist")
    try:
        require_jdk(java, profile)
    except ValueError as failure:
        parser.error(str(failure))
    if any(path.is_symlink() for path in java.rglob("*")):
        parser.error("JDK must not contain symbolic links")
    out.parent.mkdir(parents=True, exist_ok=True)
    work.mkdir(parents=True)
    archive = work / "source.tar"
    with archive.open("wb") as stream:
        subprocess.run(
            ["git", "-C", str(repo), "archive", "--format=tar", rev],
            stdout=stream,
            check=True,
        )
    if digest(archive) != archive_sha:
        raise SystemExit("source archive does not match reviewed pin")
    source = work / "source"
    source.mkdir()
    with tarfile.open(archive) as tar:
        tar.extractall(source, filter="data")
    wrapper = source / "engine/gradle/wrapper/gradle-wrapper.jar"
    if digest(wrapper) != profile["wrapper_jar_sha256"]:
        raise SystemExit("wrapper JAR does not match the candidate profile")
    properties = source / "engine/gradle/wrapper/gradle-wrapper.properties"
    with properties.open("a") as stream:
        stream.write(
            "\ndistributionSha256Sum=" + profile["gradle_distribution_sha256"] + "\n"
        )
    shutil.copy2(
        HERE / metadata,
        source / "engine/gradle/verification-metadata.xml",
    )
    gradle_home = work / "gradle-home"
    gradle_home.mkdir()
    engine = source / "engine"
    command, env = engine_build(source, java, modules, gradle_home, strict=True)
    with (work / "build.log").open("wb") as log:
        subprocess.run(
            command,
            cwd=engine,
            env=env,
            stdout=log,
            stderr=subprocess.STDOUT,
            check=True,
        )
    stage = Path(tempfile.mkdtemp(prefix="." + out.name + ".", dir=out.parent))
    try:
        names = stage_runtime(stage, java, engine, modules)
        lib = stage / "lib"
        launcher = stage / "ae"
        if (
            inventory(lib) != profile["runtime_sha256"]
            or digest(launcher) != profile["launcher_sha256"]
        ):
            raise ValueError("build outputs differ from the candidate profile")
        version = subprocess.run(
            [str(java / "bin/java"), "-version"],
            env=env,
            capture_output=True,
            text=True,
            check=True,
        ).stderr.strip()
        manifest = {
            "status": "candidate, not a supported runtime",
            "profile_id": profile_id,
            "source_revision": rev,
            "source_archive_sha256": archive_sha,
            "build_command": command[2:],
            "jdk_home": str(java),
            "jdk_version": version,
            "jdk_files_sha256": inventory(java),
            "platform": {
                "system": platform.system(),
                "release": platform.mac_ver()[0]
                if platform.system() == "Darwin"
                else platform.release(),
                "kernel_release": platform.release(),
                "machine": platform.machine(),
            },
            "launch": {
                "java": "jdk/bin/java",
                "module_path": ["lib/" + n for n in names],
                "main": MAIN,
                "argv_template": [
                    "<runtime>/jdk/bin/java",
                    "<plan only: -Xmx${AE_PLAN_MAX_HEAP:-6g}>",
                    "<solve only: --enable-native-access=org.assemblyengine.cli>",
                    "-p",
                    "<ordered absolute module path>",
                    "-m",
                    MAIN,
                    "<ae arguments>",
                ],
            },
            **runtime_hashes(stage),
            "gradle_home_sha256": inventory(gradle_home),
            "build_log_sha256": digest(work / "build.log"),
        }
        (stage / "candidate.json").write_text(
            json.dumps(manifest, indent=2, sort_keys=True) + "\n"
        )
        if out.exists():
            raise FileExistsError(out)
        os.rename(stage, out)
    finally:
        if stage.exists():
            shutil.rmtree(stage)
    print("Candidate installed at", out)
    print("Build evidence at", work)


if __name__ == "__main__":
    main()
