"""Exercise the runner without a VM. A stand-in for tart runs the scripts meant for the machine on
this computer, against real processes and real signals."""

import fcntl
import os
import pathlib
import shutil
import signal
import subprocess
import sys
import tempfile
import textwrap
import time
import unittest
from unittest import mock

import run
from run import RUN_PROCESSES

TOOL = pathlib.Path(__file__).resolve().parent
JSTACK = shutil.which("jstack")


class ProcessFilterTest(unittest.TestCase):
    def picked(self, processes, seen=""):
        result = subprocess.run(
            ["awk", "-v", "token=abc", "-v", f"seen={seen}", RUN_PROCESSES],
            input=processes,
            capture_output=True,
            text=True,
            check=True,
        )
        return result.stdout.split()

    def test_only_our_client_and_workers(self):
        processes = """10 1 S /jdk/bin/java -jar /studio/gradle/wrapper/gradle-wrapper.jar -PstudioWindowRun=abc :app:test
11 1 S java -Dstudio.windowRun=abc worker.org.gradle.process.internal.worker.GradleWorkerMain
12 1 S java -Dstudio.windowRun=abc org.assemblyengine.studio.capture.WorkspaceCapture
13 1 S java -Dstudio.windowRun=abc org.assemblyengine.studio.capture.Walkthroughs
14 1 S java -jar /studio/gradle/wrapper/gradle-wrapper.jar -PstudioWindowRun=abcd :app:test
15 1 S java -jar /studio/gradle/wrapper/gradle-wrapper.jar :app:test
16 1 S java -Dstudio.windowRun=abcd worker.org.gradle.process.internal.worker.GradleWorkerMain
17 1 S java -Dstudio.windowRun=abc org.gradle.launcher.daemon.bootstrap.GradleDaemon
18 1 S java -jar unrelated.jar -PstudioWindowRun=abc
19 1 S sh -c java -jar gradle-wrapper.jar -PstudioWindowRun=abc
20 1 S java -jar gradle-wrapper.jar -Dstudio.windowRun=abc
21 1 S java -PstudioWindowRun=abc worker.org.gradle.process.internal.worker.GradleWorkerMain
"""
        self.assertEqual(["10", "11", "12", "13"], self.picked(processes))

    def test_marked_processes_and_what_they_started(self):
        processes = """30 1 S /bin/zsh -c set -e\\012: studio-window-run=abc ;\\012./gradlew
31 30 S /bin/sh ./gradlew
32 1 S /opt/ae serve STUDIO_WINDOW_RUN=abc
33 32 S /bin/sleep 5
34 33 S /bin/sleep 5
35 1 S /opt/ae serve STUDIO_WINDOW_RUN=abcd
36 35 S /bin/sleep 5
37 1 S grep studio-window-run=abc
38 1 Z (java) STUDIO_WINDOW_RUN=abc
"""
        self.assertEqual(["30", "31", "32", "33", "34"], self.picked(processes))

    def test_idle_daemons_stay(self):
        processes = """40 1 S /bin/zsh -c : studio-window-run=abc ;
41 40 S java org.gradle.launcher.daemon.bootstrap.GradleDaemon 9.8.1 STUDIO_WINDOW_RUN=abc
42 41 S java worker.org.gradle.process.internal.worker.GradleWorkerMain 'Gradle Worker Daemon 1' STUDIO_WINDOW_RUN=abc
43 41 S java org.jetbrains.kotlin.daemon.KotlinCompileDaemon STUDIO_WINDOW_RUN=abc
44 41 S /bin/sleep 5
45 41 S java worker.org.gradle.process.internal.worker.GradleWorkerMain 'Gradle Test Executor 2' STUDIO_WINDOW_RUN=abc
"""
        self.assertEqual(["40", "45"], self.picked(processes))

    def test_a_process_seen_before_is_followed_after_losing_its_parent(self):
        processes = """50 1 S /bin/sleep 5
51 50 S /bin/sleep 5
52 1 S /bin/sleep 5
"""
        self.assertEqual(["50", "51"], self.picked(processes, seen="50 99"))


# Stands for `tart`. The guest agent keeps a script running when its tart exec ends, so a script
# gets a session of its own. Nothing but zsh scripts is ever run on this computer.
STAND_IN = """
import os, pathlib, signal, subprocess, sys, time
home = pathlib.Path(os.environ["STAND_IN_HOME"])
verb, arguments = sys.argv[1], sys.argv[2:]
if verb == "run":
    (home / "machine.pid").write_text(str(os.getpid()))
    time.sleep(120)
if verb != "exec":
    sys.exit(0)
if arguments[0] == "-i":
    arguments = arguments[1:]
command = arguments[1:]
if command[0] == "/usr/bin/true":
    sys.exit(1 if (home / "booting").exists() else 0)
if command[0] == "/usr/bin/osascript":
    print(1)
if command[0] == "/bin/sh" and (home / "slow-stop").exists():
    (home / "stopping").touch()
    time.sleep(2)
if command[0] == "/bin/sh" and (home / "machine.pid").exists():
    os.kill(int((home / "machine.pid").read_text()), signal.SIGKILL)
if command[0] != "/bin/zsh":
    sys.exit(0)
script = command[2]
if "./gradlew" in script:
    (home / "exec.pid").write_text(str(os.getpid()))
if "tar xf new.tar -C tree" in script and (home / "hang-unpack").exists():
    command[2] = script.replace(
        "tar xf new.tar -C tree", 'tar xf new.tar -C tree; touch "$HOME/unpacked"; sleep 60'
    )
if "found=()" in script:
    def alive(name):
        pid = (home / f"{name}.pid").read_text()
        ps = ["/bin/ps", "-o", "stat=", "-p", pid]
        state = subprocess.run(ps, capture_output=True, text=True).stdout.strip()
        return state != "" and not state.startswith("Z")
    names = [name for name in ("worker", "child", "stubborn") if alive(name)]
    (home / "alive-at-fetch").write_text(" ".join(names))
    if (home / "slow-fetch").exists():
        seconds = (home / "slow-fetch").read_text()
        command[2] = script.replace(
            "found=()", f'sleep {seconds} & echo $! > "$HOME/fetch.pid"; wait\\nfound=()'
        )
if "for how in" in script:
    (home / "ending").touch()
    if (home / "unreachable").exists():
        sys.exit("Error: the machine is gone")
    if (home / "silent").exists():
        time.sleep(60)
    if (home / "slow").exists():
        time.sleep(2)
    if (home / "immortal").exists():
        command[2] = script.replace("for how in", "kill() { : }\\nfor how in")
guest = subprocess.Popen(
    command, cwd=home, start_new_session=True,
    env={"HOME": str(home), "PATH": os.environ["PATH"]},
)
sys.exit(guest.wait() & 255)
"""

# Stands for Gradle's client, with a daemon that outlives it and owns the processes of the test.
GRADLEW = """
import os, pathlib, subprocess, sys, time
home = pathlib.Path(os.environ["HOME"])
token = sys.argv[1].removeprefix("-PstudioWindowRun=")
results = pathlib.Path("build/test-results")
results.mkdir(parents=True, exist_ok=True)
(results / "run.txt").write_text("this run")

def start(name, *command):
    process = subprocess.Popen(
        command, start_new_session=True,
        stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
    )
    (home / f"{name}.pid").write_text(str(process.pid))
    # A later run in the same folder replaces the file above. The cleanup needs every process.
    with (home / "started").open("a") as started:
        started.write(f"{process.pid}\\n")

def python(name, code, *arguments):
    start(name, sys.executable, "-c", code, *arguments)

sleep = "import time; time.sleep(120)"
python("daemon", sleep, "org.gradle.launcher.daemon.bootstrap.GradleDaemon")
python("compiler", sleep, "worker.org.gradle.process.internal.worker.GradleWorkerMain",
       "Gradle Worker Daemon 1")
python("stubborn", "import signal, sys, time; signal.signal(signal.SIGTERM, signal.SIG_IGN); "
       "open(sys.argv[1], 'w').close(); time.sleep(120)", str(home / "stubborn.ready"))
python("worker", "import subprocess, sys, time; "
       "child = subprocess.Popen(['/bin/sleep', '120']); "
       "open(sys.argv[1], 'w').write(str(child.pid)); time.sleep(120)", str(home / "child.pid"))
if (home / "java.path").exists():
    start("java", (home / "java.path").read_text(), "-Dstudio.windowRun=" + token,
          str(home / "Hang.java"))
(home / "client.pid").write_text(str(os.getpid()))
wanted = [home / "stubborn.ready", home / "child.pid"]
while not all(path.exists() for path in wanted) or not (home / "child.pid").read_text():
    time.sleep(0.05)
time.sleep(0.2)
(home / "ready").touch()
while not (home / "finish").exists():
    time.sleep(0.05)
sys.exit(3)
"""

# Runs the real main() on a small checkout, with its locks and results kept in the test's folder.
DRIVER = """
import os, pathlib, sys
sys.path.insert(0, os.environ["TOOL"])
import run
folder = pathlib.Path(os.environ["FOLDER"])
run.ROOT = folder / "checkout"
run.RESULTS = run.ROOT / "build" / "window-tests"
run.OLD_LOCK_FOLDERS = [folder / "user-tmp", folder / "private-tmp"]
run.send_inputs = lambda name: {}
run.END_TIMEOUT = int(os.environ.get("END_TIMEOUT", run.END_TIMEOUT))
run.FETCH_TIMEOUT = int(os.environ.get("FETCH_TIMEOUT", run.FETCH_TIMEOUT))
run.JAVA = os.environ.get("MACHINE_JAVA", run.JAVA)
sys.exit(run.main())
"""


def running(pid):
    state = subprocess.run(
        ["/bin/ps", "-o", "stat=", "-p", str(pid)], capture_output=True, text=True
    ).stdout.strip()
    return state != "" and not state.startswith("Z")


class RunTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.folder = pathlib.Path(temporary.name).resolve()
        self.runs = []
        self.homes = []
        self.addCleanup(self.end_everything)
        bin_folder = self.folder / "bin"
        bin_folder.mkdir()
        self.script(bin_folder / "tart", STAND_IN)
        checkout = self.folder / "checkout"
        checkout.mkdir()
        self.script(checkout / "gradlew", GRADLEW)
        (checkout / ".gitignore").write_text("build/\n")
        subprocess.run(["git", "init", "-q"], cwd=checkout, check=True)
        (self.folder / "driver.py").write_text(DRIVER)
        self.path = f"{bin_folder}{os.pathsep}{os.environ['PATH']}"

    def script(self, path, text):
        path.write_text(f"#!{sys.executable}\n{textwrap.dedent(text)}")
        path.chmod(0o755)

    def home(self, name="machine"):
        home = self.folder / name
        home.mkdir(exist_ok=True)
        self.homes.append(home)
        return home

    def begin(self, home, *arguments, **variables):
        temporary = self.folder / f"tmp-{len(self.runs)}"
        temporary.mkdir()
        environment = dict(
            os.environ,
            PATH=self.path,
            HOME=str(self.folder / "user"),
            TMPDIR=str(temporary),
            TOOL=str(TOOL),
            FOLDER=str(self.folder),
            STUDIO_TEST_MACHINE="studio-window-tests",
            STAND_IN_HOME=str(home),
            PYTHONDONTWRITEBYTECODE="1",
            PYTHONUNBUFFERED="1",
            **variables,
        )
        output = self.folder / f"output-{len(self.runs)}.txt"
        with output.open("w") as log:
            process = subprocess.Popen(
                [sys.executable, str(self.folder / "driver.py"), *arguments],
                env=environment,
                stdout=log,
                stderr=log,
                # A group of its own, so that a signal can reach it as Ctrl+C in a terminal does.
                start_new_session=True,
                preexec_fn=lambda: signal.signal(signal.SIGINT, signal.SIG_DFL),
            )
        self.runs.append(process)
        process.output = output
        return process

    def end_everything(self):
        for process in self.runs:
            if process.poll() is None:
                os.killpg(process.pid, signal.SIGKILL)
                process.wait()
        for home in self.homes:
            started = home / "started"
            pids = started.read_text().split() if started.exists() else []
            for pid in pids + [file.read_text() for file in home.glob("*.pid")]:
                if pid and running(int(pid)):
                    os.kill(int(pid), signal.SIGKILL)

    def wait_for(self, condition, what):
        deadline = time.monotonic() + 30
        while not condition():
            if time.monotonic() > deadline:
                logs = "".join(run.output.read_text() for run in self.runs)
                self.fail(f"Timed out waiting for {what}. The runs said:\n{logs}")
            time.sleep(0.05)

    def finish(self, process, expected):
        code = process.wait(60)
        said = process.output.read_text()
        self.assertEqual(expected, code, said)
        return said

    def pid(self, home, name):
        return int((home / f"{name}.pid").read_text())

    def assert_ended(self, home, *names):
        for name in names:
            self.assertFalse(running(self.pid(home, name)), f"{name} is still running")

    def assert_running(self, home, *names):
        for name in names:
            self.assertTrue(running(self.pid(home, name)), f"{name} was ended")

    OURS = ("client", "worker", "child", "stubborn")
    IDLE = ("daemon", "compiler")

    def hanging(self, *arguments, **variables):
        home = self.home()
        process = self.begin(home, *arguments, **variables)
        self.wait_for((home / "ready").exists, "the test run")
        return home, process

    def test_a_finished_run_keeps_its_result_and_the_idle_daemons(self):
        home = self.home()
        (home / "finish").touch()
        said = self.finish(self.begin(home), 3)
        self.assert_ended(home, *self.OURS)
        self.assert_running(home, *self.IDLE)
        self.assertIn("Reports and images", said)

    def test_a_signal_ends_what_the_run_started(self):
        for signum in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP):
            with self.subTest(signal=signum.name):
                home, process = self.hanging()
                os.kill(process.pid, signum)
                self.finish(process, 128 + signum)
                self.assert_ended(home, *self.OURS)
                self.assert_running(home, *self.IDLE)
                for name in ("ready", "ending"):
                    (home / name).unlink()
                self.end_everything()

    def test_another_run_is_left_alone(self):
        environment = dict(os.environ, STUDIO_WINDOW_RUN="another")
        other = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(60)"], env=environment)
        self.addCleanup(other.wait)
        self.addCleanup(other.kill)
        home, process = self.hanging()
        os.kill(process.pid, signal.SIGINT)
        self.finish(process, 130)
        self.assertIsNone(other.poll())

    def test_a_broken_tart_exec_ends_what_the_run_started(self):
        home, process = self.hanging()
        os.kill(self.pid(home, "exec"), signal.SIGKILL)
        process.wait(60)
        self.assertNotEqual(0, process.returncode)
        self.assert_ended(home, *self.OURS)
        self.assert_running(home, *self.IDLE)

    def test_a_second_ctrl_c_does_not_cut_the_ending_short(self):
        home = self.home()
        (home / "slow").touch()
        process = self.begin(home)
        self.wait_for((home / "ready").exists, "the test run")
        os.killpg(process.pid, signal.SIGINT)
        self.wait_for((home / "ending").exists, "the ending")
        os.killpg(process.pid, signal.SIGINT)
        os.killpg(process.pid, signal.SIGTERM)
        # The signal that stopped the run names the result, not the ones that came after it.
        said = self.finish(process, 128 + signal.SIGINT)
        self.assertIn("Please wait", said)
        self.assertNotIn("may still be running", said)
        self.assert_ended(home, *self.OURS)

    def test_a_machine_that_cannot_be_asked_is_reported(self):
        home, process = self.hanging()
        (home / "unreachable").touch()
        os.kill(process.pid, signal.SIGINT)
        said = self.finish(process, 130)
        self.assertIn("the machine is gone", said)
        self.assertIn("may still be running", said)
        self.assertIn("Look with: tart exec studio-window-tests /bin/ps", said)
        self.assertNotIn("Ended what", said)

    def test_ending_has_a_time_limit(self):
        home, process = self.hanging(END_TIMEOUT="2")
        (home / "silent").touch()
        os.kill(process.pid, signal.SIGINT)
        said = self.finish(process, 130)
        self.assertIn("did not answer within 2 seconds", said)
        self.assertIn("may still be running", said)

    def test_processes_that_will_not_end_are_named(self):
        home, process = self.hanging()
        (home / "immortal").touch()
        os.kill(process.pid, signal.SIGINT)
        said = self.finish(process, 130)
        self.assertIn("would not end", said)
        self.assertIn(f"{self.pid(home, 'stubborn')} ", said)
        self.assertIn("may still be running", said)

    def begin_hanging_java(self, **variables):
        jdk = pathlib.Path(JSTACK).resolve().parents[1]
        home = self.home()
        (home / "java.path").write_text(str(jdk / "bin" / "java"))
        (home / "Hang.java").write_text(
            "class Hang { public static void main(String[] a) throws Exception {"
            " Thread.sleep(120000); } }\n"
        )
        variables.setdefault("MACHINE_JAVA", str(jdk))
        return home, self.begin(home, "--limit", "0.1", **variables)

    @unittest.skipUnless(JSTACK, "needs a JDK")
    def test_a_run_past_its_limit_leaves_a_thread_dump(self):
        old = self.folder / "checkout" / "build" / "window-tests"
        old.mkdir(parents=True)
        (old / "earlier.txt").write_text("an earlier run")
        home, process = self.begin_hanging_java()
        said = self.finish(process, 124)
        self.assertIn("limit of 0.1 minutes (--limit MINUTES)", said)
        self.assertIn("The thread dump is in build/window-tests/thread-dump.txt", said)
        self.assertIn("at Hang.main", (old / "thread-dump.txt").read_text())
        self.assertFalse((old / "earlier.txt").exists())
        self.assert_ended(home, *self.OURS, "java")
        self.assert_running(home, *self.IDLE)

    @unittest.skipUnless(JSTACK, "needs a JDK")
    def test_a_thread_dump_that_fails_is_not_called_complete(self):
        home, process = self.begin_hanging_java(MACHINE_JAVA=str(self.folder / "no-jdk"))
        said = self.finish(process, 124)
        self.assertIn("The thread dump is incomplete.", said)
        self.assert_ended(home, *self.OURS, "java")

    def test_a_limit_that_passes_while_the_machine_starts(self):
        home = self.home()
        (home / "booting").touch()
        said = self.finish(self.begin(home, "--limit", "0.02"), 124)
        self.assertIn("there is no thread dump", said)
        self.assert_ended(home, "machine")

    def test_a_limit_must_be_above_zero(self):
        said = self.finish(self.begin(self.home(), "--limit", "0"), 2)
        self.assertIn("above 0", said)

    def test_a_signal_during_setup_ends_what_it_started(self):
        home = self.home()
        java = self.folder / "jdk" / "bin"
        java.mkdir(parents=True)
        self.script(
            java / "java",
            """
            import os, pathlib, time
            (pathlib.Path(os.environ["HOME"]) / "java.pid").write_text(str(os.getpid()))
            time.sleep(120)
            """,
        )
        process = self.begin(home, "--setup", MACHINE_JAVA=str(java.parent))
        pid = home / "java.pid"
        self.wait_for(lambda: pid.exists() and pid.read_text(), "Java in the machine")
        os.kill(process.pid, signal.SIGINT)
        self.finish(process, 130)
        self.assert_ended(home, "java")

    def test_a_signal_while_the_machine_starts_stops_it(self):
        home = self.home()
        (home / "booting").touch()
        process = self.begin(home)
        self.wait_for((home / "machine.pid").exists, "the machine")
        time.sleep(0.5)
        os.kill(process.pid, signal.SIGINT)
        self.finish(process, 130)
        self.assert_ended(home, "machine")

    def stop_while_unpacking(self, home):
        (home / "hang-unpack").touch()
        process = self.begin(home)
        self.wait_for((home / "unpacked").exists, "the unpacking")
        os.kill(process.pid, signal.SIGINT)
        self.finish(process, 130)
        (home / "hang-unpack").unlink()
        (home / "unpacked").unlink()

    def test_a_stopped_sending_leaves_nothing_that_a_later_run_keeps(self):
        home = self.home()
        (home / "finish").touch()
        self.finish(self.begin(home), 3)
        branch = self.folder / "checkout" / "branch"
        branch.mkdir()
        (branch / "Gone.java").write_text("class Gone {}")
        self.stop_while_unpacking(home)
        [tree] = home.glob("studio-*/tree")
        self.assertTrue((tree / "branch" / "Gone.java").exists())
        shutil.rmtree(branch)
        self.finish(self.begin(home), 3)
        self.assertFalse((tree / "branch" / "Gone.java").exists())
        self.assertTrue((tree / "gradlew").exists())

    def test_a_name_that_changes_between_file_and_folder_can_still_be_sent(self):
        home = self.home()
        (home / "finish").touch()
        swap = self.folder / "checkout" / "swap"
        swap.write_text("a file")
        self.finish(self.begin(home), 3)
        swap.unlink()
        swap.mkdir()
        (swap / "Inner.java").write_text("class Inner {}")
        self.stop_while_unpacking(home)
        self.finish(self.begin(home), 3)
        shutil.rmtree(swap)
        swap.write_text("a file")
        self.stop_while_unpacking(home)
        self.finish(self.begin(home), 3)

    def test_the_run_is_ended_before_its_results_are_fetched(self):
        home = self.home()
        (home / "finish").touch()
        self.finish(self.begin(home), 3)
        self.assertEqual("", (home / "alive-at-fetch").read_text())

    def test_a_limit_that_passes_during_the_fetch_keeps_the_result(self):
        home = self.home()
        (home / "finish").touch()
        (home / "slow-fetch").write_text("7")
        said = self.finish(self.begin(home, "--limit", "0.1"), 3)
        self.assertIn("Reports and images", said)
        results = self.folder / "checkout" / "build" / "window-tests"
        self.assertEqual("this run", (results / "build/test-results/run.txt").read_text())

    def test_the_fetch_has_a_time_limit(self):
        home = self.home()
        (home / "finish").touch()
        (home / "slow-fetch").write_text("20")
        said = self.finish(self.begin(home, FETCH_TIMEOUT="2"), 1)
        self.assertIn("exit code 3, but its results could not be fetched within 2 seconds", said)
        self.assert_ended(home, "fetch")

    def test_a_signal_during_the_fetch_ends_it(self):
        home = self.home()
        (home / "finish").touch()
        (home / "slow-fetch").write_text("60")
        process = self.begin(home)
        pid = home / "fetch.pid"
        self.wait_for(lambda: pid.exists() and pid.read_text(), "the fetch")
        os.kill(process.pid, signal.SIGINT)
        self.finish(process, 130)
        self.assert_ended(home, "fetch")
        self.assert_running(home, *self.IDLE)

    def test_a_signal_while_a_finished_run_is_ended_names_the_result(self):
        home = self.home()
        # This run starts the machine, so its ending also shuts the machine down.
        for name in ("booting", "finish", "slow-stop"):
            (home / name).touch()
        process = self.begin(home)
        self.wait_for((home / "machine.pid").exists, "the machine")
        (home / "booting").unlink()
        self.wait_for((home / "stopping").exists, "the shutdown")
        os.kill(process.pid, signal.SIGINT)
        said = self.finish(process, 128 + signal.SIGINT)
        self.assertIn("Reports and images", said)

    def test_waiting_for_the_lock_does_not_count_against_the_limit(self):
        home = self.home()
        (home / "finish").touch()
        (self.folder / "private-tmp").mkdir()
        with (self.folder / "private-tmp" / "studio-window-tests.lock").open("w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            process = self.begin(home, "--limit", "0.1")
            self.wait_for(lambda: "Waiting" in process.output.read_text(), "it to wait")
            time.sleep(7)
        self.finish(process, 3)

    def test_runs_with_different_temporary_folders_take_turns(self):
        first_home, second_home = self.home("first"), self.home("second")
        first = self.begin(first_home)
        self.wait_for((first_home / "ready").exists, "the first run")
        # With the older locks out of the way, only the fixed one can hold the second run back.
        for name in ("user-tmp", "private-tmp"):
            (self.folder / name / "studio-window-tests.lock").unlink()
        second = self.begin(second_home)
        self.wait_for(lambda: "Waiting" in second.output.read_text(), "the second run to wait")
        self.assertFalse((second_home / "client.pid").exists())
        (first_home / "finish").touch()
        (second_home / "finish").touch()
        self.finish(first, 3)
        self.finish(second, 3)

    def test_the_next_run_gets_the_machine_only_after_the_ending(self):
        first_home, first = self.hanging()
        (first_home / "slow").touch()
        second_home = self.home("second")
        second = self.begin(second_home)
        self.wait_for(lambda: "Waiting" in second.output.read_text(), "the second run to wait")
        os.kill(first.pid, signal.SIGINT)
        self.wait_for((second_home / "client.pid").exists, "the second run")
        self.assert_ended(first_home, *self.OURS)
        (second_home / "finish").touch()
        self.finish(second, 3)

    def test_waits_for_a_run_that_holds_only_an_older_lock(self):
        for name in ("user-tmp", "private-tmp"):
            with self.subTest(folder=name):
                home = self.home(f"beside-{name}")
                (home / "finish").touch()
                (self.folder / name).mkdir(exist_ok=True)
                with (self.folder / name / "studio-window-tests.lock").open("w") as lock:
                    fcntl.flock(lock, fcntl.LOCK_EX)
                    process = self.begin(home)
                    self.wait_for(lambda: "Waiting" in process.output.read_text(), "it to wait")
                    self.assertFalse((home / "client.pid").exists())
                self.finish(process, 3)

    def test_the_locks_do_not_move_with_the_temporary_folder(self):
        user = self.folder / "user"
        environment = dict(
            os.environ,
            HOME=str(user),
            TMPDIR=str(self.folder),
            STUDIO_TEST_MACHINE="studio-window-tests",
        )
        paths = subprocess.run(
            [sys.executable, "-B", "-c", "import run; print(*run.lock_paths(), sep=chr(10))"],
            cwd=TOOL,
            env=environment,
            capture_output=True,
            text=True,
            check=True,
        ).stdout.split("\n")
        own = subprocess.run(
            ["getconf", "DARWIN_USER_TEMP_DIR"], capture_output=True, text=True, check=True
        ).stdout.strip()
        folders = [user / "Library/Caches", pathlib.Path(own), pathlib.Path("/private/tmp")]
        self.assertEqual([str(folder / "studio-window-tests.lock") for folder in folders], paths[:-1])


class FixtureTest(unittest.TestCase):
    def found(self, *files):
        """What run.earthworks() answers beside a sibling fixture that holds `files`."""
        with tempfile.TemporaryDirectory() as folder:
            checkouts = pathlib.Path(folder)
            fixture = checkouts / "assembly-earthworks" / "build" / "fixture"
            fixture.mkdir(parents=True)
            for name in files:
                (fixture / name).touch()
            root = checkouts / "assembly-studio"
            git = subprocess.CompletedProcess([], 0, stdout=f"{root / '.git'}\n")
            with (
                mock.patch.object(run, "ROOT", root),
                mock.patch.object(run.subprocess, "run", return_value=git),
                mock.patch.dict(os.environ, {"AE_EARTHWORKS_FIXTURE": ""}),
            ):
                answer = run.earthworks()
            return None if answer is None else answer == fixture

    def test_a_site_folder_and_a_world_are_both_found(self):
        self.assertTrue(self.found("site.ae", "ae.lock"))
        self.assertTrue(self.found("world.ae", "world.lock"))

    def test_an_unfinished_world_is_not_found(self):
        self.assertIsNone(self.found())
        self.assertIsNone(self.found("world.ae"))
        self.assertIsNone(self.found("world.lock"))


if __name__ == "__main__":
    unittest.main()
