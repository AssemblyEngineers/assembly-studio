#!/usr/bin/env python3
"""Build the isolated component with the pinned runtime's JDK, then let ae write its lock."""

import argparse
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent


def _engine_runtime():
    # Loaded by path: this script is also named build.py, so `import build` would find itself.
    # No bytecode is written, so building the fixture leaves no cache in the checkout.
    path = ROOT / "tools/engine-runtime/build.py"
    spec = importlib.util.spec_from_file_location("engine_runtime_build", path)
    module = importlib.util.module_from_spec(spec)
    writes_bytecode = sys.dont_write_bytecode
    sys.dont_write_bytecode = True
    try:
        spec.loader.exec_module(module)
    finally:
        sys.dont_write_bytecode = writes_bytecode
    return module


ENGINE_RUNTIME = _engine_runtime()
RUNTIME_PROFILE = HERE / "runtime.json"
DEFAULT_RUNTIME = Path.home() / ".config/assembly-studio/runtimes" / json.loads(
    RUNTIME_PROFILE.read_text()
)["source_revision"]


def archive(entries):
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w", compression=zipfile.ZIP_STORED) as jar:
        for name, data in sorted(entries.items()):
            entry = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            jar.writestr(entry, data)
    return output.getvalue()


def classes(directory):
    return {p.relative_to(directory).as_posix(): p.read_bytes()
            for p in sorted(directory.rglob("*.class"))}


def require_hash(path, expected):
    actual = hashlib.sha256(path.read_bytes()).hexdigest()
    if actual != expected:
        raise ValueError(f"Not the pinned runtime: {path} has sha256 {actual}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runtime", type=Path,
                        default=Path(os.environ.get("AE_TEST_RUNTIME", DEFAULT_RUNTIME)))
    parser.add_argument("--site", type=Path, default=HERE / "site",
                        help="Destination site; defaults to the checked-in fixture")
    parser.add_argument("--world", action="store_true",
                        help="Write a new disposable world with assembly bay at --site")
    parser.add_argument("--library", type=Path, default=HERE / "library",
                        help="Pack this library into the disposable test component")
    parser.add_argument("--studio-api", type=Path,
                        default=ROOT / "studio-api/build/libs/studio-api-2.3.0.jar",
                        help="Compiled Studio API jar or class directory, never the app classpath")
    args = parser.parse_args()
    runtime = args.runtime.resolve()
    site = args.site.resolve()
    if args.world and site.exists():
        parser.error("--world needs a new destination")
    studio_api = args.studio_api.resolve()
    if not studio_api.exists():
        parser.error(f"Studio API not found: {studio_api}; run ./gradlew :studio-api:jar first")
    profile = json.loads(RUNTIME_PROFILE.read_text())
    require_hash(runtime / "ae", profile["launcher_sha256"])
    for name, digest in profile["runtime_sha256"].items():
        require_hash(runtime / "lib" / name, digest)
    # The JDK only compiles the fixture with --release, so any JDK of the pinned feature release
    # gives the same classes. The Engine JARs it compiles against are pinned by hash above.
    try:
        ENGINE_RUNTIME.require_jdk(runtime / "jdk", profile)
    except ValueError as failure:
        parser.error(str(failure))
    with tempfile.TemporaryDirectory(prefix="studio-test-extension-") as temporary:
        work = Path(temporary)
        for part, dependencies in (
            ("engine", [runtime / "lib/extension-api.jar"]),
            ("authoring", [runtime / "lib/authoring-api.jar", runtime / "lib/extension-api.jar"]),
            ("studio", [studio_api]),
        ):
            output = work / part
            output.mkdir()
            subprocess.run([
                str(runtime / "jdk/bin/javac"), "--release", "25", "-encoding", "UTF-8",
                "-Xlint:all", "-Werror", "-d", str(output), "-cp",
                os.pathsep.join(str(path) for path in dependencies),
                *(str(p) for p in sorted((HERE / part).rglob("*.java"))),
            ], check=True, timeout=120)
        entries = classes(work / "engine")
        entries["component.json"] = (HERE / "component.json").read_bytes()
        entries["META-INF/assembly/authoring.jar"] = archive(classes(work / "authoring"))
        entries["META-INF/assembly/studio.jar"] = archive(classes(work / "studio"))
        # A component's library is what it packs below META-INF/assembly/library/.
        for source in sorted(args.library.rglob("*")):
            if source.is_file():
                name = source.relative_to(args.library).as_posix()
                entries["META-INF/assembly/library/" + name] = source.read_bytes()
        component = work / "test-extension.jar"
        component.write_bytes(archive(entries))
        locked = work / "site"
        locked.mkdir()
        environment = {**os.environ, "AE_LOG": "off"}
        subprocess.run([str(runtime / "ae"), "world", "create", "test_site", "--assembly", "bay",
                        "--dimension", "minecraft:overworld", "--min", "0,0,0", "--max", "63,15,63",
                        "--json"], cwd=locked, env=environment, check=True, timeout=120)
        (locked / "world.ae").write_text(
            'world test_site { format = 2 language = 1 uses = ["fixture.test"] }\n')
        for source in sorted((HERE / "site").glob("*.ae")):
            if source.is_file() and source.name != "site.ae":
                shutil.copyfile(source, locked / "bay" / source.name)
        # ae add deliberately refuses changing an existing pin. Relock a fresh staging site and
        # publish its exact files only after the real command has accepted the new component.
        subprocess.run([str(runtime / "ae"), "component", "add", "--file", str(component)],
                       cwd=locked, env=environment, check=True, timeout=120)
        lock = json.loads((locked / "world.lock").read_text())
        digest = hashlib.sha256(component.read_bytes()).hexdigest()
        assert lock["components"]["fixture.test"] == "sha256:" + digest, lock
        stored = locked / ".ae-world/components" / (digest + ".jar")
        assert stored.read_bytes() == component.read_bytes()
        if args.world:
            shutil.copytree(locked, site)
            return
        # Offline tests read the original fixture layout and recordings.
        site.mkdir(parents=True, exist_ok=True)
        old_lock = site / "ae.lock"
        previous = json.loads(old_lock.read_text()) if old_lock.exists() else {"components": {}}
        if site != HERE / "site":
            for source in sorted((HERE / "site").glob("*.ae")):
                if source.is_file():
                    shutil.copyfile(source, site / source.name)
        components = site / ".ae/components"
        components.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(stored, components / stored.name)
        # ae stores the component's library in a folder named by its fingerprint.
        shutil.copytree(locked / ".ae-world/libraries", site / ".ae/libraries", dirs_exist_ok=True)
        shutil.copyfile(locked / "world.lock", old_lock)
        stale = previous.get("libraries", {}).get("fixture.test")
        if stale and stale != lock["libraries"]["fixture.test"]:
            shutil.rmtree(site / ".ae/libraries" / stale.removeprefix("sha256:"), ignore_errors=True)
        old = previous["components"].get("fixture.test")
        if old and old != "sha256:" + digest:
            # Only the previous fixture jar is obsolete, not other site components.
            (site / ".ae/components" / (old.removeprefix("sha256:") + ".jar")).unlink(missing_ok=True)
        print(f"Engine {profile['source_revision']}")
        print(f"Component sha256:{digest}")
        print(f"Studio sha256:{hashlib.sha256(entries['META-INF/assembly/studio.jar']).hexdigest()}")
        print(f"Site {site}")


if __name__ == "__main__":
    main()
