#!/bin/sh
# Installs or refreshes "Assembly Studio.app" in ~/Applications for this checkout. The bundle
# starts this checkout's distribution in build/install. Run this script again after moving the
# checkout or changing the compiled launcher, bundle metadata or Java toolchain.
set -e
cd "$(dirname "$0")/../.."
logs="$HOME/Library/Logs/Assembly Studio"
bundle="$HOME/Applications/Assembly Studio.app"
mkdir -p "$logs" "$bundle/Contents/MacOS"
if ! cmp -s tools/macos-app/Info.plist "$bundle/Contents/Info.plist"; then
  cp tools/macos-app/Info.plist "$bundle/Contents/Info.plist"
fi
# The explicit target opts in to compiling the launcher and signing the bundle.
./gradlew -q :installDist "-PmacAppBundle=$bundle"
echo "Installed $bundle"
echo "Studio logs to the newest studio-*.log in $logs; runtime.log there says why a start failed."
