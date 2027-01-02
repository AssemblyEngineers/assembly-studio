#!/usr/bin/env python3
"""Exercise the installed POSIX launcher with a headless, multi-JAR application."""

import os
import pathlib
import select
import shutil
import signal
import subprocess
import tempfile
import time
from contextlib import contextmanager, suppress

ROOT = pathlib.Path(__file__).resolve().parent.parent
MAIN = """\
package fixture;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
public final class Main {
    public static void main(String[] args) throws Exception {
        Path jar = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        System.out.println("READY " + ProcessHandle.current().pid());
        System.out.println(jar);
        if (System.in.read() == -1) throw new IllegalStateException("Missing release signal");
        System.out.println(version("fixture.Late"));
        System.out.println(version("fixture.Dependency"));
        try (InputStream resource = Main.class.getResourceAsStream("lazy.txt")) {
            if (resource == null) throw new IllegalStateException("Missing lazy resource");
            System.out.println(new String(resource.readAllBytes(), StandardCharsets.UTF_8));
        }
        System.out.println(Files.readString(jar.getParent().getParent().resolve("demo/sample.txt")));
        System.out.println(Path.of("").toAbsolutePath());
        System.out.println(String.join("|", args));
    }

    private static Object version(String type) throws ReflectiveOperationException {
        return Class.forName(type).getMethod("version").invoke(null);
    }
}
"""


def write(root, name, contents):
    file = root / name
    file.parent.mkdir(parents=True, exist_ok=True)
    file.write_text(contents, encoding="utf-8")
    return file


def fixture(root):
    for name in ("install-distribution.gradle.kts", "installed-launch.sh"):
        write(root, f"gradle/{name}", (ROOT / "gradle" / name).read_text(encoding="utf-8"))
    write(root, "settings.gradle.kts", 'rootProject.name = "assembly-studio"\ninclude("late")\n')
    write(root, "build.gradle.kts", """
plugins { application }
application { mainClass = "fixture.Main" }
dependencies { implementation(project(":late")) }
distributions.main { contents { from("sample.txt") { into("demo") } } }
apply(from = "gradle/install-distribution.gradle.kts")
""")
    write(root, "late/build.gradle.kts", "plugins { java }\n")
    write(root, "src/main/java/fixture/Main.java", MAIN)


def revision(root, value):
    for directory, name in (("", "Late"), ("late/", "Dependency")):
        write(root, f"{directory}src/main/java/fixture/{name}.java", f"""
package fixture;
public final class {name} {{
    public static String version() {{
        return "{value}";
    }}
}}
""")
    write(root, "src/main/resources/fixture/lazy.txt", value)
    write(root, "sample.txt", value)


def install(root, *, unchanged=False):
    result = subprocess.run(
        [str(ROOT / "gradlew"), "-p", str(root), "--offline", "--max-workers=2", "--console=plain",
         ":installDist", f"-PmacAppBundle={root / 'unused.app'}"],
        cwd=root, timeout=180, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    assert result.returncode == 0, result.stdout
    if unchanged:
        assert ":installDist UP-TO-DATE" in result.stdout, result.stdout


@contextmanager
def launch(root, cwd, **env):
    script = root / "build/install/assembly-studio/bin/assembly-studio"
    with subprocess.Popen(
        [str(script), "--site", "relative site", "literal 'argument'"],
        cwd=cwd, env=dict(os.environ, **env), stdin=subprocess.PIPE, stdout=subprocess.PIPE, bufsize=0,
        stderr=subprocess.STDOUT, start_new_session=True,
    ) as process:
        try:
            yield process
        finally:
            if process.poll() is None:
                with suppress(ProcessLookupError):
                    os.killpg(process.pid, signal.SIGKILL)


def read_line(process):
    assert select.select([process.stdout], [], [], 20)[0], "The JVM did not start"
    return process.stdout.readline().decode().rstrip("\n")


def ready(process):
    line = read_line(process)
    assert line == f"READY {process.pid}", line
    jar = pathlib.Path(read_line(process))
    assert jar.is_file(), jar
    return jar.parents[2]


def finish(process, cwd, revision):
    output, _ = process.communicate(b"\n", timeout=20)
    assert process.returncode == 0, output.decode()
    assert output.decode().splitlines() == [revision] * 4 + [
        str(cwd), "--site|relative site|literal 'argument'",
    ], output.decode()


def delayed_extraction(directory):
    ready_file = directory / "extracting"
    release = directory / "release"
    tar = write(directory, "tar", """#!/bin/sh
: > "$EXTRACTING"
while [ ! -f "$EXTRACTION_RELEASE" ]; do sleep 0.05; done
exec "$REAL_TAR" "$@"
""")
    tar.chmod(0o755)
    return ready_file, release, {
        "PATH": str(directory) + os.pathsep + os.environ["PATH"],
        "REAL_TAR": shutil.which("tar"),
        "EXTRACTING": str(ready_file),
        "EXTRACTION_RELEASE": str(release),
    }


def wait_for_file(file, process):
    deadline = time.monotonic() + 20
    while not file.is_file():
        assert process.poll() is None and time.monotonic() < deadline, "Archive extraction did not start"
        time.sleep(0.05)


def check_running_install(root, cwd, installed):
    first, second = "first version", "second version with different offsets"
    revision(root, first)
    install(root)
    jar = installed / "assembly-studio/lib/assembly-studio.jar"
    image = installed / ".assembly-studio.tar"
    unchanged_script = installed / "assembly-studio/bin/assembly-studio.bat"
    started, release, tar_env = delayed_extraction(root / "tar fixture")
    with jar.open("rb") as opened_jar, launch(root, cwd) as current, launch(root, cwd, **tar_env) as starting:
        run = ready(current)
        wait_for_file(started, starting)
        original = opened_jar.read()
        before = os.fstat(opened_jar.fileno())
        script_before = unchanged_script.stat()
        revision(root, second)
        install(root)
        after = jar.stat()
        assert before.st_ino != after.st_ino, "Gradle rewrote the open JAR"
        opened_jar.seek(0)
        assert original == opened_jar.read()
        script_after = unchanged_script.stat()
        assert script_before.st_ino == script_after.st_ino, "An unchanged launcher was replaced"
        assert script_before.st_mtime_ns == script_after.st_mtime_ns, "An unchanged launcher was rewritten"
        assert image.is_file()

        release.touch()
        pinned = ready(starting)
        assert run != pinned
        with launch(root, cwd) as fresh:
            fresh_run = ready(fresh)
            assert run.is_dir() and pinned.is_dir()
            finish(current, cwd, first)
            finish(starting, cwd, first)
            fresh.send_signal(signal.SIGINT)
            assert fresh.wait(timeout=20) == 128 + signal.SIGINT, "SIGINT did not reach Java"

    with launch(root, cwd) as fresh:
        ready(fresh)
        assert not any(path.exists() for path in (run, pinned, fresh_run))
        finish(fresh, cwd, second)
    install(root, unchanged=True)


def main():
    if os.name != "posix":
        print("SKIP the installed POSIX launcher requires a POSIX shell")
        return
    with tempfile.TemporaryDirectory(prefix="studio-install-distribution-") as temp:
        root = pathlib.Path(temp).resolve() / "fixture checkout"
        fixture(root)
        cwd = root.parent / "caller directory"
        cwd.mkdir()
        check_running_install(root, cwd, root / "build/install")
    print("PASS open JAR, pinned extraction, lazy classes and resource, SIGINT, cleanup, incremental install")


if __name__ == "__main__":
    main()
