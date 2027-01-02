import json
import os
import re
import shutil
import threading
from pathlib import Path
import subprocess
import tempfile
import unittest
import zipfile

import build
import install

MODULES = ["cli", "engine"]


def git(repo, *args):
    return subprocess.run(
        ["git", "-C", str(repo), *args], check=True, capture_output=True, text=True,
        env={**os.environ, "GIT_CONFIG_GLOBAL": "/dev/null", "GIT_CONFIG_NOSYSTEM": "1"},
    ).stdout.strip()


def commit(repo, marker):
    (repo / "engine").mkdir(parents=True, exist_ok=True)
    (repo / "engine/marker").write_text(marker)
    git(repo, "add", "-A")
    git(repo, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "-m", marker)
    return git(repo, "rev-parse", "HEAD")


def fake_build(source, java, modules, log):
    """Writes jars that carry the exported marker, the way the Engine build would write jars."""
    log.write_text("fake build\n")
    marker = (source / "engine/marker").read_text()
    for module in modules:
        jar = source / "engine" / module / "build/libs" / (module + ".jar")
        jar.parent.mkdir(parents=True)
        with zipfile.ZipFile(jar, "w") as z:
            z.writestr("marker", marker)
    extra = source / "engine/cli/build/library-jars"
    extra.mkdir(parents=True)
    (extra / "picocli.jar").write_bytes(b"picocli")
    host = source / "engine/cli/build/test-host"
    host.mkdir()
    (host / "host.jar").write_bytes(b"host")
    return True


class InstallTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="studio-install-")
        self.addCleanup(temporary.cleanup)
        self.temp = Path(temporary.name).resolve()
        self.runtimes = self.temp / "home/.config/assembly-studio/runtimes"
        self.work = self.temp / "work"
        self.java = self.temp / "jdk"
        (self.java / "bin").mkdir(parents=True)
        (self.java / "release").write_text('JAVA_VERSION="25.0.1"\n')
        (self.java / "bin/javac").write_text("")
        (self.java / "bin/javac").chmod(0o755)
        java = self.java / "bin/java"
        java.write_text('#!/bin/sh\nprintf "%s\\n" "$@"\n')
        java.chmod(0o755)
        self.repo = self.temp / "assembly-engine"
        self.repo.mkdir()
        git(self.repo, "init", "-q")
        self.revision = commit(self.repo, "pinned")
        self.builds = 0
        self.lines = []

    def folders(self):
        """The folders in the runtimes folder, which is all discovery looks at."""
        return sorted(p.name for p in self.runtimes.iterdir() if p.is_dir())

    def build(self, source, java, modules, log):
        self.builds += 1
        return fake_build(source, java, modules, log)

    def install(self, revision=None, build_engine=None, repo=None, java="default"):
        return install.install(
            self.runtimes, repo or self.repo, self.java if java == "default" else java,
            self.work, revision or self.revision, MODULES,
            build_engine=build_engine or self.build, say=self.lines.append)

    def failure(self, **kwargs):
        with self.assertRaises(install.InstallError) as raised:
            self.install(**kwargs)
        return str(raised.exception)

    def test_installs_a_folder_discovery_accepts(self):
        target = self.install()
        self.assertEqual(target, self.runtimes / self.revision)
        self.assertEqual(self.folders(), [self.revision])
        self.assertEqual(sorted(p.name for p in target.iterdir()),
                         [install.MARKER, "ae", "jdk", "lib", "test-host"])
        self.assertEqual((target / "test-host/host.jar").read_bytes(), b"host")
        self.assertEqual(json.loads((target / install.MARKER).read_text()),
                         {"revision": self.revision,
                          "jars": ["cli.jar", "engine.jar", "picocli.jar"],
                          "runtime_sha256": build.inventory(target / "lib"),
                          "launcher_sha256": build.digest(target / "ae")})
        self.assertTrue(install.installed(target, self.revision, MODULES))
        # A library jar is part of the engine too.
        (target / "lib/picocli.jar").unlink()
        self.assertFalse(install.installed(target, self.revision, MODULES))
        (target / "lib/picocli.jar").write_bytes(b"picocli")
        self.assertEqual(sorted(p.name for p in (target / "lib").iterdir()),
                         ["cli.jar", "engine.jar", "picocli.jar"])
        # The launcher is the strict builder's, with its module order, and runs the copied JDK.
        expected = self.temp / "expected-ae"
        build._write_launcher(expected, ["cli.jar", "engine.jar", "picocli.jar"])
        self.assertEqual((target / "ae").read_text(), expected.read_text())
        out = subprocess.run([target / "ae", "--help"], env={"PATH": "/usr/bin:/bin", "AE_LOG": "off"},
                             capture_output=True, text=True, check=True).stdout.split("\n")
        lib = target / "lib"
        self.assertEqual(out[:4], ["-p", f"{lib}/cli.jar:{lib}/engine.jar:{lib}/picocli.jar",
                                   "-m", build.MAIN])
        # The JDK is a copy, so the installed engine outlives the machine's JDK.
        self.assertFalse((target / "jdk").is_symlink())
        (self.java / "bin/java").unlink()
        self.assertTrue((target / "jdk/bin/java").is_file())

    def test_a_changed_library_or_launcher_is_not_reused(self):
        target = self.install()
        for relative in ("lib/engine.jar", "lib/picocli.jar", "ae"):
            with self.subTest(relative=relative):
                path = target / relative
                original = path.read_bytes()
                path.write_bytes(original + b"changed")
                self.assertFalse(install.installed(target, self.revision, MODULES))
                path.write_bytes(original)
                self.assertTrue(install.installed(target, self.revision, MODULES))

    def test_the_pack_follows_the_exported_revision_and_stays_off_the_module_path(self):
        relative = Path("packs/vanilla-1.20.1/vanilla-1.20.1.jar")
        source = self.repo / "engine" / relative
        source.parent.mkdir(parents=True)
        source.write_bytes(b"pinned physics")
        revision = commit(self.repo, "with pack")
        source.write_bytes(b"local changes")
        target = self.install(revision=revision)
        self.assertEqual((target / relative).read_bytes(), b"pinned physics")
        self.assertNotIn("vanilla", (target / "ae").read_text())
        self.assertTrue(install.installed(target, revision, MODULES))
        (target / relative).write_bytes(b"changed")
        self.assertFalse(install.installed(target, revision, MODULES))

    def test_an_installed_revision_is_left_alone(self):
        target = self.install()
        stamp = (target / "ae").stat().st_mtime_ns
        self.install(build_engine=lambda *a: self.fail("built again"), java=None)
        self.assertEqual(self.builds, 1)
        self.assertEqual((target / "ae").stat().st_mtime_ns, stamp)
        self.assertIn(f"Engine {self.revision[:9]} is installed at {target}.", self.lines)

    def test_a_folder_without_a_runnable_engine_is_not_taken_as_installed(self):
        (self.runtimes / self.revision).mkdir(parents=True)
        target = self.install()
        self.assertEqual(self.builds, 1)
        self.assertTrue(os.access(target / "ae", os.X_OK))

    def test_builds_the_pinned_revision_not_the_working_tree(self):
        later = commit(self.repo, "later")
        (self.repo / "engine/marker").write_text("uncommitted")
        self.assertNotEqual(later, self.revision)
        target = self.install()
        with zipfile.ZipFile(target / "lib/engine.jar") as z:
            self.assertEqual(z.read("marker"), b"pinned")

    def test_a_failure_while_staging_leaves_nothing_installed(self):
        # A broken link in the JDK fails the copy once the stage already has files in it.
        (self.java / "lib").mkdir()
        (self.java / "lib/gone").symlink_to(self.temp / "nothing")
        message = self.failure()
        self.assertTrue(message.startswith(f"Could not copy {self.java / 'lib/gone'} into the "
                                           "engine folder: "), message)
        self.assertNotIn("\n", message)
        self.assertEqual(self.folders(), [])

    def test_a_jar_the_build_did_not_make_is_named(self):
        def short(source, java, modules, log):
            fake_build(source, java, modules, log)
            (source / "engine/engine/build/libs/engine.jar").unlink()
            return True
        message = self.failure(build_engine=short)
        self.assertRegex(message, r"^The Engine build did not make engine\.jar; see .*build\.log\.$")
        self.assertEqual(self.folders(), [])

    def test_an_engine_without_the_test_host_is_installed_and_says_so(self):
        def without(source, java, modules, log):
            fake_build(source, java, modules, log)
            shutil.rmtree(source / "engine/cli/build/test-host")
            return True
        said = []
        target = install.install(self.runtimes, self.repo, self.java, self.work, self.revision,
                                 MODULES, build_engine=without, say=said.append)
        self.assertTrue(install.installed(target, self.revision, MODULES))
        self.assertFalse((target / "test-host").exists())
        self.assertEqual(len([line for line in said if "C compiler" in line]), 1)

    def test_two_jars_with_one_name_are_one_line(self):
        def duplicate(source, java, modules, log):
            fake_build(source, java, modules, log)
            (source / "engine/cli/build/library-jars/engine.jar").write_bytes(b"again")
            return True
        message = self.failure(build_engine=duplicate)
        self.assertRegex(message, r"^Could not fill the engine folder .*: "
                                  r"duplicate runtime jar name: engine\.jar$")
        self.assertEqual(self.folders(), [])

    def test_a_runtimes_folder_or_lock_it_cannot_write_is_one_line(self):
        self.runtimes.mkdir(parents=True)
        lock = self.runtimes / (".install-" + self.revision + ".lock")
        lock.write_text("")
        lock.chmod(0o444)
        self.assertEqual(self.failure(), f"Could not write in the runtimes folder {self.runtimes}: "
                                         "Permission denied.")
        lock.chmod(0o644)
        lock.unlink()
        self.runtimes.chmod(0o555)
        self.addCleanup(self.runtimes.chmod, 0o755)
        self.assertEqual(self.failure(), f"Could not write in the runtimes folder {self.runtimes}: "
                                         "Permission denied.")
        self.assertEqual(self.builds, 0)

    def whole_engine(self, name=None, text=""):
        """A folder with a launcher, JDK and every module jar, and the named file."""
        target = self.runtimes / self.revision
        (target / "jdk/bin").mkdir(parents=True)
        for tool in ("java", "javac"):
            path = target / "jdk/bin" / tool
            path.write_text("")
            path.chmod(0o755)
        (target / "lib").mkdir()
        for module in MODULES:
            (target / "lib" / (module + ".jar")).write_text("")
        (target / "ae").write_text("#!/bin/sh\n")
        (target / "ae").chmod(0o755)
        if name:
            (target / name).write_text(text)
        return target

    def test_a_candidate_of_the_revision_counts_as_installed(self):
        target = self.whole_engine("candidate.json", json.dumps({"source_revision": self.revision}))
        self.assertEqual(self.install(build_engine=lambda *a: self.fail("built")), target)
        (target / "lib/engine.jar").unlink()
        self.assertFalse(install.installed(target, self.revision, MODULES))

    def test_a_candidate_is_checked_against_its_own_jar_list(self):
        launch = {"module_path": ["lib/cli.jar", "lib/engine.jar", "lib/picocli-4.7.7.jar"]}
        target = self.whole_engine(
            "candidate.json", json.dumps({"source_revision": self.revision, "launch": launch}))
        self.assertFalse(install.installed(target, self.revision, MODULES))
        (target / "lib/picocli-4.7.7.jar").write_text("")
        self.assertTrue(install.installed(target, self.revision, MODULES))

    def test_candidate_cannot_omit_a_module_or_disagree_with_recorded_bytes(self):
        target = self.whole_engine()
        metadata = target / "candidate.json"
        record = {
            "source_revision": self.revision,
            "runtime_sha256": build.inventory(target / "lib"),
            "launcher_sha256": build.digest(target / "ae"),
            "launch": {"module_path": ["lib/cli.jar", "lib/engine.jar"]},
        }
        metadata.write_text(json.dumps(record))
        self.assertTrue(install.installed(target, self.revision, MODULES))
        for paths in (["lib/engine.jar"], ["lib/engine.jar", "lib/cli.jar", "lib/cli.jar"],
                      ["lib/engine.jar", "elsewhere/cli.jar"], None):
            with self.subTest(paths=paths):
                record["launch"]["module_path"] = paths
                metadata.write_text(json.dumps(record))
                self.assertFalse(install.installed(target, self.revision, MODULES))
        record["launch"]["module_path"] = ["lib/cli.jar", "lib/engine.jar"]
        metadata.write_text(json.dumps(record))
        (target / "lib/cli.jar").write_bytes(b"changed")
        self.assertFalse(install.installed(target, self.revision, MODULES))

    def test_legacy_installation_needs_a_complete_flat_inventory(self):
        target = self.whole_engine()
        for extra in ("not-a-jar", "../ae", "cli.jar", {}):
            with self.subTest(extra=extra):
                marker = {"revision": self.revision, "jars": ["engine.jar", "cli.jar", extra]}
                (target / install.MARKER).write_text(json.dumps(marker))
                self.assertFalse(install.installed(target, self.revision, MODULES))
        (target / install.MARKER).write_text(json.dumps({
            "revision": self.revision, "jars": ["engine.jar", "cli.jar"],
        }))
        self.assertTrue(install.installed(target, self.revision, MODULES))

    def test_an_unmarked_or_other_folder_is_in_the_way_and_kept(self):
        other = json.dumps({"revision": "other", "jars": ["cli.jar", "engine.jar"]})
        for name, text in [(None, ""), ("candidate.json", json.dumps({"source_revision": "x"})),
                           (install.MARKER, other), (install.MARKER, self.revision + "\n")]:
            with self.subTest(file=name):
                target = self.whole_engine(name, text)
                self.assertFalse(install.installed(target, self.revision, MODULES))
                self.assertIn("is in the way", self.failure())
                self.assertTrue((target / "ae").is_file())
                shutil.rmtree(target)

    def test_concurrent_installs_build_once(self):
        """A second install waits for the first, which is mid-build, then finds it installed. Both
        share the work folder, as two Gradle runs in one checkout do."""
        building, waiting = threading.Event(), threading.Event()
        results, errors = [], []

        def slow_build(source, java, modules, log):
            building.set()
            self.assertTrue(waiting.wait(10), "the second install never waited")
            return self.build(source, java, modules, log)

        def say(line):
            self.lines.append(line)
            if line.startswith("Waiting for another install"):
                waiting.set()

        def run(build_engine):
            try:
                results.append(install.install(self.runtimes, self.repo, self.java, self.work,
                                               self.revision, MODULES, build_engine=build_engine,
                                               say=say))
            except BaseException as failure:  # noqa: B902 - reported by the main thread
                errors.append(failure)
                waiting.set()

        first = threading.Thread(target=run, args=(slow_build,))
        first.start()
        self.assertTrue(building.wait(10))
        second = threading.Thread(target=run, args=(self.build,))
        second.start()
        first.join(20)
        second.join(20)
        self.assertEqual(errors, [])
        self.assertEqual(results, [self.runtimes / self.revision] * 2)
        self.assertEqual(self.builds, 1)
        self.assertEqual(self.folders(), [self.revision])
        self.assertTrue(install.installed(self.runtimes / self.revision, self.revision, MODULES))

    def test_a_stage_left_by_a_killed_run_is_removed(self):
        stale = self.runtimes / ("." + self.revision + ".killed")
        (stale / "lib").mkdir(parents=True)
        self.install()
        self.assertEqual(self.folders(), [self.revision])

    def test_a_folder_in_the_way_is_named(self):
        target = self.runtimes / self.revision
        target.mkdir(parents=True)
        (target / "notes").write_text("")
        self.assertEqual(self.failure(),
                         f"{target} is in the way and holds no whole engine of "
                         f"{self.revision[:9]}. Remove it and try again.")
        self.assertEqual(self.folders(), [self.revision])

    def test_a_failed_build_names_its_log(self):
        def failing(source, java, modules, log):
            fake_build(source, java, modules, log)
            log.write_text("compile error\n")
            return False

        message = self.failure(build_engine=failing)
        found = re.fullmatch(r"The Engine build failed; see (.*)\.", message)
        log = Path(found.group(1))
        self.assertEqual(log.parent.parent, self.work)
        # Only the log is kept from the run, not the exported source or its build.
        self.assertEqual([p.name for p in log.parent.iterdir()], ["build.log"])
        self.assertEqual(log.read_text(), "compile error\n")
        self.assertEqual(self.folders(), [])

    def test_a_new_run_removes_earlier_run_folders(self):
        def failing(source, java, modules, log):
            log.write_text("compile error\n")
            return False

        self.failure(build_engine=failing)
        first = list(self.work.iterdir())
        self.failure(build_engine=failing)
        second = list(self.work.iterdir())
        self.assertEqual(len(first), 1)
        self.assertEqual(len(second), 1)
        self.assertNotEqual(first, second)
        self.install()
        self.assertEqual(list(self.work.iterdir()), [])

    def test_fetches_a_missing_revision(self):
        clone = self.temp / "clone"
        git(self.temp, "clone", "-q", str(self.repo), str(clone))
        newer = commit(self.repo, "newer")
        target = self.install(revision=newer, repo=clone)
        with zipfile.ZipFile(target / "lib/engine.jar") as z:
            self.assertEqual(z.read("marker"), b"newer")

    def test_a_revision_that_cannot_be_fetched_fails_clearly(self):
        missing = "0" * 40
        self.assertEqual(self.failure(revision=missing),
                         f"Engine 000000000 is not in {self.repo}, and fetching did not get it.")
        self.assertEqual(self.builds, 0)

    def test_no_checkout_fails_clearly(self):
        absent = self.temp / "nowhere"
        self.assertTrue(self.failure(repo=absent).startswith(f"No Engine checkout at {absent}."))
        inside = self.repo / "engine"
        self.assertTrue(self.failure(repo=inside).startswith(f"No Engine checkout at {inside}."))

    def test_no_java_25_fails_clearly(self):
        expected = "No Java 25 JDK found. Install one, such as Temurin 25, and try again."
        self.assertEqual(self.failure(java=None), expected)
        (self.java / "release").write_text('JAVA_VERSION="21.0.2"\n')
        self.assertEqual(self.failure(), expected)

    def test_the_required_jdk_is_the_feature_release_the_profile_names(self):
        profile = json.loads((build.HERE / build.PINNED_PROFILE).read_text())
        self.assertEqual(install.pinned_jdk_feature(), profile["jdk_feature"])
        feature = install.pinned_jdk_feature()
        self.assertEqual(self.failure(java=None),
                         f"No Java {feature} JDK found. Install one, such as Temurin {feature}, "
                         "and try again.")
        # A JDK of another feature release is refused, whichever one the profile names.
        other = str(int(feature) + 1)
        (self.java / "release").write_text(f'JAVA_VERSION="{other}.0.1"\n')
        self.assertIn(f"No Java {feature} JDK found.", self.failure())

    def test_the_source_pin_is_a_full_revision_with_the_candidate_module_layout(self):
        revision, modules = install.pinned()
        profile = build.HERE / build.PINNED_PROFILE
        self.assertTrue(profile.is_file())
        self.assertRegex(revision, r"^[0-9a-f]{40}$")
        self.assertEqual(modules, json.loads(profile.read_text())["modules"])
        self.assertIn("cli", modules)

    def test_the_engine_for_old_sites_has_a_pin_of_its_own(self):
        revision, modules = install.pinned(install.OLD_SITE_PIN)
        current, current_modules = install.pinned()
        self.assertRegex(revision, r"^[0-9a-f]{40}$")
        self.assertNotEqual(revision, current)
        self.assertIn("logging", current_modules)
        self.assertNotIn("logging", modules)
        self.assertEqual(modules, ["cli", "engine", "sync-protocol", "canonical-json",
                                   "extension-api", "authoring", "authoring-api", "lsp",
                                   "serve", "workspace", "world"])


@unittest.skipUnless(os.environ.get("STUDIO_INSTALL_ENGINE_REAL") == "1",
                     "builds the real Engine; set STUDIO_INSTALL_ENGINE_REAL=1")
class RealInstallTest(unittest.TestCase):
    def test_installs_the_pinned_engine_and_it_runs_with_studios_environment(self):
        repo = Path(os.environ.get("AE_ENGINE_CHECKOUT",
                                   build.HERE.parents[1].parent / "assembly-engine")).resolve()
        java = Path(os.environ["STUDIO_JAVA_HOME"])
        with tempfile.TemporaryDirectory(prefix="studio-install-real-") as temp:
            revision, modules = install.pinned()
            target = install.install(Path(temp) / "runtimes", repo, java, Path(temp) / "work",
                                     revision, modules)
            self.assertTrue(install.installed(target, revision, modules))
            self.assertTrue((target / build.PHYSICS_PACK).is_file())
            result = subprocess.run(
                [target / "ae", "--help"],
                env={"PATH": "/usr/bin:/bin", "LANG": "C", "LC_ALL": "C", "TZ": "UTC", "AE_LOG": "off"},
                capture_output=True, text=True, timeout=120)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn("Usage", result.stdout)


class BuildEngineTest(unittest.TestCase):
    def test_runs_the_shared_command_with_the_usual_gradle_home_and_proxies(self):
        with tempfile.TemporaryDirectory(prefix="studio-install-") as temp:
            source = Path(temp)
            wrapper = source / "engine/gradlew"
            wrapper.parent.mkdir()
            # The last task fails, as the test host does without a C compiler.
            wrapper.write_text('#!/bin/sh\nenv > ../env.txt\nprintf "%s\\n" "$@" >> ../argv.txt\n'
                               'case "$*" in *testHost) exit 1 ;; esac\n')
            wrapper.chmod(0o755)
            proxy = {"HTTPS_PROXY": "http://proxy:3128", "NO_PROXY": "localhost"}
            saved = dict(os.environ)
            os.environ.update(proxy, GRADLE_USER_HOME=temp + "/gradle", SECRET_TOKEN="x")
            try:
                ok = install.build_engine(source, Path("/jdk"), MODULES, source / "build.log")
            finally:
                os.environ.clear()
                os.environ.update(saved)
            self.assertTrue(ok)
            env = dict(line.split("=", 1) for line in (source / "env.txt").read_text().split("\n")
                       if "=" in line)
            command, _ = build.engine_build(source, Path("/jdk"), MODULES)
            self.assertEqual((source / "argv.txt").read_text().split("\n")[:-1],
                             command[1:] + command[1:] + [":cli:testHost"])
            self.assertEqual(env["HTTPS_PROXY"], "http://proxy:3128")
            self.assertEqual(env["NO_PROXY"], "localhost")
            self.assertEqual(env["GRADLE_USER_HOME"], temp + "/gradle")
            self.assertEqual(env["JAVA_HOME"], "/jdk")
            self.assertNotIn("SECRET_TOKEN", env)
