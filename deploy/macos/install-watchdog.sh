#!/bin/zsh
# Installs the system watchdog: a launchd daemon that runs as root every
# minute and starts the owner's collector again when it was stopped. Run once
# with sudo after install-desktop.sh, and again after changing guard.go:
#
#   sudo deploy/macos/install-watchdog.sh
#
# Telemetry itself stays the owner's ordinary app. The watchdog runs a copy
# of the collector program that only root can change, so no program the
# owner (or anything running as them) can write ever runs as root.
set -euo pipefail

[[ $EUID -eq 0 && -n "${SUDO_UID:-}" ]] || { echo "run with sudo from the owner's account" >&2; exit 1; }
here="${0:A:h}"
owner_home=$(dscl . -read "/Users/$SUDO_USER" NFSHomeDirectory | awk '{print $2}')
# The collector itself: the app's helper since the menu bar app, before it
# the app's own program.
app="$owner_home/Applications/Telemetry Desktop.app/Contents/Helpers/telemetry-desktop"
[[ -x "$app" ]] || app="$owner_home/Applications/Telemetry Desktop.app/Contents/MacOS/telemetry-desktop"
job="$owner_home/Library/LaunchAgents/com.rime.telemetry.desktop.plist"
label="com.rime.telemetry.watchdog"
[[ -x "$app" && -f "$job" ]] || { echo "install the collector first (deploy/macos/install-desktop.sh)" >&2; exit 1; }

install -d -o root -g wheel -m 755 /Library/PrivilegedHelperTools "/Library/Application Support/Telemetry" "/Library/Application Support/Telemetry/policies" "/Library/Managed Preferences"
install -o root -g wheel -m 755 "$app" /Library/PrivilegedHelperTools/telemetry-watchdog
# The app is put back from this copy if the owner's is gone.
rm -rf "/Library/Application Support/Telemetry/Telemetry Desktop.app"
ditto "$owner_home/Applications/Telemetry Desktop.app" "/Library/Application Support/Telemetry/Telemetry Desktop.app"
chown -R root:wheel "/Library/Application Support/Telemetry/Telemetry Desktop.app"
# The way out, kept where it can always be found.
install -o root -g wheel -m 755 "$here/remove-watchdog.sh" "/Library/Application Support/Telemetry/remove-watchdog.sh"
# The job file is put back from this copy if the owner's is deleted.
install -o root -g wheel -m 644 "$job" "/Library/Application Support/Telemetry/com.rime.telemetry.desktop.plist"
# Helium and the other Chromium browsers install the extension by policy so it
# cannot be removed in chrome://extensions; the watchdog puts every kept policy
# back if it is changed or deleted.
install -o root -g wheel -m 644 "$here/helium-policy.plist" "/Library/Application Support/Telemetry/helium-policy.plist"
for browser in net.imput.helium com.google.Chrome org.chromium.Chromium com.brave.Browser com.microsoft.Edge com.ardia.browser; do
  install -o root -g wheel -m 644 "$here/helium-policy.plist" "/Library/Application Support/Telemetry/policies/$browser.plist"
  install -o root -g wheel -m 644 "$here/helium-policy.plist" "/Library/Managed Preferences/$browser.plist"
done
# LibreWolf and Firefox read enterprise policy from the managed preferences
# for their bundle ID, which they trust when root owns the file; an MDM
# profile writes the same file. It force-installs the Firefox package from
# the collector, keeping the browser's own extension settings beside it. Not
# the policies.json inside the app: that is part of the app's signature, and
# LibreWolf ships its own there, which each update replaces. Firefox itself
# installs only a package Mozilla signed. The policy is made by the copy of
# the collector only root can change.
xpi="$owner_home/Library/Application Support/Telemetry/extension.xpi"
if [[ -f "$xpi" ]]; then
  for bundle name in net.librewolf.librewolf LibreWolf org.mozilla.firefox Firefox; do
    found=""
    for dir in /Applications "$owner_home/Applications"; do
      [[ -d "$dir/$name.app" ]] && found="$dir/$name.app"
    done
    [[ -n "$found" ]] || continue
    [[ "$bundle" != org.mozilla.firefox ]] || grep -qa META-INF/mozilla.rsa "$xpi" || continue
    policy=$(mktemp)
    if /Library/PrivilegedHelperTools/telemetry-watchdog browser-policy -mac -xpi "$xpi" \
        -base "$found/Contents/Resources/distribution/policies.json" > "$policy" &&
        plutil -convert xml1 -o "$policy.plist" "$policy"; then
      install -o root -g wheel -m 644 "$policy.plist" "/Library/Application Support/Telemetry/policies/$bundle.plist"
      install -o root -g wheel -m 644 "$policy.plist" "/Library/Managed Preferences/$bundle.plist"
    else
      echo "could not write the $name policy" >&2
    fi
    rm -f "$policy" "$policy.plist"
  done
fi
sed -e "s#__UID__#$SUDO_UID#" -e "s#__HOME__#$owner_home#" "$here/$label.plist" > "/Library/LaunchDaemons/$label.plist"
chown root:wheel "/Library/LaunchDaemons/$label.plist"
chmod 644 "/Library/LaunchDaemons/$label.plist"

launchctl bootout "system/$label" 2>/dev/null || true
while launchctl print "system/$label" >/dev/null 2>&1; do sleep 0.5; done
launchctl bootstrap system "/Library/LaunchDaemons/$label.plist"
sleep 2
tail -3 /Library/Logs/telemetry-watchdog.log 2>/dev/null || true
echo "watchdog installed; it checks the collector every minute"
echo "To remove it: sudo zsh '/Library/Application Support/Telemetry/remove-watchdog.sh' (ask once, run it again a day later)"
