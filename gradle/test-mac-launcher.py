#!/usr/bin/env python3
"""Exercise the launcher install (gradle/mac-launcher.gradle.kts) in an isolated, offline project."""
import os
import pathlib
import plistlib
import subprocess
import sys
import tempfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = (ROOT / "gradle/mac-launcher.gradle.kts").read_text(encoding="utf-8")
LAUNCHER = '#include <stdio.h>\n#ifndef STUDIO_REPO\n#error "no repo"\n#endif\nint main(void) { puts("%s " STUDIO_REPO); return 0; }\n'


def main():
    if sys.platform != "darwin":
        print("SKIP the launcher is installed on macOS only")
        return
    with tempfile.TemporaryDirectory(prefix="studio-mac-launcher-") as temp:
        root = pathlib.Path(temp) / "checkout"
        (root / "gradle").mkdir(parents=True)
        (root / "gradle/mac-launcher.gradle.kts").write_text(SCRIPT, encoding="utf-8")
        (root / "settings.gradle.kts").write_text('rootProject.name = "fixture"\n', encoding="utf-8")
        (root / "build.gradle.kts").write_text(
            'plugins { application }\napplication { mainClass = "fixture.Main" }\n'
            'apply(from = "gradle/mac-launcher.gradle.kts")\n', encoding="utf-8")
        source = root / "launcher.c"
        bundle = pathlib.Path(temp) / "Assembly Studio.app"
        executable = bundle / "Contents/MacOS/AssemblyStudio"
        properties = [f"-PmacAppBundle={bundle}", f"-PmacLauncherSource={source}",
                      f"-PmacJavaHome={temp}/java"]
        env = dict(os.environ, HOME=temp)

        def gradle(task="installDist"):
            return subprocess.run(
                [str(ROOT / "gradlew"), "-p", str(root), "--offline", "--no-watch-fs", task, *properties],
                text=True, encoding="utf-8", errors="replace", timeout=240, env=env,
                stdout=subprocess.PIPE, stderr=subprocess.STDOUT)

        def check(case, condition, result):
            if not condition:
                raise AssertionError(f"{case}\n{result.stdout}")
            print(f"PASS {case}", flush=True)

        def launched():
            return subprocess.run([str(executable)], text=True, stdout=subprocess.PIPE).stdout.strip()

        def signature():
            return subprocess.run(
                ["/usr/bin/codesign", "--verify", str(bundle)],
                text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)

        def signed(case):
            verification = signature()
            check(case, verification.returncode == 0, verification)

        source.write_text(LAUNCHER % "one", encoding="utf-8")
        result = gradle()
        check("with no bundle installDist leaves the launcher alone",
              result.returncode == 0 and ":installMacLauncher SKIPPED" in result.stdout
              and not executable.exists(), result)

        resources = bundle / "Contents/Resources"
        resources.mkdir(parents=True)
        (resources / "fixture.txt").write_text("A resource covered by the signature.", encoding="utf-8")
        info = bundle / "Contents/Info.plist"
        info.write_bytes((ROOT / "tools/macos-app/Info.plist").read_bytes())
        result = gradle()
        check("installDist compiles the launcher into the bundle",
              result.returncode == 0 and ":installMacLauncher SKIPPED" not in result.stdout
              and launched() == f"one {root.resolve()}", result)
        signed("initial install seals the bundle")

        result = gradle()
        check("an unchanged launcher is not rebuilt",
              result.returncode == 0 and ":installMacLauncher UP-TO-DATE" in result.stdout, result)

        source.write_text(LAUNCHER % "two", encoding="utf-8")
        result = gradle()
        check("a changed launcher is installed again",
              result.returncode == 0 and launched() == f"two {root.resolve()}", result)
        signed("replacing the launcher re-signs the bundle")

        metadata = plistlib.loads(info.read_bytes())
        metadata["CFBundleDisplayName"] = "Assembly Studio fixture"
        info.write_bytes(plistlib.dumps(metadata))
        verification = signature()
        check("changing bundle metadata invalidates the old signature",
              verification.returncode != 0, verification)
        result = gradle()
        check("changing only Info.plist reruns the launcher task",
              result.returncode == 0 and ":installMacLauncher UP-TO-DATE" not in result.stdout, result)
        signed("the Info.plist update is signed")

        executable.write_bytes(b"left over from an older install")
        result = gradle()
        check("a launcher in the bundle that differs from the build is replaced",
              result.returncode == 0 and launched() == f"two {root.resolve()}", result)
        signed("restoring a replaced executable repairs the bundle signature")

        source.write_text("this is not C\n", encoding="utf-8")
        result = gradle()
        check("a launcher that does not compile fails the build and keeps the installed one",
              result.returncode != 0 and "Could not compile the app launcher" in result.stdout
              and launched() == f"two {root.resolve()}" and not (executable.parent / "AssemblyStudio.new").exists(),
              result)
        signed("a compiler failure preserves the previously signed bundle")


main()
