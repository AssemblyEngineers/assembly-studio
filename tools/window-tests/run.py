#!/usr/bin/env python3
"""Runs Gradle tasks that open windows inside a hidden macOS virtual machine.

The machine has its own screen, pointer and keyboard focus, so nothing appears on this computer
and typing here cannot disturb a test. It gets copies of the files Git tracks or would add, the
pinned Engine runtime and the generated Earthworks fixture, and nothing else: no credentials,
settings or caches of the person who runs it.

    tools/window-tests/run.py --setup     create the machine once (a download of about 34 GB)
    tools/window-tests/run.py             run :app:shellScreenshots
    tools/window-tests/run.py screenshots -Pscenario=selected

Reports and images come back to build/window-tests, laid out as in the checkout.
"""

import argparse
import fcntl
import hashlib
import os
import pathlib
import secrets
import shlex
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time

ROOT = pathlib.Path(__file__).resolve().parents[2]
RESULTS = ROOT / "build" / "window-tests"
IMAGE = "ghcr.io/cirruslabs/macos-golden-gate-base:latest"
MACHINE = os.environ.get("STUDIO_TEST_MACHINE", "studio-window-tests")
# What a run leaves that a person wants to read. Missing folders are passed over.
OUTPUTS = [
    "app/build/screenshots",
    "app/build/reports/tests",
    "app/build/test-results",
    "build/reports/tests",
    "build/test-results",
    "build/screenshots",
    "build/screenshots-baseline",
]
JAVA = "$HOME/jdk-25/Contents/Home"
JAVA_URL = "https://api.adoptium.net/v3/binary/latest/25/ga/mac/aarch64/jdk/hotspot/normal/eclipse"


def tart(*arguments, **options):
    # Tart may otherwise delete cached images, which can belong to other work, to make room.
    environment = dict(os.environ, TART_NO_AUTO_PRUNE="1")
    return subprocess.run(["tart", *arguments], env=environment, **options)


def guest(script, **options):
    return tart("exec", "-i", MACHINE, "/bin/zsh", "-c", "set -e\n" + script, **options)


def exists():
    return tart("get", MACHINE, capture_output=True).returncode == 0


def answers():
    try:
        reply = tart("exec", MACHINE, "/usr/bin/true", capture_output=True, timeout=10)
    except subprocess.TimeoutExpired:
        return False
    return reply.returncode == 0


def shows_windows():
    """Whether a program in the machine can reach its screen. Now and then macOS starts without
    that working, and then every program that opens a window waits for ever."""
    count = 'ObjC.import("AppKit"); $.NSScreen.screens.count'
    try:
        reply = tart(
            "exec", MACHINE, "/usr/bin/osascript", "-l", "JavaScript", "-e", count,
            stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=45,
        )
    except subprocess.TimeoutExpired:
        return False
    return reply.returncode == 0 and reply.stdout.strip() not in ("", "0")


def start():
    """Starts the machine and checks its screen. Returns its process, or None if it already ran."""
    if answers():
        if not shows_windows():
            sys.exit(f"The test machine is running without a working screen. Run: tart stop {MACHINE}")
        return None
    for attempt in range(2):
        process = boot()
        if shows_windows():
            return process
        stop(process)
        if attempt == 0:
            print("The test machine started without a working screen. Restarting it.", flush=True)
    sys.exit("The test machine started twice without a working screen.")


def boot():
    """Starts the machine without a window on this computer and waits for it to answer."""
    log = pathlib.Path(tempfile.gettempdir()) / f"{MACHINE}.log"
    with log.open("w") as output:
        process = subprocess.Popen(
            ["tart", "run", "--no-graphics", "--no-audio", "--no-clipboard", MACHINE],
            stdin=subprocess.DEVNULL,
            stdout=output,
            stderr=output,
            start_new_session=True,
        )
    deadline = time.monotonic() + 240
    while time.monotonic() < deadline:
        if process.poll() is not None:
            sys.exit(f"The test machine stopped while starting:\n{log.read_text()}")
        # The agent runs in the logged-in session, so an answer means there is a desktop too.
        if answers():
            return process
        time.sleep(2)
    stop(process)
    sys.exit("The test machine did not answer within 4 minutes.")


def stop(process):
    # Tart's own stop can cut the machine off before macOS has written its files, which loses what
    # the run installed or built. The image lets its user shut down without a password.
    tart(
        "exec", MACHINE, "/bin/sh", "-c", "sync; sudo -n /sbin/shutdown -h now", capture_output=True
    )
    try:
        process.wait(90)
    except subprocess.TimeoutExpired:
        print("The test machine did not shut down by itself. Stopping it.", flush=True)
        tart("stop", MACHINE, capture_output=True)
        process.wait(60)


def setup():
    if exists():
        print(f"The test machine {MACHINE} exists. Checking its Java.")
    else:
        print(f"Downloading {IMAGE}, about 34 GB.", flush=True)
        tart("clone", IMAGE, MACHINE, check=True)
    if not answers():
        tart("set", MACHINE, "--cpu", "8", "--memory", "16384", "--display", "1920x1200", check=True)
    process = start()
    try:
        guest(
            f"""
            if [ ! -x "{JAVA}/bin/java" ]; then
              rm -rf "$HOME/jdk-25" "$HOME/jdk-25.part"
              mkdir "$HOME/jdk-25.part"
              curl -fsSL -o "$HOME/jdk.tar.gz" "{JAVA_URL}"
              tar xzf "$HOME/jdk.tar.gz" -C "$HOME/jdk-25.part" --strip-components 1
              rm "$HOME/jdk.tar.gz"
              mv "$HOME/jdk-25.part" "$HOME/jdk-25"
            fi
            "{JAVA}/bin/java" -version
            """,
            check=True,
        )
    finally:
        if process:
            stop(process)
    print("The test machine is ready.")


def checkout_files():
    listed = subprocess.run(
        ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
        cwd=ROOT,
        check=True,
        capture_output=True,
    ).stdout.decode()
    # A file deleted but not yet committed is still listed.
    return sorted({name for name in listed.split("\0") if name and os.path.lexists(ROOT / name)})


def send(folder):
    """Makes `folder` in the machine hold this checkout, keeping its build output for the next run."""
    names = checkout_files()
    with tempfile.TemporaryFile() as archive:
        with tarfile.open(fileobj=archive, mode="w") as tar:
            for name in names:
                tar.add(ROOT / name, arcname=name, recursive=False)
        archive.seek(0)
        guest(
            f"""
            mkdir -p {folder}/tree
            cd {folder}
            cat > new.tar
            tar tf new.tar | sort > new.txt
            # Files that left the checkout since the last run would still be compiled.
            if [ -f sent.txt ]; then
              comm -23 sent.txt new.txt | (cd tree; while IFS= read -r gone; do rm -f -- "$gone"; done)
            fi
            tar xf new.tar -C tree
            rm new.tar
            mv new.txt sent.txt
            """,
            stdin=archive,
            check=True,
        )


def runtime():
    """The installed Engine runtime this checkout is pinned to, or None."""
    chosen = os.environ.get("AE_EARTHWORKS_RUNTIME")
    if chosen:
        return pathlib.Path(chosen)
    revision = (ROOT / "tools/engine-runtime/runtime-revision").read_text().strip()
    installed = pathlib.Path.home() / ".config/assembly-studio/runtimes" / revision
    return installed if (installed / "ae").is_file() else None


def earthworks():
    """The generated Earthworks fixture, or None. A worktree uses the one beside the main checkout."""
    chosen = os.environ.get("AE_EARTHWORKS_FIXTURE")
    if chosen:
        return pathlib.Path(chosen)
    common = subprocess.run(
        ["git", "rev-parse", "--path-format=absolute", "--git-common-dir"],
        cwd=ROOT,
        check=True,
        capture_output=True,
        text=True,
    ).stdout.strip()
    for checkout in (ROOT, pathlib.Path(common).parent):
        fixture = checkout.parent / "assembly-earthworks" / "build" / "fixture"
        if (fixture / "ae.lock").is_file():
            return fixture
    return None


def send_inputs(folder):
    """Sends what the tests read from outside the checkout. Returns the variables that name it."""
    variables = {}
    engine = runtime()
    if engine is None:
        print("The pinned Engine runtime is not installed, so tests that need it will fail.")
    else:
        # A runtime never changes once installed, and is large, so it is sent once.
        name = f"runtimes/{engine.name}"
        if guest(f"[ -f {name}/.complete ]", stdin=subprocess.DEVNULL).returncode != 0:
            send_folder(engine, name)
            guest(f"touch {name}/.complete", stdin=subprocess.DEVNULL, check=True)
        variables["AE_EARTHWORKS_RUNTIME"] = variables["AE_TEST_RUNTIME"] = name
    fixture = earthworks()
    if fixture is None:
        print("The Earthworks fixture is not built, so tests that need it will fail.")
    else:
        name = f"{folder}/earthworks"
        send_folder(fixture, name)
        variables["AE_EARTHWORKS_FIXTURE"] = variables["STUDIO_NEXT_EARTHWORKS"] = name
    return variables


def send_folder(source, name):
    with tempfile.TemporaryFile() as archive:
        with tarfile.open(fileobj=archive, mode="w") as tar:
            tar.add(source, arcname=".")
        archive.seek(0)
        guest(f"rm -rf {name}; mkdir -p {name}; tar xf - -C {name}", stdin=archive, check=True)


def fetch(folder):
    if RESULTS.exists():
        shutil.rmtree(RESULTS)
    RESULTS.mkdir(parents=True)
    outputs = " ".join(shlex.quote(name) for name in OUTPUTS)
    with tempfile.TemporaryFile() as archive:
        guest(
            f"""
            cd {folder}/tree
            found=()
            for name in {outputs}; do [ -e "$name" ] && found+=("$name"); done
            if [ $#found -gt 0 ]; then tar cf - $found; else tar cf - -T /dev/null; fi
            """,
            stdin=subprocess.DEVNULL,
            stdout=archive,
            check=True,
        )
        archive.seek(0)
        with tarfile.open(fileobj=archive) as tar:
            tar.extractall(RESULTS, filter="data")


def interrupt_run(token):
    """Signal only the wrapper and worker JVMs carrying this run's unique argument."""
    guest(
        f"""
        targets() {{
          /bin/ps -axww -o pid= -o command= | /usr/bin/awk -v token={shlex.quote(token)} '
            {{
              wrapper = worker = client = child = 0
              for (i = 2; i <= NF; ++i) {{
                if ($i == "org.gradle.wrapper.GradleWrapperMain") wrapper = 1
                if ($i == "worker.org.gradle.process.internal.worker.GradleWorkerMain" ||
                    $i == "org.assemblyengine.studio.capture.WorkspaceCapture" ||
                    $i == "org.assemblyengine.studio.capture.Walkthroughs") worker = 1
                if ($i == "-PstudioWindowRun=" token) client = 1
                if ($i == "-Dstudio.windowRun=" token) child = 1
              }}
              if ((wrapper && client) || (worker && child)) print $1
            }}'
        }}
        for pid in $(targets); do kill -TERM "$pid" 2>/dev/null || true; done
        sleep 2
        for pid in $(targets); do kill -KILL "$pid" 2>/dev/null || true; done
        """,
        stdin=subprocess.DEVNULL,
        timeout=15,
        check=True,
    )


def run(tasks):
    if not exists():
        sys.exit("There is no test machine yet. Create it with tools/window-tests/run.py --setup")
    # Each checkout or worktree has a folder of its own in the machine.
    folder = "studio-" + hashlib.sha256(str(ROOT).encode()).hexdigest()[:12]
    process = start()
    try:
        send(folder)
        variables = send_inputs(folder)
        exports = "\n".join(f'export {key}="$HOME/{name}"' for key, name in variables.items())
        outputs = " ".join(shlex.quote(name) for name in OUTPUTS)
        token = secrets.token_hex(16)
        script = f"""
            cd {folder}/tree
            # An image or report from an earlier run must not pass for one of this run.
            rm -rf {outputs}
            export JAVA_HOME="{JAVA}"
            {exports}
            # The machine has no graphics hardware, so the 3D view is drawn by the processor.
            export STUDIO_SOFTWARE_OPENGL=1
            ./gradlew -PstudioWindowRun={token} {shlex.join(tasks)}
            """
        try:
            result = guest(script, stdin=subprocess.DEVNULL).returncode
        except KeyboardInterrupt:
            interrupt_run(token)
            raise
        fetch(folder)
    finally:
        if process:
            stop(process)
    print(f"Reports and images: {RESULTS.relative_to(ROOT)}")
    return result


def main():
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    parser.add_argument("--setup", action="store_true", help="create the test machine")
    options, tasks = parser.parse_known_args()
    if shutil.which("tart") is None:
        sys.exit("This needs Tart: brew install cirruslabs/cli/tart")
    # Two runs in one machine would take the keyboard focus from each other.
    with open(pathlib.Path(tempfile.gettempdir()) / f"{MACHINE}.lock", "w") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            print("Waiting for another run in the test machine.", flush=True)
            fcntl.flock(lock, fcntl.LOCK_EX)
        if options.setup:
            return setup()
        return run(tasks or [":app:shellScreenshots"])


if __name__ == "__main__":
    sys.exit(main())
