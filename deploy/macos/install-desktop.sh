#!/bin/zsh
# Builds Telemetry Desktop.app (the menu bar app with the collector as its
# helper, see mac/build-app.sh), signs it with the local signing identity and
# restarts the launchd job. macOS grants Accessibility to the app bundle; the
# stable signature keeps that permission across updates.
set -euo pipefail

repo="${0:A:h:h:h}"
root="$HOME/Library/Application Support/Telemetry"
signing="$root/signing"
keychain="$signing/telemetry-signing.keychain-db"
app="$HOME/Applications/Telemetry Desktop.app"
label="com.rime.telemetry.desktop"

cd "$repo"
security unlock-keychain -p "$(cat "$signing/keychain-password")" "$keychain"
# The menu bar app with the collector inside it as its helper.
staging="$(mac/build-app.sh "$(mktemp -d)" "local-$(git rev-parse --short HEAD)" "$keychain" | tail -1)"
mkdir -p "$HOME/Applications"
rm -rf "$app"
mv "$staging" "$app"
rmdir "${staging:h}"

# This machine's relay address and key, kept out of the repository.
[[ -f deploy/macos/local.env ]] && source deploy/macos/local.env
wanted="$(mktemp)"
sed -e "s#https://relay.example.com#${TELEMETRY_RELAY:-https://relay.example.com}#" \
  ${TELEMETRY_RELAY_KEY:+-e "s#<string>BDQA[^<]*</string>#<string>$TELEMETRY_RELAY_KEY</string>#"} \
  deploy/macos/$label.plist > "$wanted"
plist="$HOME/Library/LaunchAgents/$label.plist"
cmp -s "$wanted" "$plist" || cp "$wanted" "$plist"
# launchd ties a loaded job to its program's code signature and will not
# start a rebuilt app until the job is loaded again, so always reload it.
launchctl bootout "gui/$(id -u)/$label" 2>/dev/null || true
# bootout returns before the job is gone.
while launchctl print "gui/$(id -u)/$label" >/dev/null 2>&1; do sleep 0.5; done
# The system watchdog may have loaded it again in the meantime.
launchctl bootstrap "gui/$(id -u)" "$plist" || launchctl print "gui/$(id -u)/$label" >/dev/null
# The guard starts the collector again within a minute if it is unloaded.
guard="com.rime.telemetry.guard"
guard_plist="$HOME/Library/LaunchAgents/$guard.plist"
cmp -s deploy/macos/$guard.plist "$guard_plist" || cp deploy/macos/$guard.plist "$guard_plist"
# It runs the same app, so it is reloaded for the same reason.
launchctl bootout "gui/$(id -u)/$guard" 2>/dev/null || true
while launchctl print "gui/$(id -u)/$guard" >/dev/null 2>&1; do sleep 0.5; done
launchctl bootstrap "gui/$(id -u)" "$guard_plist" || launchctl print "gui/$(id -u)/$guard" >/dev/null
# The updater installs signed GitHub releases from now on.
mkdir -p "$root/bin"
install -m 755 deploy/macos/telemetry-update.sh "$root/bin/telemetry-update"
install -m 644 deploy/release-signers "$root/release-signers"
updater="com.rime.telemetry.update"
updater_plist="$HOME/Library/LaunchAgents/$updater.plist"
if ! cmp -s deploy/macos/$updater.plist "$updater_plist"; then
  cp deploy/macos/$updater.plist "$updater_plist"
  launchctl bootout "gui/$(id -u)/$updater" 2>/dev/null || true
  while launchctl print "gui/$(id -u)/$updater" >/dev/null 2>&1; do sleep 0.5; done
  launchctl bootstrap "gui/$(id -u)" "$updater_plist"
fi
echo "installed $(codesign -dr - "$app" 2>&1 | tail -1)"
