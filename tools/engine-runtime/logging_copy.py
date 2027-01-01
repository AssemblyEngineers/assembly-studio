#!/usr/bin/env python3
"""Check that Studio's copy of the Engine's logging code is the code of the pinned Engine commit.

The original is the Engine module `engine/logging`. update_pin.py writes the copy and, beside it,
the list of digests that this check reads. So the check needs no Engine checkout.
"""

import hashlib
import subprocess
import sys
from pathlib import Path

SOURCE_PIN = Path("tools/engine-runtime/runtime-revision")
DIGESTS = Path("tools/engine-runtime/logging-copy.sha256")
MODULE = "engine/logging/src/main"
JAVA = Path("app/src/main/java/org/assemblyengine/logging")
SERVICE = Path("app/src/main/resources/META-INF/services/org.slf4j.spi.SLF4JServiceProvider")
# Studio has no Java modules.
NOT_COPIED = {"java/module-info.java"}
ORIGIN = "Copied from engine/logging in assembly-engine by update_pin.py. Change the original."


def copied_files(repo, revision):
    """The copy of the module at this Engine commit, as Studio path and content."""
    def git(*args):
        return subprocess.run(["git", "--no-replace-objects", "-C", str(repo), *args],
                              capture_output=True, check=True).stdout

    names = git("ls-tree", "-r", "-z", "--name-only", f"{revision}:{MODULE}").decode().split("\0")
    copies = {}
    for name in sorted(set(filter(None, names)) - NOT_COPIED):
        path = Path("app/src/main") / name
        if path != SERVICE and (path.parent != JAVA or path.suffix != ".java"):
            raise ValueError(f"Studio has no place for the Engine's {MODULE}/{name}")
        comment = "//" if path.suffix == ".java" else "#"
        copies[path] = f"{comment} {ORIGIN}\n".encode() + git("cat-file", "blob",
                                                              f"{revision}:{MODULE}/{name}")
    return copies


def digest_list(revision, copies):
    lines = [f"{hashlib.sha256(content).hexdigest()}  {path.as_posix()}\n"
             for path, content in sorted(copies.items())]
    return f"# Engine {revision}\n" + "".join(lines)


def present_files(studio):
    """What Studio has now in the places of the copy, as Studio path and content."""
    # Only source counts, since a file manager may leave its own files in the folder.
    paths = [path for path in (studio / JAVA).rglob("*.java") if path.is_file()]
    if (studio / SERVICE).is_file():
        paths.append(studio / SERVICE)
    return {path.relative_to(studio): path.read_bytes() for path in paths}


def problem(studio):
    """Why the copy is not the pinned Engine's code, or None."""
    pin = (studio / SOURCE_PIN).read_text(encoding="utf-8").strip()
    digests = studio / DIGESTS
    listed = digests.read_text(encoding="utf-8").splitlines() if digests.is_file() else []
    present = digest_list(pin, present_files(studio)).splitlines()
    if listed == present:
        return None
    if listed[:1] != present[:1]:
        found = f"Studio is pinned to Engine {pin}, but {DIGESTS} is missing or for another commit."
    else:
        names = sorted({line.split("  ", 1)[-1] for line in set(listed) ^ set(present)})
        found = "These files differ from the Engine's logging code: " + ", ".join(names) + "."
    return (
        f"{found}\nFix the code in the Engine first. To restore the copy, run this from the root "
        "of Studio's repository:\n"
        "  python3 -B tools/engine-runtime/update_pin.py --engine-repo ../assembly-engine "
        f"--revision {pin} | git apply\n"
        "Name your own Engine checkout if it is in another folder."
    )


def main():
    found = problem(Path(__file__).resolve().parents[2])
    if found:
        sys.exit(found)


if __name__ == "__main__":
    main()
