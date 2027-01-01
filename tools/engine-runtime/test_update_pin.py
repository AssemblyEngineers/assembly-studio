import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import build
import logging_copy
import update_pin


class PinUpdateTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        self.studio, self.repo, self.runtime = (root / name for name in ("studio", "engine", "ae"))
        self.repo.mkdir()
        self.git("init", "-q")
        self.studio.mkdir()
        subprocess.run(["git", "init", "-q"], cwd=self.studio, check=True)
        schema = b'{"type":"object"}\n'
        self.upstream_schema = self.write(self.repo / "contracts/schemas/example.schema.json", schema)
        self.schema = self.write(self.studio / update_pin.SCHEMAS / self.upstream_schema.name, schema)
        module = self.repo / logging_copy.MODULE
        self.upstream_writer = self.write(
            module / "java/org/assemblyengine/logging/Writer.java", b"class Writer {}\n")
        self.write(module / "java/module-info.java", b"module logging {}\n")
        self.write(module / "resources/META-INF/services" / logging_copy.SERVICE.name, b"Writer\n")
        self.git("add", ".")
        self.git("-c", "user.name=Studio", "-c", "user.email=studio@example.invalid",
                 "commit", "-qm", "Add schema")
        self.revision = self.git("rev-parse", "HEAD").strip()
        self.archive = self.write(root / "source.tar", b"source archive")
        self.engine = root / "build"
        self.write(self.engine / "cli/build/libs/cli.jar", b"rebuilt cli")
        self.write(self.engine / "cli/build/library-jars/dependency.jar", b"dependency")
        self.jar = self.write(self.runtime / "lib/cli.jar", b"rebuilt cli")
        self.write(self.runtime / "lib/dependency.jar", b"dependency")
        for name in ("jdk/bin/java", "jdk/bin/javac"):
            self.write(self.runtime / name, name.encode()).chmod(0o755)
        self.write(self.runtime / "jdk/release", b'JAVA_VERSION="25.0.1"\n')
        launcher = self.runtime / "ae"
        build._write_launcher(launcher, ["cli.jar", "dependency.jar"])

        previous = "a" * 40
        self.profile_path = update_pin.TOOLS / build.PINNED_PROFILE
        self.fixture = {
            "source_revision": previous,
            "launcher_sha256": build.digest(launcher),
            "jdk_feature": "25",
            "runtime_sha256": {"cli.jar": "b" * 64},
        }
        self.profile = {
            **self.fixture,
            "source_archive_sha256": "c" * 64,
            "wrapper_jar_sha256": "d" * 64,
            "gradle_distribution_sha256": "e" * 64,
            "profile_id": f"engine-{previous[:9]}-source-candidate-v1",
            "status": "review candidate, not promoted",
            "modules": ["cli"],
            "launch": {"module_path": ["lib/cli.jar", "lib/dependency.jar"]},
        }
        for path in (update_pin.SOURCE_PIN, update_pin.SCHEMA_PIN):
            self.write(self.studio / path, (previous + "\n").encode())
        self.write_json(update_pin.FIXTURE_PIN, self.fixture)
        self.write_json(self.profile_path, self.profile, sort_keys=True)
        self.work = root / "work"
        self.copy = {logging_copy.JAVA / "Writer.java", logging_copy.SERVICE, logging_copy.DIGESTS}

    def git(self, *args):
        return subprocess.run(
            ["git", "-C", str(self.repo), *args], check=True, capture_output=True, text=True
        ).stdout

    def write(self, path, content):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(content)
        return path

    def write_json(self, path, value, sort_keys=False):
        self.write(self.studio / path, (json.dumps(value, indent=2, sort_keys=sort_keys) + "\n").encode())

    def prepare_candidate(self):
        return update_pin.prepare_patch(self.studio, self.repo, self.revision, self.runtime, self.work)

    def commit(self):
        self.git("add", "-A")
        self.git("-c", "user.name=Studio", "-c", "user.email=studio@example.invalid",
                 "commit", "-qm", "Change the engine")
        return self.git("rev-parse", "HEAD").strip()

    def apply(self, revision):
        diff = update_pin.prepare_patch(self.studio, self.repo, revision)
        subprocess.run(["git", "apply"], cwd=self.studio, input=diff, text=True, check=True)

    def changed_paths(self, diff):
        return {line[6:] for line in diff.splitlines() if line.startswith("+++ b/")}

    def test_source_only_checks_the_commit_and_leaves_the_binary_pins_out(self):
        self.upstream_schema.write_bytes(b"dirty worktree")
        (self.studio / self.profile_path).write_bytes(b"binary profile unavailable")
        diff = update_pin.prepare_patch(self.studio, self.repo, self.revision)
        self.assertEqual(self.changed_paths(diff), {
            update_pin.SOURCE_PIN.as_posix(), update_pin.SCHEMA_PIN.as_posix(),
            *(path.as_posix() for path in self.copy),
        })
        self.assertEqual(diff.splitlines().count("+" + self.revision), 2)

    def test_the_logging_copy_has_the_engine_source_below_a_line_that_names_it(self):
        self.apply(self.revision)
        self.assertIsNone(logging_copy.problem(self.studio))
        first, rest = (self.studio / logging_copy.JAVA / "Writer.java").read_bytes().split(b"\n", 1)
        self.assertRegex(first, b"^// Copied from engine/logging")
        self.assertEqual(rest, self.upstream_writer.read_bytes())
        self.assertRegex((self.studio / logging_copy.SERVICE).read_bytes(), b"^# .*\nWriter\n$")

    def test_a_new_pin_changes_adds_and_deletes_logging_files(self):
        self.apply(self.revision)
        self.upstream_writer.write_bytes(b"class Writer { int lines; }")
        self.write(self.upstream_writer.with_name("Added.java"), b"class Added {}\n")
        self.apply(self.commit())
        self.assertIsNone(logging_copy.problem(self.studio))
        self.upstream_writer.unlink()
        self.apply(self.commit())
        self.assertIsNone(logging_copy.problem(self.studio))
        self.assertEqual([path.name for path in (self.studio / logging_copy.JAVA).iterdir()],
                         ["Added.java"])

    def test_the_check_names_a_changed_extra_or_missing_file_and_the_repair_restores_it(self):
        writer = self.studio / logging_copy.JAVA / "Writer.java"
        changes = {
            "Writer.java": lambda: writer.write_bytes(writer.read_bytes() + b"\n"),
            "Extra.java": lambda: self.write(writer.with_name("Extra.java"), b"class Extra {} // \x0c\n"),
            logging_copy.DIGESTS.name: lambda: (self.studio / logging_copy.DIGESTS).unlink(),
            logging_copy.SERVICE.name: lambda: (self.studio / logging_copy.SERVICE).unlink(),
        }
        self.apply(self.revision)
        for name, change in changes.items():
            with self.subTest(name=name):
                change()
                found = logging_copy.problem(self.studio)
                self.assertIn(name, found)
                self.assertIn(f"--revision {self.revision} | git apply", found)
                self.apply(self.revision)
                self.assertIsNone(logging_copy.problem(self.studio))

    def test_the_check_refuses_a_pin_that_moved_without_the_copy(self):
        self.apply(self.revision)
        self.write(self.studio / update_pin.SOURCE_PIN, b"b" * 40 + b"\n")
        self.assertIn("for another commit", logging_copy.problem(self.studio))

    def test_a_file_that_a_file_manager_leaves_in_the_copy_does_not_matter(self):
        self.apply(self.revision)
        self.write(self.studio / logging_copy.JAVA / ".DS_Store", b"\xff\x00")
        self.assertIsNone(logging_copy.problem(self.studio))
        self.assertEqual(update_pin.prepare_patch(self.studio, self.repo, self.revision), "")

    def test_an_engine_file_without_a_place_in_studio_stops_preparation(self):
        self.write(self.repo / logging_copy.MODULE / "resources/words.txt", b"words\n")
        with self.assertRaisesRegex(ValueError, "no place for the Engine's .*words.txt"):
            update_pin.prepare_patch(self.studio, self.repo, self.commit())

    def test_source_pin_refuses_a_name_or_an_abbreviated_commit(self):
        full_length_ref = "1" * 40
        self.git("update-ref", f"refs/heads/{full_length_ref}", self.revision)
        for revision in ("HEAD", self.revision[:12], full_length_ref):
            with self.subTest(revision=revision):
                with self.assertRaisesRegex(ValueError, "Expected a full Engine commit"):
                    update_pin.prepare_patch(self.studio, self.repo, revision)

    def test_one_different_or_missing_schema_stops_preparation(self):
        self.schema.write_bytes(self.schema.read_bytes().replace(b"\n", b"\r\n"))
        self.write(self.schema.with_name("missing.schema.json"), b"{}\n")
        with self.assertRaisesRegex(ValueError, r"example\.schema\.json, missing\.schema\.json"):
            update_pin.prepare_patch(self.studio, self.repo, self.revision)

    def test_candidate_patch_moves_the_four_pins_and_preserves_approved_inputs(self):
        self.write(self.runtime / ".installed", b"unreadable marker")
        paths = [update_pin.SOURCE_PIN, update_pin.SCHEMA_PIN, self.profile_path, update_pin.FIXTURE_PIN]
        before = {name: (self.studio / name).read_bytes() for name in paths}
        with patch.object(update_pin, "rebuild", return_value=(self.archive, self.engine)):
            diff = self.prepare_candidate()
        self.assertEqual(self.changed_paths(diff),
                         {name.as_posix() for name in (*paths, *self.copy)})
        self.assertEqual(before, {name: (self.studio / name).read_bytes() for name in paths})
        subprocess.run(["git", "apply"], cwd=self.studio, input=diff, text=True, check=True)
        for name in (update_pin.SOURCE_PIN, update_pin.SCHEMA_PIN):
            self.assertEqual((self.studio / name).read_text(), self.revision + "\n")
        outputs = {"cli.jar": build.digest(self.jar),
                   "dependency.jar": build.digest(self.runtime / "lib/dependency.jar")}
        self.assertEqual(json.loads((self.studio / self.profile_path).read_text()), {
            **self.profile,
            "profile_id": f"engine-{self.revision[:9]}-source-candidate-v1",
            "source_archive_sha256": build.digest(self.archive),
            "source_revision": self.revision,
            "runtime_sha256": outputs,
        })
        self.assertEqual(json.loads((self.studio / update_pin.FIXTURE_PIN).read_text()), {
            **self.fixture,
            "source_revision": self.revision,
            "runtime_sha256": outputs,
        })

    def test_forged_marker_cannot_authorize_changed_or_extra_jars(self):
        self.jar.write_bytes(b"not produced by the rebuild")
        self.write(self.runtime / "lib/extra.jar", b"extra")
        record = {"revision": self.revision, **build.runtime_hashes(self.runtime)}
        self.write(self.runtime / ".installed", json.dumps(record).encode())
        with patch.object(update_pin, "rebuild", return_value=(self.archive, self.engine)):
            with self.assertRaisesRegex(ValueError, r"cli\.jar, extra\.jar differ"):
                self.prepare_candidate()

    def test_any_build_of_the_pinned_jdk_release_on_any_host_can_verify(self):
        # Another update or vendor of JDK 25 has different bytes from the one that wrote the pin.
        (self.runtime / "jdk/bin/javac").write_bytes(b"another JDK 25 build")
        self.write(self.runtime / "jdk/release", b'JAVA_VERSION="25.0.9"\nIMPLEMENTOR="Other"\n')
        with patch.object(update_pin, "rebuild", return_value=(self.archive, self.engine)):
            diff = self.prepare_candidate()
        self.assertIn(update_pin.FIXTURE_PIN.as_posix(), self.changed_paths(diff))

    def test_profile_and_fixture_must_pin_one_jdk_release(self):
        self.write_json(update_pin.FIXTURE_PIN, {**self.fixture, "jdk_feature": "26"})
        with patch.object(update_pin, "rebuild") as rebuild:
            with self.assertRaisesRegex(ValueError, "pin different JDK releases"):
                self.prepare_candidate()
            rebuild.assert_not_called()

    def test_another_jdk_release_or_launcher_stops_before_the_rebuild(self):
        for name, message in (("jdk/release", "Found JDK 21 .* needs JDK 25"),
                              ("ae", "Launcher differs")):
            with self.subTest(name=name):
                path = self.runtime / name
                original = path.read_bytes()
                path.write_bytes(b'JAVA_VERSION="21.0.2"\n' if name == "jdk/release"
                                 else b"unapproved")
                try:
                    with patch.object(update_pin, "rebuild") as rebuild:
                        with self.assertRaisesRegex(ValueError, message):
                            self.prepare_candidate()
                        rebuild.assert_not_called()
                finally:
                    path.write_bytes(original)

    def test_a_module_order_change_requires_separate_launcher_review(self):
        self.profile["launch"]["module_path"].reverse()
        self.write_json(self.profile_path, self.profile, sort_keys=True)
        with patch.object(update_pin, "rebuild", return_value=(self.archive, self.engine)):
            with self.assertRaisesRegex(ValueError, "approved launcher module path"):
                self.prepare_candidate()
