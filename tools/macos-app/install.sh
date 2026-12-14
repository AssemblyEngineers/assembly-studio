#!/bin/sh
# Installs "Assembly Studio.app" in ~/Applications for this checkout, so Studio can be opened from
# Finder, Spotlight or the Dock. The bundle starts the build that `./gradlew :installDist`
# leaves in build/install, so it never needs reinstalling after a build; run this again only
# when the checkout moves or the bundle metadata changes. Gradle seals the bundle after any
# launcher or Info.plist change.
set -e
cd "$(dirname "$0")/../.."
logs="$HOME/Library/Logs/Assembly Studio"
bundle="$HOME/Applications/Assembly Studio.app"
mkdir -p "$logs" "$bundle/Contents/MacOS"
if ! cmp -s tools/macos-app/Info.plist "$bundle/Contents/Info.plist"; then
  cp tools/macos-app/Info.plist "$bundle/Contents/Info.plist"
fi
./gradlew -q :installDist "-PmacAppBundle=$bundle"
echo "Installed $bundle"
echo "Each launch writes its own log in $logs; runtime.log points at the latest."
