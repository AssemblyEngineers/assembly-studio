"""Tests what release.py refuses, with stand-ins for git and gh."""

import contextlib
import hashlib
import io
import json
import pathlib
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import release  # noqa: E402

COMMIT = "a" * 40
ARCHIVE = "ae-0.5.0-macos-arm64.tar.gz"


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        self.answers = {
            ("git", "status"): "",
            ("git", "fetch"): "",
            ("git", "rev-parse", "HEAD"): COMMIT,
            ("git", "rev-parse", "origin/main"): COMMIT,
            ("git", "ls-remote"): "",
            ("gh", "release", "list"): json.dumps([{"tagName": "studio-0.4.0", "isDraft": False}]),
            ("gh", "api"): self.checks(("verify", "completed", "success")),
            ("gh", "release", "view"): json.dumps({"isDraft": False}),
            ("gh", "release", "download"): self.download,
            ("gh", "release", "create"): "https://example.com/draft\n",
        }
        self.content = b"a packaged ae"
        self.listed = hashlib.sha256(self.content).hexdigest()
        self.steps = []
        self.tried = None

    @staticmethod
    def checks(*checks):
        return "".join(json.dumps(check) + "\n" for check in checks)

    def download(self, command):
        folder = pathlib.Path(command[command.index("--dir") + 1])
        (folder / ARCHIVE).write_bytes(self.content)
        (folder / "SHA256SUMS").write_text(f"{self.listed}  {ARCHIVE}\n")
        return ""

    def output(self, *command):
        for prefix, answer in self.answers.items():
            if command[: len(prefix)] == prefix:
                if prefix == ("gh", "release", "create"):
                    self.steps.append(command)
                return answer(command) if callable(answer) else answer
        raise AssertionError(f"Unexpected command: {command}")

    def release(self):
        with tempfile.TemporaryDirectory() as temp:
            image = pathlib.Path(temp) / "Studio.dmg"
            image.write_bytes(b"image")

            def build(archive, identity, profile):
                self.assertEqual(self.content, archive.read_bytes())
                self.steps.append("build")
                return image

            def try_download(tried):
                self.assertEqual(image, tried)
                self.steps.append("try")
                if self.tried:
                    raise self.tried

            with mock.patch.object(release, "output", self.output), \
                    mock.patch.object(release.package, "version", lambda: "0.5.0"), \
                    mock.patch.object(release.package, "build", build), \
                    mock.patch.object(release.try_download, "try_download", try_download), \
                    mock.patch.object(sys, "argv", ["release.py", "--ae", "0.5.0"]), \
                    contextlib.redirect_stdout(io.StringIO()):
                release.main()

    def refuses(self, reason):
        with self.assertRaises(SystemExit) as refusal:
            self.release()
        self.assertIn(reason, str(refusal.exception))
        self.assertEqual([], self.steps)

    def test_drafts_the_tried_image_at_the_end_of_main(self):
        self.release()
        self.assertEqual(["build", "try"], self.steps[:2])
        command = self.steps[2]
        self.assertIn("--draft", command)
        self.assertEqual(COMMIT, command[command.index("--target") + 1])
        self.assertIn("`ae` 0.5.0", command[command.index("--notes") + 1])

    def test_an_image_that_fails_on_a_clean_mac_is_not_drafted(self):
        self.tried = SystemExit("A Mac refuses this download.")
        with self.assertRaises(SystemExit):
            self.release()
        self.assertEqual(["build", "try"], self.steps)

    def test_refuses_changes_that_are_not_committed(self):
        self.answers["git", "status"] = " M README.md\n"
        self.refuses("not committed")

    def test_refuses_a_commit_that_is_not_the_end_of_main(self):
        self.answers["git", "rev-parse", "origin/main"] = "b" * 40
        self.refuses("not at the end of main")

    def test_refuses_a_version_that_is_released_drafted_or_tagged(self):
        for draft, reason in ((False, "released already"), (True, "is a draft already")):
            self.answers["gh", "release", "list"] = json.dumps(
                [{"tagName": "studio-0.5.0", "isDraft": draft}])
            self.refuses(reason)
        self.answers["gh", "release", "list"] = "[]"
        self.answers["git", "ls-remote"] = f"{COMMIT}\trefs/tags/studio-0.5.0\n"
        self.refuses("exists already")

    def test_refuses_a_commit_whose_checks_have_not_passed(self):
        passed = ("verify", "completed", "success")
        for checks, reason in (
            ((), "have not started"),
            ((passed, ("identity", "in_progress", None)), "still running on GitHub: identity"),
            ((passed, ("identity", "completed", "failure")), "failed on GitHub: identity"),
        ):
            self.answers["gh", "api"] = self.checks(*checks)
            self.refuses(reason)

    def test_refuses_an_engine_that_is_not_published(self):
        self.answers["gh", "release", "view"] = json.dumps({"isDraft": True})
        self.refuses("still a draft")

    def test_refuses_an_engine_that_differs_from_its_checksum(self):
        self.listed = "0" * 64
        self.refuses("not the file SHA256SUMS lists")


if __name__ == "__main__":
    unittest.main()
