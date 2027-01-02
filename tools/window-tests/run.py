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

Ctrl+C, SIGTERM and the limit of a run (--limit MINUTES) also end what the run started inside the
machine. A run ended at its limit leaves the threads of its Java processes in
build/window-tests/thread-dump.txt.
"""

import argparse
import contextlib
import fcntl
import hashlib
import os
import pathlib
import secrets
import shlex
import shutil
import signal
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
# A full set of screenshots takes most of an hour in the machine, and a first run also downloads
# Gradle and compiles, so this leaves half as much again.
LIMIT_MINUTES = 90
# Seconds for the steps of ending a run, so that a machine that stopped answering cannot hold the
# lock for ever.
DUMP_TIMEOUT = 60
END_TIMEOUT = 30
# Seconds for bringing the results back. A full set of images is large, so only a machine that
# stopped sending should reach it.
FETCH_TIMEOUT = 600
# Copies of this script in other checkouts take one lock, in the temporary folder that they are run
# with: the user's own, which TMPDIR does not move when asked for by this number
# (_CS_DARWIN_USER_TEMP_DIR), or /private/tmp.
OLD_LOCK_FOLDERS = [pathlib.Path(os.confstr(65537)), pathlib.Path("/private/tmp")]
# Marks what this run starts in the machine, so that it can be ended without touching anything else.
RUN = secrets.token_hex(16)


class Stopped(BaseException):
    """A signal asked the run to end."""

    def __init__(self, signum):
        super().__init__(signum)
        self.signum = signum


class PastLimit(BaseException):
    """The run took longer than its limit."""


class Stops:
    """Turns the first signal, or the limit's alarm, into an exception. Later ones are only noted,
    so that none of them leaves the ending of the run half done."""

    def __init__(self):
        self.held = False
        self.signum = None

    def __call__(self, signum, frame):
        if signum != signal.SIGALRM:
            self.signum = signum
        if self.held:
            if signum != signal.SIGALRM:
                # print() is not safe here: the signal may have arrived inside another print().
                with contextlib.suppress(OSError):
                    os.write(2, b"Ending the run in the test machine first. Please wait.\n")
            return
        self.held = True
        raise PastLimit if signum == signal.SIGALRM else Stopped(signum)

    def hold(self):
        """Called before a run is ended. From then on only the timeouts of each step apply."""
        self.held = True
        signal.setitimer(signal.ITIMER_REAL, 0)


stops = Stops()


def say(message):
    """Prints while a run is being ended. A closed terminal or pipe must not stop the ending."""
    with contextlib.suppress(OSError):
        print(message, flush=True)


def tart(*arguments, **options):
    # Tart may otherwise delete cached images, which can belong to other work, to make room.
    environment = dict(os.environ, TART_NO_AUTO_PRUNE="1")
    return subprocess.run(["tart", *arguments], env=environment, **options)


def shell(script, **options):
    return tart("exec", "-i", MACHINE, "/bin/zsh", "-c", "set -e\n" + script, **options)


def guest(script, **options):
    """Runs a script as part of this run. What it starts inherits the variable. ps does not show the
    environment of the shell itself, so the shell carries the mark as an argument too."""
    mark = f": studio-window-run={RUN} ;\nexport STUDIO_WINDOW_RUN={RUN}\n"
    return shell(mark + script, **options)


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
        try:
            if shows_windows():
                return process
        except (Stopped, PastLimit):
            stop(process)
            raise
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
    try:
        while time.monotonic() < deadline:
            if process.poll() is not None:
                sys.exit(f"The test machine stopped while starting:\n{log.read_text()}")
            # The agent runs in the logged-in session, so an answer means there is a desktop too.
            if answers():
                return process
            time.sleep(2)
    except (Stopped, PastLimit):
        stop(process)
        raise
    stop(process)
    sys.exit("The test machine did not answer within 4 minutes.")


def stop(process):
    # Tart's own stop can cut the machine off before macOS has written its files, which loses what
    # the run installed or built. The image lets its user shut down without a password.
    # A session of its own keeps a second Ctrl+C in the terminal away from these commands.
    options = {"capture_output": True, "start_new_session": True}
    with contextlib.suppress(subprocess.TimeoutExpired):
        tart(
            "exec", MACHINE, "/bin/sh", "-c", "sync; sudo -n /sbin/shutdown -h now",
            timeout=END_TIMEOUT, **options,
        )
    try:
        process.wait(90)
    except subprocess.TimeoutExpired:
        say("The test machine did not shut down by itself. Stopping it.")
        with contextlib.suppress(subprocess.TimeoutExpired):
            tart("stop", MACHINE, timeout=2 * END_TIMEOUT, **options)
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
        stops.hold()
        end_run()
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
              # A stopped sending can list a name that is a folder by now, or lies under a file.
              comm -23 sent.txt new.txt | (cd tree; while IFS= read -r gone; do
                if [ -f "$gone" ] || [ -L "$gone" ]; then rm -f -- "$gone"; fi
              done)
            fi
            # Unpacking can be stopped halfway. Listing the new files first lets a later run remove
            # them, even if they have left the checkout by then.
            touch sent.txt
            sort -u sent.txt new.txt > both.txt
            mv both.txt sent.txt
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
        # A world has a world.lock beside its world.ae, where an older site folder has an ae.lock.
        world = (fixture / "world.ae").is_file() and (fixture / "world.lock").is_file()
        if world or (fixture / "ae.lock").is_file():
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


def clear_results():
    if RESULTS.exists():
        shutil.rmtree(RESULTS)
    RESULTS.mkdir(parents=True)


def fetch(folder):
    clear_results()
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
            timeout=FETCH_TIMEOUT,
        )
        archive.seek(0)
        with tarfile.open(fileobj=archive) as tar:
            tar.extractall(RESULTS, filter="data")


# Picks the processes of one run out of `ps -axEww -o pid= -o ppid= -o stat= -o command=`, which
# shows the environment after the command. `seen` holds the processes found earlier, so that one
# which lost its parent is still followed.
RUN_PROCESSES = r'''
BEGIN { split(seen, earlier, " "); for (i in earlier) was[earlier[i]] = 1 }
{
  # A zombie has ended. The idle daemons stay for the next run, whichever run started them.
  if ($3 ~ /^Z/) next
  if ($0 ~ /org[.]gradle[.]launcher[.]daemon[.]bootstrap[.]GradleDaemon/) next
  if ($0 ~ /org[.]jetbrains[.]kotlin[.]daemon[.]KotlinCompileDaemon/) next
  if ($0 ~ /GradleWorkerMain .?Gradle Worker Daemon/) next
  listed[++count] = $1
  parent[$1] = $2
  if ($1 in was) ours[$1] = 1
  shell = $4 ~ /(^|\/)zsh$/
  java = $4 ~ /(^|\/)java$/
  wrapper = worker = client = child = 0
  for (i = 4; i <= NF; ++i) {
    if ($i == "STUDIO_WINDOW_RUN=" token) ours[$1] = 1
    if (shell && $i == "studio-window-run=" token) ours[$1] = 1
    if ($i == "-jar" && $(i+1) ~ /(^|\/)gradle-wrapper[.]jar$/) wrapper = 1
    if ($i == "worker.org.gradle.process.internal.worker.GradleWorkerMain" ||
        $i == "org.assemblyengine.studio.capture.WorkspaceCapture" ||
        $i == "org.assemblyengine.studio.capture.Walkthroughs") worker = 1
    if ($i == "-PstudioWindowRun=" token) client = 1
    if ($i == "-Dstudio.windowRun=" token) child = 1
  }
  if (java && ((wrapper && client) || (worker && child))) ours[$1] = 1
}
END {
  # And whatever those started, whether or not it kept a mark.
  do {
    more = 0
    for (pid in parent) if (!(pid in ours) && (parent[pid] in ours)) { ours[pid] = 1; more = 1 }
  } while (more)
  for (i = 1; i <= count; ++i) if (listed[i] in ours) print listed[i]
}
'''


def among_processes(script):
    # A script in the machine that can ask `ours` for the processes of this run. Its shell is not
    # marked, so it never finds itself.
    return f'''
set -o pipefail
seen=
ours() {{
  /bin/ps -axEww -o pid= -o ppid= -o stat= -o command= |
    /usr/bin/awk -v token={RUN} -v seen="$seen" '{RUN_PROCESSES}'
}}
{script}'''


def end_run():
    """Ends what this run started in the machine. Says so if that could not be done."""
    script = '''
for how in TERM TERM KILL KILL KILL; do
  found=($(ours))
  (( $#found )) || break
  seen="$seen $found"
  kill -$how $found 2>/dev/null || true
  sleep 1
done
left=($(ours))
if (( $#left )); then
  /bin/ps -ww -o pid= -o command= -p ${(j:,:)left} | cut -c1-200
  exit 3
fi
ended=(${(u)=seen})
echo $#ended
'''
    try:
        reply = shell(
            among_processes(script),
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            timeout=END_TIMEOUT,
            start_new_session=True,
        )
    except subprocess.TimeoutExpired:
        problem = f"The test machine did not answer within {END_TIMEOUT} seconds."
    else:
        if reply.returncode == 0:
            if reply.stdout.strip() != "0":
                say("Ended what this run still had running in the test machine.")
            return
        if reply.returncode == 3:
            problem = f"These processes of this run would not end:\n{reply.stdout.rstrip()}"
        else:
            problem = f"The test machine could not be asked: {reply.stderr.strip()}"
    say(
        f"{problem}\n"
        "The Gradle client or test processes of this run may still be running in the machine.\n"
        f"Look with: tart exec {MACHINE} /bin/ps -axEww -o pid= -o command= | grep {RUN}"
    )


def save_dump(path):
    """Writes the threads of this run's Java processes to `path`. Returns whether it has the threads
    of at least one process and of every one that was asked."""
    script = f'''
pids=($(ours))
dumped=
failed=0
for pid in $pids; do
  if [[ $(/bin/ps -o comm= -p $pid) == *java ]]; then
    /bin/ps -ww -o pid= -o command= -p $pid | cut -c1-200
    "{JAVA}/bin/jstack" -l $pid 2>&1 || {{ echo "No thread dump of process $pid."; failed=1 }}
    dumped=yes
  fi
done
[[ -n $dumped ]] || {{ echo "This run had no Java process."; failed=1 }}
exit $failed
'''
    with path.open("wb") as output:
        try:
            reply = shell(
                among_processes(script),
                stdin=subprocess.DEVNULL,
                stdout=output,
                stderr=output,
                timeout=DUMP_TIMEOUT,
                start_new_session=True,
            )
        except subprocess.TimeoutExpired:
            return False
    return reply.returncode == 0


def report_past_limit(limit, started):
    passed = f"The run passed its limit of {limit:g} minutes (--limit MINUTES) and is being ended."
    if not started:
        say(f"{passed} The test machine was not ready, so there is no thread dump.")
        return
    # Nothing of an earlier run may lie beside the dump and pass for this one's.
    clear_results()
    path = RESULTS / "thread-dump.txt"
    complete = save_dump(path)
    what = "The thread dump is in" if complete else "The thread dump is incomplete. See"
    say(f"{passed} {what} {path.relative_to(ROOT)}.")


def run(tasks, limit):
    if not exists():
        sys.exit("There is no test machine yet. Create it with tools/window-tests/run.py --setup")
    # Each checkout or worktree has a folder of its own in the machine.
    folder = "studio-" + hashlib.sha256(str(ROOT).encode()).hexdigest()[:12]
    process = None
    started = ended = False
    signal.setitimer(signal.ITIMER_REAL, limit * 60)
    try:
        process = start()
        started = True
        send(folder)
        variables = send_inputs(folder)
        exports = "\n".join(f'export {key}="$HOME/{name}"' for key, name in variables.items())
        outputs = " ".join(shlex.quote(name) for name in OUTPUTS)
        script = f"""
            cd {folder}/tree
            # An image or report from an earlier run must not pass for one of this run.
            rm -rf {outputs}
            export JAVA_HOME="{JAVA}"
            {exports}
            # The machine has no graphics hardware, so the 3D view is drawn by the processor.
            export STUDIO_SOFTWARE_OPENGL=1
            ./gradlew -PstudioWindowRun={RUN} {shlex.join(tasks)}
            """
        result = guest(script, stdin=subprocess.DEVNULL).returncode
        # The limit is for the run. What follows has limits of its own and must not lose the result.
        signal.setitimer(signal.ITIMER_REAL, 0)
        # A tart exec that broke off leaves the tests running, and they would still be writing.
        end_run()
        try:
            fetch(folder)
        except subprocess.TimeoutExpired:
            say(
                f"The run ended with exit code {result}, but its results could not be fetched "
                f"within {FETCH_TIMEOUT} seconds."
            )
            return 1
        # Only now: a fetch that was stopped leaves its tar running in the machine.
        ended = True
    except PastLimit:
        report_past_limit(limit, started)
        return 124
    finally:
        stops.hold()
        if started and not ended:
            end_run()
        if process:
            stop(process)
    print(f"Reports and images: {RESULTS.relative_to(ROOT)}")
    return result


def lock_paths():
    folders = [pathlib.Path.home() / "Library/Caches", *OLD_LOCK_FOLDERS]
    return [folder / f"{MACHINE}.lock" for folder in folders]


@contextlib.contextmanager
def machine_lock():
    """Two runs in one machine would take the keyboard focus from each other. TMPDIR does not move
    the first lock. The others are there for older copies of this script, which take only one of
    them. Every run takes all in this order, so that no two runs can each hold one and wait for the
    other."""
    held = []
    waiting = False
    try:
        for path in lock_paths():
            path.parent.mkdir(parents=True, exist_ok=True)
            lock = open(path, "w")
            held.append(lock)
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                if not waiting:
                    print("Waiting for another run in the test machine.", flush=True)
                    waiting = True
                fcntl.flock(lock, fcntl.LOCK_EX)
        yield
    finally:
        for lock in held:
            lock.close()


def main():
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    parser.add_argument("--setup", action="store_true", help="create the test machine")
    parser.add_argument(
        "--limit",
        type=float,
        default=LIMIT_MINUTES,
        metavar="MINUTES",
        help="end a run that has had the machine for longer (default: %(default)s)",
    )
    options, tasks = parser.parse_known_args()
    if not options.limit > 0:
        parser.error("--limit needs a number of minutes above 0")
    if shutil.which("tart") is None:
        sys.exit("This needs Tart: brew install cirruslabs/cli/tart")
    signal.signal(signal.SIGALRM, stops)
    for signum in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
        # One that the caller ignores, as nohup does, stays ignored.
        if signal.getsignal(signum) != signal.SIG_IGN:
            signal.signal(signum, stops)
    try:
        with machine_lock():
            if options.setup:
                result = setup()
            else:
                result = run(tasks or [":app:shellScreenshots"], options.limit)
    except Stopped as stopped:
        return 128 + stopped.signum
    # A signal that arrived while a finished run was being ended still counts.
    return 128 + stops.signum if stops.signum else result


if __name__ == "__main__":
    sys.exit(main())
