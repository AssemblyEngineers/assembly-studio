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


def bundle_state(bundle):
    return {
        path.relative_to(bundle): (path.stat().st_mtime_ns, path.read_bytes() if path.is_file() else None)
        for path in (bundle, *bundle.rglob("*"))
    }


def main():
    if os.name != "posix":
        print("SKIP the launcher fixture requires a POSIX shell")
        return
    with tempfile.TemporaryDirectory(prefix="studio-mac-launcher-") as temp:
        home = pathlib.Path(temp).resolve() / "home"
        root = home.parent / "checkout"
        (root / "gradle").mkdir(parents=True)
        (root / "gradle/mac-launcher.gradle.kts").write_text(SCRIPT, encoding="utf-8")
        (root / "settings.gradle.kts").write_text('rootProject.name = "fixture"\n', encoding="utf-8")
        (root / "build.gradle.kts").write_text('''
plugins { application }
application { mainClass = "fixture.Main" }

// The old default uses the JVM home, so verify isolation before applying the script.
check(file(System.getProperty("user.home")) == rootDir.resolveSibling("home"))
check(providers.gradleProperty("macAppBundle").orNull == gradle.startParameter.projectProperties["macAppBundle"])
apply(from = "gradle/mac-launcher.gradle.kts")
''', encoding="utf-8")
        source = root / "launcher.c"
        bundle = home / "Applications/Assembly Studio.app"
        executable = bundle / "Contents/MacOS/AssemblyStudio"
        logs = home / "Library/Logs/Assembly Studio"
        env = dict(os.environ, HOME=str(home))
        env.pop("ORG_GRADLE_PROJECT_macAppBundle", None)

        def gradle(target=None):
            bundle_arg = [] if target is None else [f"-PmacAppBundle={target}"]
            return subprocess.run(
                [str(ROOT / "gradlew"), "--daemon", "--offline", "--no-watch-fs", "--max-workers=2",
                 "--console=plain", ":installDist", f"-Duser.home={home}",
                 f"-PmacLauncherSource={source}", f"-PmacJavaHome={home / 'java'}", *bundle_arg],
                text=True, encoding="utf-8", errors="replace", timeout=240, env=env, cwd=root,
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
        resources = bundle / "Contents/Resources"
        resources.mkdir(parents=True)
        (resources / "fixture.txt").write_text("A resource covered by the signature.", encoding="utf-8")
        info = bundle / "Contents/Info.plist"
        info.write_bytes((ROOT / "tools/macos-app/Info.plist").read_bytes())
        executable.parent.mkdir()
        executable.write_bytes(b"launcher installed from another checkout")
        executable.chmod(0o755)

        before = bundle_state(bundle)
        result = gradle()
        check("default installDist builds the distribution without touching the installed bundle or logs",
              result.returncode == 0 and (root / "build/install/fixture/bin/fixture").is_file()
              and ":installMacLauncher" not in result.stdout and bundle_state(bundle) == before
              and not logs.exists(), result)

        missing = home / "Applications/Missing.app"
        result = gradle(missing)
        check("an explicit target with no Info.plist is skipped",
              result.returncode == 0 and ":installMacLauncher SKIPPED" in result.stdout
              and not missing.exists() and not logs.exists(), result)

        result = gradle(bundle)
        if sys.platform != "darwin":
            check("an explicit bundle is skipped outside macOS",
                  result.returncode == 0 and ":installMacLauncher SKIPPED" in result.stdout
                  and bundle_state(bundle) == before and not logs.exists(), result)
            return
        check("installDist compiles the launcher into the requested bundle",
              result.returncode == 0 and launched() == f"one {root}" and logs.is_dir(), result)
        signed("initial install seals the bundle")

        result = gradle(bundle)
        check("an unchanged launcher is not rebuilt",
              result.returncode == 0 and ":installMacLauncher UP-TO-DATE" in result.stdout, result)

        source.write_text(LAUNCHER % "two", encoding="utf-8")
        result = gradle(bundle)
        check("a changed launcher is installed again",
              result.returncode == 0 and launched() == f"two {root}", result)
        signed("replacing the launcher re-signs the bundle")

        metadata = plistlib.loads(info.read_bytes())
        metadata["CFBundleDisplayName"] = "Assembly Studio fixture"
        info.write_bytes(plistlib.dumps(metadata))
        verification = signature()
        check("changing bundle metadata invalidates the old signature",
              verification.returncode != 0, verification)
        result = gradle(bundle)
        check("changing only Info.plist reruns the launcher task",
              result.returncode == 0 and ":installMacLauncher UP-TO-DATE" not in result.stdout, result)
        signed("the Info.plist update is signed")

        executable.write_bytes(b"left over from an older install")
        result = gradle(bundle)
        check("a launcher in the bundle that differs from the build is replaced",
              result.returncode == 0 and launched() == f"two {root}", result)
        signed("restoring a replaced executable repairs the bundle signature")

        source.write_text("this is not C\n", encoding="utf-8")
        result = gradle(bundle)
        check("a launcher that does not compile fails the build and keeps the installed one",
              result.returncode != 0 and "Could not compile the app launcher" in result.stdout
              and launched() == f"two {root}" and not (executable.parent / "AssemblyStudio.new").exists(),
              result)
        signed("a compiler failure preserves the previously signed bundle")


main()
