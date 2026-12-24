#!/usr/bin/env python3
"""Builds the "Assembly Studio" app that people download, and the disk image it comes in.

The app needs nothing else on the Mac. It holds Studio, a packaged `ae` for Apple silicon, and the
Java runtime from that package, which Studio runs on as well.

    tools/macos-app/package.py --engine ae-0.5.0-macos-arm64.tar.gz
        an app for this Mac, to try the packaging
    tools/macos-app/package.py --engine ae-0.5.0-macos-arm64.tar.gz \\
        --sign "Developer ID Application" --notarize assembly-studio
        an app and a disk image that open on any Mac

--notarize names credentials saved in the keychain once with `xcrun notarytool store-credentials`.
Everything is written to build/mac-app. The version is studioVersion in gradle.properties.
"""

import argparse
import concurrent.futures
import hashlib
import json
import os
import pathlib
import plistlib
import shlex
import shutil
import subprocess
import sys
import tarfile
import tempfile
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[2]
SOURCES = ROOT / "tools/macos-app"
# How Finder shows the disk image, see window.py there.
WINDOW = SOURCES / "image"
OUTPUT = ROOT / "build/mac-app"
ICONS = ROOT / "app/src/main/resources/org/assemblyengine/studio/brand"
NAME = "Assembly Studio"
IDENTIFIER = "org.assemblyengine.studio"
# The oldest macOS the Java runtime and the graphics libraries both support.
OLDEST_MACOS = "12.0"
MACH_O = (b"\xcf\xfa\xed\xfe", b"\xca\xfe\xba\xbe")


def run(*command, **options):
    return subprocess.run([str(part) for part in command], check=True, **options)


def version():
    for line in (ROOT / "gradle.properties").read_text(encoding="utf-8").splitlines():
        key, _, value = line.partition("=")
        if key.strip() == "studioVersion":
            return value.strip()
    sys.exit("gradle.properties has no studioVersion.")


def native(path):
    """Whether a file is machine code. A Java class starts like a universal binary does."""
    if path.is_symlink() or not path.is_file() or path.suffix == ".class":
        return False
    with path.open("rb") as file:
        return file.read(4) in MACH_O


class Signer:
    def __init__(self, identity):
        self.identity = identity
        self.local = identity == "-"

    def sign(self, path, runs_java=False):
        command = ["/usr/bin/codesign", "--force", "--sign", self.identity]
        # Apple notarizes only the hardened runtime. It loads only libraries of the same team, and
        # a signature for this Mac names no team, so that one leaves it off.
        if not self.local:
            command += ["--options", "runtime", "--timestamp"]
            if runs_java:
                command += ["--entitlements", SOURCES / "java.entitlements"]
        # It announces each signature it replaces, which only matters beside a failure.
        done = subprocess.run([*map(str, command), str(path)], capture_output=True, text=True)
        if done.returncode:
            sys.exit(f"Could not sign {path}.\n{done.stderr}")

    def sign_all(self, work):
        # A signature waits for Apple's time server, so several wait at once.
        with concurrent.futures.ThreadPoolExecutor(8) as pool:
            list(pool.map(lambda item: self.sign(*item), work))


def unpack_studio(app):
    """Puts Studio's libraries and example in the app and returns its java arguments."""
    run(ROOT / "gradlew", "-q", ":distTar", cwd=ROOT)
    with tempfile.TemporaryDirectory(prefix="studio-package-") as temp:
        with tarfile.open(ROOT / "build/distributions/assembly-studio.tar") as archive:
            archive.extractall(temp, filter="data")
        studio = pathlib.Path(temp) / "assembly-studio"
        for folder in ("lib", "demo"):
            shutil.move(studio / folder, app / folder)
        script = (studio / "bin/assembly-studio").read_text(encoding="utf-8").splitlines()

    def assigned(name):
        values = [line[len(name) + 1 :] for line in script if line.startswith(name + "=$APP_HOME")
                  or line.startswith(name + "='")]
        if len(values) != 1:
            sys.exit(f"Gradle's start script does not set {name} as this expects.")
        return values[0]

    main = [line.strip(" \\") for line in script if line.strip().endswith("StudioMain \\")]
    if len(main) != 1:
        sys.exit("Gradle's start script does not name the main class as this expects.")
    options = shlex.split(shlex.split(assigned("DEFAULT_JVM_OPTS"))[0])
    return [*options, "-cp", assigned("CLASSPATH"), main[0]]


def unpack_engine(package, app):
    with tempfile.TemporaryDirectory(prefix="studio-engine-") as temp:
        with tarfile.open(package) as archive:
            archive.extractall(temp, filter="data")
        roots = list(pathlib.Path(temp).iterdir())
        if len(roots) != 1 or not (roots[0] / "ae").is_file():
            sys.exit(f"{package} is not a packaged ae.")
        shutil.move(roots[0], app / "engine")
    engine = app / "engine"
    if subprocess.run(["/usr/bin/lipo", engine / "jdk/bin/java", "-verify_arch", "arm64"]).returncode:
        sys.exit(f"{package} is not the package for Apple silicon.")
    return engine


def sign_libraries(jars, signer):
    """Signs the native libraries in the jars, which Apple looks into and the app's Java checks."""
    for jar in jars:
        with zipfile.ZipFile(jar) as archive:
            names = [name for name in archive.namelist() if name.endswith((".dylib", ".jnilib"))]
            if not names:
                continue
            with tempfile.TemporaryDirectory(prefix="studio-sign-") as temp:
                libraries = {name: pathlib.Path(archive.extract(name, temp)) for name in names}
                signer.sign_all([(path,) for path in libraries.values()])
                replaced = {name: path.read_bytes() for name, path in libraries.items()}
                # LWJGL compares the library it loads with the hash its jar gives.
                for name, content in list(replaced.items()):
                    recorded = f"META-INF/{name}.sha1"
                    if recorded in archive.namelist():
                        replaced[recorded] = hashlib.sha1(content).hexdigest().encode() + b"\n"
                signed = jar.with_suffix(".signed")
                with zipfile.ZipFile(signed, "w") as target:
                    for entry in archive.infolist():
                        content = replaced.get(entry.filename) or archive.read(entry)
                        target.writestr(entry, content, entry.compress_type)
        signed.replace(jar)


def write_icon(resources):
    with tempfile.TemporaryDirectory(suffix=".iconset") as iconset:
        for size in (16, 32, 128, 256, 512):
            shutil.copy(ICONS / f"app-icon-{size}.png", f"{iconset}/icon_{size}x{size}.png")
            if size < 512:
                shutil.copy(ICONS / f"app-icon-{size * 2}.png", f"{iconset}/icon_{size}x{size}@2x.png")
        run("/usr/bin/iconutil", "--convert", "icns", "--output", resources / "AssemblyStudio.icns", iconset)


def write_info(contents, number):
    with (SOURCES / "Info.plist").open("rb") as file:
        info = plistlib.load(file)
    info.update(
        CFBundleIdentifier=IDENTIFIER,
        CFBundleShortVersionString=number,
        CFBundleVersion=number,
        CFBundleIconFile="AssemblyStudio",
        LSApplicationCategoryType="public.app-category.developer-tools",
        LSMinimumSystemVersion=OLDEST_MACOS,
        NSLocalNetworkUsageDescription="Assembly Studio connects to the Minecraft servers you add.",
    )
    with (contents / "Info.plist").open("wb") as file:
        plistlib.dump(info, file)


def build_app(package, number, signer):
    bundle = OUTPUT / f"{NAME}.app"
    shutil.rmtree(bundle, ignore_errors=True)
    contents = bundle / "Contents"
    app, resources, programs = (contents / name for name in ("app", "Resources", "MacOS"))
    for folder in (app, resources, programs):
        folder.mkdir(parents=True)

    arguments = unpack_studio(app)
    (app / "launch").write_text("".join(f"{argument}\n" for argument in arguments), encoding="utf-8")
    engine = unpack_engine(package, app)
    shutil.copy(ROOT / "LICENSE", app / "LICENSE")
    write_icon(resources)
    write_info(contents, number)
    run("clang", "-O2", "-Wall", "-Wextra", "-Werror", "-arch", "arm64",
        f"-mmacosx-version-min={OLDEST_MACOS}", "-o", programs / "AssemblyStudio",
        SOURCES / "app-launcher.c")
    # Java starts faster from an archive of its own classes, which jlink leaves out.
    run(engine / "jdk/bin/java", "-Xshare:dump", stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    sign_libraries(sorted((app / "lib").glob("*.jar")), signer)
    code = [path for path in sorted(engine.rglob("*")) if native(path)]
    signer.sign_all([(path, os.access(path, os.X_OK) and path.suffix != ".dylib") for path in code])
    signer.sign(bundle, runs_java=True)
    run("/usr/bin/codesign", "--verify", "--deep", "--strict", bundle)
    said = run(engine / "ae", "--version", capture_output=True, text=True).stdout.strip()
    print(f"Built {bundle} with {said}.")
    return bundle


def notarize(path, profile):
    """Sends a file to Apple, waits for the answer, and stops with Apple's reasons if it refuses."""
    print(f"Waiting for Apple to notarize {path.name}.", flush=True)
    answer = subprocess.run(
        ["xcrun", "notarytool", "submit", str(path), "--keychain-profile", profile, "--wait",
         "--output-format", "json"], capture_output=True, text=True)
    try:
        result = json.loads(answer.stdout)
    except json.JSONDecodeError:
        sys.exit(f"Apple did not answer.\n{answer.stdout}{answer.stderr}")
    if result.get("status") != "Accepted":
        if "id" in result:
            run("xcrun", "notarytool", "log", result["id"], "--keychain-profile", profile)
        sys.exit(f"Apple refused {path.name}: {result.get('status') or result.get('message')}")


def notarize_app(bundle, profile):
    with tempfile.TemporaryDirectory(prefix="studio-notarize-") as temp:
        archive = pathlib.Path(temp) / f"{NAME}.zip"
        run("/usr/bin/ditto", "-c", "-k", "--keepParent", bundle, archive)
        notarize(archive, profile)
    # With the answer in the app itself, a Mac that is offline can open it the first time.
    run("xcrun", "stapler", "staple", "-q", bundle)


def build_image(bundle, number, signer):
    image = OUTPUT / f"Assembly-Studio-{number}-macos-arm64.dmg"
    image.unlink(missing_ok=True)
    with tempfile.TemporaryDirectory(prefix="studio-image-") as temp:
        run("/usr/bin/ditto", bundle, pathlib.Path(temp) / bundle.name)
        (pathlib.Path(temp) / "Applications").symlink_to("/Applications")
        pictures = pathlib.Path(temp) / ".background"
        pictures.mkdir()
        # One file with both sizes, so Finder picks the one that suits the display.
        run("/usr/bin/tiffutil", "-cathidpicheck", WINDOW / "background.png",
            WINDOW / "background@2x.png", "-out", pictures / "background.tiff",
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        shutil.copy(WINDOW / "DS_Store", pathlib.Path(temp) / ".DS_Store")
        run("/usr/bin/hdiutil", "create", "-quiet", "-fs", "HFS+", "-format", "ULFO",
            "-volname", NAME, "-srcfolder", temp, image)
    signer.sign(image)
    return image


def build(package, identity="-", profile=None):
    """Builds the app and, unless it is only for this Mac, its disk image, which it returns."""
    OUTPUT.mkdir(parents=True, exist_ok=True)
    number = version()
    signer = Signer(identity)
    bundle = build_app(package, number, signer)
    if signer.local:
        return None
    if profile:
        notarize_app(bundle, profile)
    image = build_image(bundle, number, signer)
    if profile:
        notarize(image, profile)
        run("xcrun", "stapler", "staple", "-q", image)
        run("/usr/sbin/spctl", "--assess", "--type", "execute", bundle)
    else:
        print("Without --notarize, other Macs refuse to open this image.")
    print(f"Built {image} ({image.stat().st_size / 1e6:.0f} MB).")
    return image


def main():
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--engine", type=pathlib.Path, required=True, metavar="ARCHIVE",
                        help="the packaged ae for macos-arm64, from the engine's release")
    parser.add_argument("--sign", default="-", metavar="IDENTITY",
                        help="the Developer ID Application identity in the keychain")
    parser.add_argument("--notarize", metavar="PROFILE",
                        help="the notarytool credentials saved in the keychain")
    options = parser.parse_args()
    if sys.platform != "darwin" or os.uname().machine != "arm64":
        parser.error("The app is built on a Mac with Apple silicon.")
    if options.notarize and options.sign == "-":
        parser.error("--notarize needs --sign.")
    build(options.engine.resolve(), options.sign, options.notarize)


if __name__ == "__main__":
    main()
