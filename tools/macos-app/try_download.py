#!/usr/bin/env python3
"""Tries a disk image of Assembly Studio on a clean Mac, the way a person who downloads it would.

    tools/macos-app/try_download.py build/mac-app/Assembly-Studio-0.5.0-macos-arm64.dmg

The Mac is a new virtual machine with no Java, which is deleted afterwards. The image gets the mark
a browser leaves on a download, so macOS checks it for Apple's notarization. Then the app is
installed and opens a small world with the engine it comes with. This needs Tart, and downloads the
macOS image of tools/window-tests, about 34 GB, if this Mac does not have it.
"""

import argparse
import pathlib
import shutil
import subprocess
import sys
import textwrap

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools/window-tests"))
import run as machine  # noqa: E402  The virtual machine code of the window tests.

NAME = "studio-download-test"

# The setting a new Mac has, "App Store & Known Developers". The image comes with every check off,
# and macOS no longer has a command that turns on this one.
SETTINGS = """
sudo -n spctl --global-enable
sudo -n sqlite3 /var/db/SystemPolicyConfiguration/SystemPolicy \
  "update authority set disabled = 0 where label like '%Developer ID%'"
"""

DOWNLOAD = """
[ "$(spctl --status --verbose | grep -c enabled)" = 2 ] || { echo "macOS is not checking downloads."; exit 1; }
! /usr/libexec/java_home >/dev/null 2>&1 || { echo "This Mac has Java."; exit 1; }
cd ~/Downloads
cat > studio.dmg
xattr -w com.apple.quarantine "0081;$(printf %x $(date +%s));Safari;$(uuidgen)" studio.dmg
"""

# A refusal opens a dialog that `open` waits for, so it runs beside this.
INSTALL = """
cd ~/Downloads
app="/Applications/Assembly Studio.app"
notarized() {
  spctl --assess -vv "$@" 2>&1 | tee /tmp/answer
  grep -q ': accepted' /tmp/answer && grep -q 'source=Notarized Developer ID' /tmp/answer
}
notarized --type open --context context:primary-signature studio.dmg
open studio.dmg > /tmp/open.log 2>&1 &
# The folder is there a moment before the image is mounted on it, so this looks for the app.
image="/Volumes/Assembly Studio/Assembly Studio.app"
for i in {1..40}; do [ -d "$image" ] && break; sleep 1; done
[ -d "$image" ] || { echo "macOS did not open the disk image."; cat /tmp/open.log; exit 1; }
cp -R "$image" /Applications/
notarized --type execute "$app"
"$app/Contents/app/engine/ae" --version
"""

WORLD = """
set -e
mkdir -p ~/world ~/.config/assembly-studio
cd ~/world
"/Applications/Assembly Studio.app/Contents/app/engine/ae" world create download_test \\
  --assembly room --dimension minecraft:overworld --min 0,0,0 --max 15,15,15
cat > ~/.config/assembly-studio/preferences.properties <<END
version=1
recent.count=0
site.count=1
site.0.path=$HOME/world
site.0.trust=trusted
END
"""

# macOS asks once whether to open an app from the internet, which no script can answer. This is the
# mark it leaves on the app when a person clicks Open.
OPEN = """
app="/Applications/Assembly Studio.app"
logs="$HOME/Library/Logs/Assembly Studio"
# Studio's own log. The launcher's runtime.log beside it says why a start failed.
says() { grep -rhE --include='studio-*.log' "$1" "$logs" 2>/dev/null; }
mark=$(xattr -p com.apple.quarantine "$app")
xattr -w com.apple.quarantine "01c1;${mark#*;}" "$app"
open "$app" --args --site ~/world > /tmp/open.log 2>&1 &
for i in {1..60}; do
  says 'stage=first-window-shown' >/dev/null && says 'engine ready' >/dev/null && break
  sleep 1
done
says 'first-window-shown|engine ready'
says 'stage=first-window-shown' >/dev/null && says 'engine ready' >/dev/null || {
  echo "Studio did not open the world."; cat /tmp/open.log "$logs"/*.log; exit 1
}
ps -axo command | grep -q "^$app/Contents/app/engine/jdk/bin/java .*Main serve" || {
  echo "Studio is not using the engine it comes with."; exit 1
}
"""


def guest(script, failure, **options):
    options.setdefault("stdin", subprocess.DEVNULL)
    if machine.guest(textwrap.dedent(script), **options).returncode != 0:
        sys.exit(failure)


def try_download(image):
    if shutil.which("tart") is None:
        sys.exit("This needs Tart: brew install cirruslabs/cli/tart")
    machine.MACHINE = NAME
    if machine.exists():
        sys.exit(f"The machine {NAME} is left from another run. Remove it with: tart delete {NAME}")
    print("Starting a clean Mac.", flush=True)
    machine.tart("clone", machine.IMAGE, NAME, check=True)
    process = None
    try:
        process = machine.start()
        guest(SETTINGS, "The clean Mac did not take a new Mac's settings.")
        machine.stop(process)
        process = machine.start()
        with image.open("rb") as file:
            guest(DOWNLOAD, "The clean Mac is not ready.", stdin=file)
        guest(INSTALL, "A Mac refuses this download.")
        guest(WORLD, "The app's ae did not create a world on the clean Mac.")
        guest(OPEN, "The installed app does not work.")
    finally:
        if process:
            machine.stop(process)
        machine.tart("delete", NAME)
    print(f"{image.name} installs and opens a world on a clean Mac.")


def main():
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("image", type=pathlib.Path, help="the disk image package.py built")
    try_download(parser.parse_args().image.resolve(strict=True))


if __name__ == "__main__":
    main()
