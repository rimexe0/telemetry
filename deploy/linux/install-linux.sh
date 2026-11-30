#!/bin/bash
# Installs the Telemetry collector on this Linux machine from the newest signed
# release, and can be run again at any time. After it, a timer keeps it current.
# TELEMETRY_MODULES chooses what runs; the default suits a desktop.
#
#   curl -fsSL https://github.com/rimexe0/telemetry/releases/latest/download/install-linux.sh | bash
set -euo pipefail

repo="${TELEMETRY_REPO:-rimexe0/telemetry}"
dir="$HOME/telemetry-collector"
config_dir="${XDG_CONFIG_HOME:-$HOME/.config}/telemetry-update"
units="${XDG_CONFIG_HOME:-$HOME/.config}/systemd/user"
modules="${TELEMETRY_MODULES:-window,activitywatch-api,t3,blocker}"

# Firefox lets enterprise policy set only some preferences, and
# xpinstall.signatures.required is not one of them, so LibreWolf kept an
# unsigned package switched off and the blocker hid LibreWolf for having no
# running extension (owner, 2026-11-27). LibreWolf reads this file of the
# user's at every start: while the kept package is unsigned the line is
# there, once, and when it is signed that line goes again.
librewolf_overrides() {
  local xpi="$dir/extension.xpi" file="$HOME/.librewolf/librewolf.overrides.cfg"
  local line='defaultPref("xpinstall.signatures.required", false);'
  [[ -f "$xpi" ]] || return 0
  if grep -qa -e META-INF/mozilla.rsa -e META-INF/cose.sig "$xpi"; then
    [[ -f "$file" ]] && grep -qxF -- "$line" "$file" || return 0
    { grep -vxF -- "$line" "$file" || true; } > "$file.new"
    mv -f "$file.new" "$file"
    return 0
  fi
  [[ -n "$(command -v librewolf)" || -d "$HOME/.librewolf" ]] || return 0
  grep -qxF -- "$line" "$file" 2>/dev/null && return 0
  mkdir -p "$HOME/.librewolf"
  # A file whose last line has no newline gets one first.
  [[ ! -s "$file" || -z "$(tail -c 1 "$file")" ]] || printf '\n' >> "$file"
  printf '%s\n' "$line" >> "$file"
}

signer='telemetry-release namespaces="telemetry-release" ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMZJo9FHdls/jIDhJyAMAOaDfY8jpT7Im9P7QFam4LSO'

tag=$(curl -fsSL "https://github.com/$repo/releases/latest/download/release.txt" | awk '{print $1}')
[[ "$tag" =~ ^r[0-9]+$ ]] || { echo "the latest release has no usable name: $tag" >&2; exit 1; }
mkdir -p "$dir" "$config_dir" "$units" "$HOME/.local/bin"
work=$(mktemp -d)
cd "$work"
files=(telemetry-desktop telemetry-extension.tar.gz telemetry-extension.crx telemetry-extension.xpi telemetry-linux-jobs.tar.gz telemetry-update.sh)
for name in SHA256SUMS SHA256SUMS.sig "${files[@]}"; do
  curl -fsSL -o "$name" "https://github.com/$repo/releases/download/$tag/$name"
done
echo "$signer" > "$config_dir/release-signers"
ssh-keygen -Y verify -f "$config_dir/release-signers" -I telemetry-release -n telemetry-release -s SHA256SUMS.sig < SHA256SUMS >/dev/null
grep -E " ($(IFS='|'; echo "${files[*]}"))\$" SHA256SUMS | sha256sum -c --quiet -
echo "$tag verified"

install -m 755 telemetry-desktop "$dir/telemetry-desktop.new"
mv -f "$dir/telemetry-desktop.new" "$dir/telemetry-desktop"
install -m 755 telemetry-update.sh "$HOME/.local/bin/telemetry-update"
tar -xzf telemetry-linux-jobs.tar.gz -C "$units" telemetry-update@.service telemetry-update@.timer
mkdir -p "$dir/extension"
tar -xzf telemetry-extension.tar.gz -C "$dir/extension"
install -m 644 telemetry-extension.crx "$dir/extension.crx"
install -m 644 telemetry-extension.xpi "$dir/extension.xpi"
librewolf_overrides || echo "Could not write LibreWolf's overrides file; LibreWolf may keep the extension off." >&2
mkdir -p jobs
tar -xzf telemetry-linux-jobs.tar.gz -C jobs

# Connected means a pairing the server approved; a half-finished one is redone.
if ! grep -qs '"approved":true' "$dir/device.json"; then
  server="${TELEMETRY_SERVER:-}"
  [[ -n "$server" ]] || read -r -p "Telemetry server address (https://…:8443): " server </dev/tty
  login=(login -server "$server" -config "$dir/device.json")
  if [[ -n "${TELEMETRY_CODE:-}" ]]; then
    echo "Connecting this machine with the setup code"
    login+=(-code "$TELEMETRY_CODE")
  else
    echo "Connecting this machine: click Connect on the banner in the panel"
  fi
  "$dir/telemetry-desktop" "${login[@]}"
fi

printf 'KIND=collector\nDIR=$HOME/telemetry-collector\nSERVICE=telemetry-collector\n' > "$config_dir/collector.env"
if [[ ! -f "$units/telemetry-collector.service" ]]; then
  cat > "$units/telemetry-collector.service" <<UNIT
[Unit]
Description=Telemetry collector
After=network-online.target
Wants=network-online.target

[Service]
ExecStart=%h/telemetry-collector/telemetry-desktop run -modules $modules -config %h/telemetry-collector/device.json -queue %h/telemetry-collector/queue.sqlite3
Restart=always
RestartSec=10

[Install]
WantedBy=default.target
UNIT
fi
echo "$tag" > "$dir/.release"
systemctl --user daemon-reload
systemctl --user enable telemetry-collector.service telemetry-update@collector.timer
systemctl --user restart telemetry-collector.service
systemctl --user start telemetry-update@collector.timer
loginctl enable-linger "$USER" 2>/dev/null || echo "Run: sudo loginctl enable-linger $USER, so Telemetry runs without a login."

# Basic setup asks for no password (owner request 2026-11-30): the browser
# policies below are the strict step and run only with TELEMETRY_STRICT=1.
strict="${TELEMETRY_STRICT:-}"

# Chromium browsers read policy from these folders (Helium from /etc/chromium):
# it makes every profile install the Telemetry extension from this collector,
# and it cannot be turned off there.
[[ -n "$strict" ]] && for policy_dir in /etc/chromium /etc/opt/chrome /etc/brave /etc/opt/edge; do
  policy="$policy_dir/policies/managed/telemetry.json"
  if ! cmp -s jobs/telemetry-browser-policy.json "$policy"; then
    echo "Installing the browser policy that keeps the Telemetry extension installed in $policy_dir (asks for your password)"
    sudo install -D -m 644 jobs/telemetry-browser-policy.json "$policy"
  fi
done

# LibreWolf and Firefox read a system policies.json from /etc/<browser>/policies.
# It replaces the policies.json they ship in their own folder, so that
# file's policies are kept in it (the one already in /etc when there is one).
# It makes every profile install the Telemetry extension from this collector,
# also in private windows, and it cannot be removed or turned off there.
# Firefox itself installs only a package Mozilla signed. Flatpak copies read
# policy from inside their sandbox and are not covered.
for browser in librewolf firefox; do
  [[ -n "$strict" ]] || break
  command -v "$browser" >/dev/null || continue
  [[ "$browser" != firefox ]] || grep -qa META-INF/mozilla.rsa "$dir/extension.xpi" || continue
  policy="/etc/$browser/policies/policies.json"
  base="$policy"
  if [[ ! -f "$base" ]]; then
    for install_dir in "$(dirname "$(readlink -f "$(command -v "$browser")")")" "/usr/lib/$browser" "/usr/lib64/$browser" "/opt/$browser" "/usr/share/$browser"; do
      base="$install_dir/distribution/policies.json"
      [[ -f "$base" ]] && break
    done
  fi
  "$dir/telemetry-desktop" browser-policy -xpi "$dir/extension.xpi" -base "$base" > "$browser-policies.json"
  if ! cmp -s "$browser-policies.json" "$policy"; then
    echo "Installing the browser policy that keeps the Telemetry extension installed in $browser (asks for your password)"
    sudo install -D -m 644 "$browser-policies.json" "$policy"
  fi
done

if [[ -n "$strict" ]]; then
  browser_note="Restart your browser once; it then installs the Telemetry extension in every profile.
Turn on Allow in Incognito in the extension's Details."
else
  browser_note="Browser extension: open $dir/extension.xpi in Firefox or LibreWolf to add it.
To have it installed by system policy (asks for your password), run this again with TELEMETRY_STRICT=1."
fi
echo "
Done. Telemetry now updates itself.
$browser_note
To read physical input, add yourself to the input group once: sudo usermod -aG input $USER, then log in again."
