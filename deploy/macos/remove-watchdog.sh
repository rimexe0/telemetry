#!/bin/zsh
# Takes out the system watchdog and the browser policies it installed, a day
# after it is first asked to:
#
#   sudo zsh "/Library/Application Support/Telemetry/remove-watchdog.sh"
#
# Run it once to ask, and again a day later. The wait is there so that it is
# never done in the moment (owner request 2027-01-02). If Telemetry itself is
# broken and in the way, there is no wait:
#
#   sudo zsh "/Library/Application Support/Telemetry/remove-watchdog.sh" --broken
#
# Everything is moved to one folder, so nothing is lost.
set -euo pipefail

[[ $EUID -eq 0 ]] || { echo "run with sudo" >&2; exit 1; }
label="com.rime.telemetry.watchdog"
kept="/Library/Application Support/Telemetry"
asked="$kept/remove-asked"
wait=$(( 24 * 3600 ))

if [[ "${1:-}" != --broken ]]; then
  if [[ ! -f "$asked" ]]; then
    date +%s > "$asked"
    echo "Asked. Run this again after $(date -r $(( $(date +%s) + wait )) '+%A %H:%M')."
    exit 0
  fi
  ready=$(( $(<"$asked") + wait ))
  if (( $(date +%s) < ready )); then
    echo "It can be taken out from $(date -r $ready '+%A %H:%M')."
    exit 0
  fi
fi

aside="/Library/Application Support/Telemetry taken out $(date '+%Y-%m-%d %H%M%S')"
mkdir -p "$aside/policies"
launchctl bootout "system/$label" 2>/dev/null || true
for file in "/Library/LaunchDaemons/$label.plist" /Library/PrivilegedHelperTools/telemetry-watchdog; do
  [[ -e "$file" ]] && mv "$file" "$aside/"
done
# Only the policies that install Telemetry's own extension.
for policy in "/Library/Managed Preferences"/*.plist(N); do
  if plutil -convert xml1 -o - "$policy" 2>/dev/null | grep -qE "127\.0\.0\.1:5600/api/telemetry/extension\.(xml|xpi)"; then
    mv "$policy" "$aside/policies/"
  fi
done
mv "$kept" "$aside/kept"
echo "The watchdog is out. Telemetry is an ordinary app again and can be quit or deleted; restart your browsers once."
echo "What was taken out is in: $aside"
