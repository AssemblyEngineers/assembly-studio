import json
from pathlib import Path
import subprocess
import tempfile
import unittest

import build


class LauncherTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="studio runtime ")
        self.addCleanup(temporary.cleanup)
        self.runtime = Path(temporary.name).resolve()
        self.launcher = self.runtime / "ae"
        self.names = ["cli.jar", "engine.jar", "picocli.jar"]
        java = self.runtime / "jdk/bin/java"
        java.parent.mkdir(parents=True)
        java.write_text(
            "#!/bin/sh\n"
            'if [ "${1-}" = -Xmxnonsense ]; then\n'
            '    printf "Invalid maximum heap size: %s\\n" "$1" >&2\n'
            '    exit 42\n'
            'fi\n'
            'printf "%s\\000" "$@"\n'
        )
        java.chmod(0o755)
        build._write_launcher(self.launcher, self.names)

    def launch(self, argv, override):
        env = {"PATH": "/usr/bin:/bin", "AE_LOG": "off"}
        if override is not None:
            env["AE_PLAN_MAX_HEAP"] = override
        return subprocess.run([self.launcher, *argv], env=env, capture_output=True, timeout=5)

    def test_only_plan_gets_a_heap_and_only_solve_gets_native_access(self):
        native = "--enable-native-access=org.assemblyengine.cli"
        cases = [
            (("plan", "--snapshot", "snapshot name"), None, ["-Xmx6g"]),
            (("--json", "plan"), None, ["-Xmx6g"]),
            (("plan", "--help"), "", ["-Xmx6g"]),
            (("--json", "plan"), "7168m", ["-Xmx7168m"]),
            (("plan",), "8g -XX:+UseSerialGC", ["-Xmx8g -XX:+UseSerialGC"]),
            (("--help", "plan"), "nonsense", []),
            (("--json", "solve", "plan"), "8g", [native]),
            (("solve", "--stale"), None, [native]),
            (("serve", "solve"), "8g", []),
            (("serve",), "8g", []),
            (("--json", "--json", "plan"), "8g", []),
            (("--json",), "8g", []),
            ((), "8g", []),
        ]
        module_path = ":".join(str(self.runtime / "lib" / name) for name in self.names)
        for argv, override, options in cases:
            with self.subTest(argv=argv, override=override):
                result = self.launch(argv, override)
                expected = [*options, "-p", module_path, "-m", build.MAIN, *argv]
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(result.stdout, b"".join(arg.encode() + b"\0" for arg in expected))

    def test_java_startup_failure_is_forwarded(self):
        result = self.launch(("plan", "--help"), "nonsense")
        self.assertEqual(result.returncode, 42)
        self.assertEqual(result.stderr, b"Invalid maximum heap size: -Xmxnonsense\n")

    def test_generated_launchers_match_candidate_profile_pins(self):
        profiles = sorted(Path(build.__file__).parent.glob("candidate-profile*.json"))
        for path in profiles:
            with self.subTest(profile=path.name):
                profile = json.loads(path.read_text())
                names = [Path(p).name for p in profile["launch"]["module_path"]]
                build._write_launcher(self.launcher, names)
                self.assertEqual(build.digest(self.launcher), profile["launcher_sha256"])
