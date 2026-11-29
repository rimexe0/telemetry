#!/bin/zsh
# Builds "Telemetry Desktop.app": the SwiftUI menu bar app as its main
# program (Contents/MacOS/telemetry-desktop) and the Go collector as its
# supervised helper (Contents/Helpers/telemetry-desktop). Collector
# commands (guard, login, permissions, …) given to the main program run the
# helper, so launchd jobs and installers call the same path as before.
#
#   mac/build-app.sh <output dir> [version] [keychain]
#
# With a keychain, both programs are signed with its "Telemetry Desktop
# Signing" identity: macOS keeps Accessibility for the bundle ID and that
# certificate, and the helper's access is the app's.
set -euo pipefail

repo="${0:A:h:h}"
out="${1:?output directory}"
version="${2:-dev}"
keychain="${3:-}"
app="$out/Telemetry Desktop.app"

cd "$repo"
swift build -c release --package-path mac --disable-sandbox
built="$(swift build -c release --package-path mac --disable-sandbox --show-bin-path)/TelemetryDesktop"

mkdir -p "$app/Contents/MacOS" "$app/Contents/Helpers" "$app/Contents/Resources"
cp deploy/macos/TelemetryDesktop/Info.plist "$app/Contents/Info.plist"
plutil -replace CFBundleShortVersionString -string "$version" "$app/Contents/Info.plist"
install -m 755 "$built" "$app/Contents/MacOS/telemetry-desktop"
go build -trimpath -ldflags "-X main.collectorVersion=telemetry-desktop/$version" -o "$app/Contents/Helpers/telemetry-desktop" ./cmd/telemetry-desktop

# The Dock icon, shown while the plan or review window is open.
iconset="$(mktemp -d)/Telemetry.iconset"
mkdir -p "$iconset"
for size in 16 32 128 256 512; do
  sips -z $size $size web/static/icon-512.png --out "$iconset/icon_${size}x${size}.png" >/dev/null
  sips -z $((size * 2)) $((size * 2)) web/static/icon-512.png --out "$iconset/icon_${size}x${size}@2x.png" >/dev/null
done
iconutil -c icns "$iconset" -o "$app/Contents/Resources/Telemetry.icns"

if [[ -n "$keychain" ]]; then
  identity=$(security find-identity -p codesigning "$keychain" | awk '/Telemetry Desktop Signing/ {print $2; exit}')
  # Nested code first, then the bundle.
  codesign -f --keychain "$keychain" -s "$identity" -i cyou.rime.telemetry.desktop.collector "$app/Contents/Helpers/telemetry-desktop"
  codesign -f --keychain "$keychain" -s "$identity" "$app"
else
  codesign -f -s - "$app/Contents/Helpers/telemetry-desktop"
  codesign -f -s - "$app"
fi
echo "$app"
