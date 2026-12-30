#!/bin/bash
# Puts the owner's own Mac under device management run by their own Telemetry
# server, so that browsers there keep the Telemetry extension. The server
# carries this script; run it there, as the user Telemetry runs as:
#
#   ~/telemetry/bin/telemetryd manage-mac             explain, ask, set it up
#   ~/telemetry/bin/telemetryd manage-mac --explain   only explain
#   ~/telemetry/bin/telemetryd manage-mac --remove    stop it on this server
#
# Running it again keeps the setup and makes a new profile, with an identity
# of its own: once for each Mac.
#
# Why: Chromium browsers on a Mac install an extension from outside their Web
# Store by policy only when the Mac is enrolled in MDM. Enrolled, Helium
# shows the Telemetry extension as managed by the organization and it cannot
# be switched off or removed there, as on Linux (owner request 2026-11-24).
#
# It is a serious thing to give a server, so nothing happens before a person
# at a terminal has read what it can do and typed a yes (owner 2026-12-30:
# people "should be in the control and aware what it is and what it does").
#
# NanoMDM listens on the loopback, without its remote command interface: the
# profile already carries the browser policy, so nothing ever needs to be
# sent to the Mac. Caddy, run as the owner's user, serves only the address the
# Mac enrolls at, over HTTPS on the server's tailnet address, with a
# certificate from a private CA that the profile carries. That CA is
# name-constrained to this server's tailnet name and address.
set -euo pipefail

root="$HOME/mdm"
public_port=9443

fail() { printf '\nCannot continue: %s\n' "$*" >&2; exit 1; }

explain() {
  cat <<'TEXT'

MANAGE YOUR MAC: READ THIS FIRST

What it is
  This puts your Mac under device management, run by you, on this server.
  Companies use the same thing to control work computers. Telemetry uses it
  for one thing: so its extension can't be switched off or removed inside
  the browser.

What it can do
  Whoever controls this server gets some power over that Mac.
  - It may look at, add and remove configuration profiles.
  - It may not lock or erase the Mac, read your files or install apps.
  - But a profile can do a lot by itself. It can send web traffic somewhere
    else, make the Mac trust a new certificate, or force another extension.
    The one made here only keeps Telemetry's extension, and makes the Mac
    trust a certificate for this server's own address. Someone who breaks
    into this server could try to add one that does worse.
  - macOS treats the Mac as supervised while it is managed.
  - It covers every account on that Mac, and these browsers: Chrome, Brave,
    Edge, Helium, Chromium, Ardia, LibreWolf and Firefox.

Don't use it on
  - a work or school Mac, or any Mac that is already managed;
  - a Mac that isn't yours, or that others use, unless they know and agree;
  - a server that other people can get into.

The way out
  On the Mac: System Settings, General, Device Management (macOS 13 and 14:
  Privacy & Security, Profiles), Telemetry, Remove.
  It asks for an administrator's password, and works without this server.

What this command does here
  - Downloads two programs from their own GitHub pages, NanoMDM and Caddy, and
    checks that they are exactly the versions named in this script.
  - Runs them as your user. They answer only inside your tailnet.
  - Makes one profile for one Mac. You take it from your panel, once, within
    an hour. It holds a private key, so never send it to anyone.
  Nothing is sent to the people who make Telemetry.
TEXT
  printf '\n  You can read every file first: %s\n' "$here"
}

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
case "${1:-}" in
  "") ;;
  --explain) explain; exit 0 ;;
  --remove)
    for unit in telemetry-mdm-tls telemetry-mdm; do
      systemctl --user disable --now "$unit.service" 2>/dev/null || true
    done
    rm -f "$root/enroll.mobileconfig"
    cat <<TEXT
Device management is stopped on this server.
The Mac keeps the profile until you remove it there: System Settings, General,
Device Management, Telemetry, Remove.
Its keys and records are still in $root. Delete that folder once every Mac
has removed the profile.
TEXT
    exit 0 ;;
  *) fail "unknown option $1; use --explain, --remove or nothing." ;;
esac

[[ "$(uname -s)-$(uname -m)" == Linux-x86_64 ]] || fail "this runs on the Telemetry server, on 64-bit Intel or AMD Linux."
for command in curl openssl python3 sha256sum systemctl tailscale tar; do
  command -v "$command" >/dev/null || fail "$command is missing; install it with your package manager and run this again."
done
tailscale status --json 2>/dev/null | python3 -c 'import json, sys; me = json.load(sys.stdin)["Self"]; sys.exit(not (me["DNSName"].rstrip(".") and any(":" not in a for a in me["TailscaleIPs"])))' 2>/dev/null ||
  fail "Tailscale is not signed in here, or MagicDNS is off. Fix that and run this again."
systemctl --user show-environment >/dev/null 2>&1 || fail "log in to this machine directly (or with ssh) as $USER, not through su or sudo."

explain
if [[ ! -t 0 || ! -t 1 ]]; then
  cat >&2 <<'TEXT'

Nothing was changed. This needs you, at a terminal, to read the above and
agree. An agent or a script can't agree for you.
TEXT
  exit 2
fi
printf '\nTo go on, type: manage my mac\nAnything else stops here, and nothing changes.\n> '
read -r answer
[[ "$answer" == "manage my mac" ]] || { echo "Stopped. Nothing was changed."; exit 0; }

version=v0.9.0
sum=1f5a65fc92c46618853c02d4e5bb6d8088f39499e4ae1bb79aef9e60cd53b185
caddy_version=2.11.7
caddy_sum=727b91701a392de6ebc5027509f548bf39979e5216340d0faed8fa5e69c84f8b
policy="${POLICY:-$here/../macos/helium-policy.plist}"

umask 077
mkdir -p "$root/bin" "$root/ca" "$root/db" "$root/tls"
chmod 700 "$root" "$root/ca"
cd "$root"
work=$(mktemp -d)
# The new Mac's key and the password around it live only here, until they are
# inside the profile.
trap 'rm -rf "$work"' EXIT

echo
echo "Setting up..."
if [[ ! -x bin/nanomdm ]]; then
  # NANOMDM_ZIP names a copy fetched elsewhere; the server's downloads from
  # GitHub's release storage can stall.
  if [[ -n "${NANOMDM_ZIP:-}" ]]; then
    cp "$NANOMDM_ZIP" "$work/nanomdm.zip"
  else
    curl -fsSL --max-time 300 -o "$work/nanomdm.zip" "https://github.com/micromdm/nanomdm/releases/download/$version/nanomdm-linux-amd64-$version.zip"
  fi
  echo "$sum  $work/nanomdm.zip" | sha256sum -c -
  python3 -c 'import sys, zipfile; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])' "$work/nanomdm.zip" "$work"
  install -m 755 "$work/nanomdm-linux-amd64-$version/nanomdm-linux-amd64" bin/nanomdm
fi

if [[ ! -x bin/caddy ]]; then
  if [[ -n "${CADDY_TGZ:-}" ]]; then
    cp "$CADDY_TGZ" "$work/caddy.tar.gz"
  else
    curl -fsSL --max-time 300 -o "$work/caddy.tar.gz" "https://github.com/caddyserver/caddy/releases/download/v$caddy_version/caddy_${caddy_version}_linux_amd64.tar.gz"
  fi
  echo "$caddy_sum  $work/caddy.tar.gz" | sha256sum -c -
  tar -xzf "$work/caddy.tar.gz" -C "$work" caddy
  install -m 755 "$work/caddy" bin/caddy
fi

read -r host address < <(tailscale status --json | python3 -c 'import json, sys; me = json.load(sys.stdin)["Self"]; print(me["DNSName"].rstrip("."), next(a for a in me["TailscaleIPs"] if ":" not in a))')

# The CA that issues the Macs' device identities; NanoMDM accepts only
# identities from it.
if [[ ! -f ca/ca.pem ]]; then
  openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -keyout ca/ca.key -out ca/ca.pem \
    -subj "/CN=Telemetry MDM device CA" \
    -addext "basicConstraints=critical,CA:TRUE" -addext "keyUsage=critical,keyCertSign,cRLSign" 2>/dev/null
fi
# Each profile gets an identity of its own: NanoMDM ties one to the Mac that
# enrolls with it and refuses it from another. Macs enrolled earlier keep
# theirs, which the same CA issued. Copies an earlier version kept go away.
rm -f ca/mac.key ca/mac.csr ca/mac.ext ca/mac.pem ca/mac.p12 ca/mac.p12.password api.env
openssl req -newkey rsa:2048 -nodes -keyout "$work/mac.key" -out "$work/mac.csr" -subj "/CN=Telemetry MDM Mac identity" 2>/dev/null
printf 'basicConstraints=CA:FALSE\nkeyUsage=critical,digitalSignature,keyEncipherment\nextendedKeyUsage=clientAuth\n' > "$work/mac.ext"
openssl x509 -req -in "$work/mac.csr" -CA ca/ca.pem -CAkey ca/ca.key -CAcreateserial -days 3650 -extfile "$work/mac.ext" -out "$work/mac.pem" 2>/dev/null
openssl rand -hex 16 > "$work/mac.p12.password"
# Algorithms macOS imports.
openssl pkcs12 -export -inkey "$work/mac.key" -in "$work/mac.pem" -out "$work/mac.p12" -name "Telemetry MDM" \
  -certpbe PBE-SHA1-3DES -keypbe PBE-SHA1-3DES -macalg sha1 -passout "file:$work/mac.p12.password"

# The HTTPS certificate, from a CA that may only name this server.
if [[ ! -f tls/ca.pem ]]; then
  openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -keyout tls/ca.key -out tls/ca.pem \
    -subj "/CN=Telemetry MDM server CA ($host)" \
    -addext "basicConstraints=critical,CA:TRUE,pathlen:0" -addext "keyUsage=critical,keyCertSign,cRLSign" \
    -addext "nameConstraints=critical,permitted;DNS:$host,permitted;IP:$address/255.255.255.255" 2>/dev/null
fi
if [[ ! -f tls/server.pem ]] || ! openssl x509 -checkend $((30 * 86400)) -noout -in tls/server.pem >/dev/null; then
  openssl req -newkey rsa:2048 -nodes -keyout tls/server.key -out tls/server.csr -subj "/CN=$host" 2>/dev/null
  printf 'basicConstraints=CA:FALSE\nkeyUsage=critical,digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\nsubjectAltName=DNS:%s,IP:%s\n' "$host" "$address" > tls/server.ext
  # macOS accepts at most 825 days for a TLS server certificate.
  openssl x509 -req -in tls/server.csr -CA tls/ca.pem -CAkey tls/ca.key -CAcreateserial -days 800 -extfile tls/server.ext -out tls/server.pem 2>/dev/null
fi
cat > Caddyfile <<CADDY
{
	admin off
	auto_https off
	persist_config off
	# macOS's MDM client failed on HTTP/3 ("bad URL", 2026-11-24).
	servers {
		protocols h1 h2
	}
}
https://$host:$public_port {
	bind $address
	tls $root/tls/server.pem $root/tls/server.key
	handle /mdm {
		reverse_proxy 127.0.0.1:9004
	}
	handle {
		respond 404
	}
}
CADDY

# A profile must name a push topic. There is no push certificate, so this
# stands in and the server cannot wake the Mac.
[[ -f topic ]] || echo "com.apple.mgmt.External.$(cat /proc/sys/kernel/random/uuid)" > topic
[[ -n "${TOPIC:-}" ]] && echo "$TOPIC" > topic

mkdir -p "$HOME/.config/systemd/user"
for unit in telemetry-mdm telemetry-mdm-tls; do
  install -m 644 "$here/$unit.service" "$HOME/.config/systemd/user/$unit.service"
done
systemctl --user daemon-reload
for unit in telemetry-mdm telemetry-mdm-tls; do
  systemctl --user --quiet enable "$unit.service"
  systemctl --user restart "$unit.service"
done

python3 "$here/enrollment.py" "https://$host:$public_port" "$(cat topic)" "$work/mac.p12" "$work/mac.p12.password" "$policy" "$work/enroll.mobileconfig" tls/ca.pem
mv -f "$work/enroll.mobileconfig" enroll.mobileconfig

if command -v loginctl >/dev/null && ! loginctl show-user "$USER" -p Linger 2>/dev/null | grep -q yes; then
  loginctl enable-linger "$USER" 2>/dev/null || echo "Run once: sudo loginctl enable-linger $USER  (so this keeps running after a restart)"
fi

cat <<'TEXT'

The server is ready. Now, on the Mac, with Tailscale on:

  1. Open your panel, then Settings, Devices, "Keep the extension on a Mac".
     Take the profile within an hour. It can be taken once.
  2. Open the file. In System Settings, General, Device Management,
     double-click Telemetry, read what it says, and click Install.
  3. Delete the downloaded file. It holds that Mac's private key.
  4. Quit the browser completely and open it again.

For another Mac, run this again. To stop: telemetryd manage-mac --remove
TEXT
