#!/bin/bash
# Sets up the owner's own MDM (NanoMDM) on the Telemetry server and makes a
# Mac's enrollment profile, which the panel then offers for download under
# Settings, Devices. Run on the server as the user Telemetry runs as:
#
#   curl -fsSL https://te.rime.cyou/i/manage | bash
#
# Running it again keeps the setup and makes a fresh profile, with an identity
# of its own: once for each Mac. Run from a checkout it uses the files beside
# it; otherwise it takes them from the newest signed release.
#
# Why: Chromium browsers on a Mac install an extension from outside their Web
# Store by policy only when the Mac is enrolled in MDM. Enrolled, Helium
# shows the Telemetry extension as managed by the organization and it cannot
# be switched off or removed there, as on Linux (owner request 2026-11-24).
#
# NanoMDM listens on the loopback. Caddy, run as the owner's user, serves it
# over HTTPS on the server's tailnet address only, with a certificate from a
# private CA that the enrollment profile carries. That CA is name-constrained
# to this server's tailnet name and address, so a Mac that trusts it trusts
# it for nothing else. The MDM may only list and install profiles (see
# enrollment.py). The APNs push certificate (topic) only matters for sending
# the Mac commands later; set TOPIC to it once there is one.
set -euo pipefail

fail() { printf '\nCannot continue: %s\n' "$*" >&2; exit 1; }
[[ "$(uname -s)-$(uname -m)" == Linux-x86_64 ]] || fail "this runs on the Telemetry server, on 64-bit Intel or AMD Linux."
for command in curl openssl python3 sha256sum ssh-keygen systemctl tailscale tar; do
  command -v "$command" >/dev/null || fail "$command is missing; install it with your package manager and run this again."
done
systemctl --user show-environment >/dev/null 2>&1 || fail "log in to this machine directly (or with ssh) as $USER, not through su or sudo."

here="$(cd "$(dirname "${BASH_SOURCE[0]:-.}")" 2>/dev/null && pwd || pwd)"
if [[ ! -f "$here/enrollment.py" ]]; then
  repo="${TELEMETRY_REPO:-rimexe0/telemetry}"
  signer='telemetry-release namespaces="telemetry-release" ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIMZJo9FHdls/jIDhJyAMAOaDfY8jpT7Im9P7QFam4LSO'
  mkdir -p "$HOME/mdm/release"
  chmod 700 "$HOME/mdm"
  cd "$HOME/mdm/release"
  tag=$(curl -fsSL "https://github.com/$repo/releases/latest/download/release.txt" | awk '{print $1}')
  [[ "$tag" =~ ^r[0-9]+$ ]] || fail "the latest release has no usable name: $tag"
  for file in SHA256SUMS SHA256SUMS.sig telemetry-mdm.tar.gz; do
    curl -fsSL -o "$file" "https://github.com/$repo/releases/download/$tag/$file" || fail "release $tag has no $file."
  done
  echo "$signer" > signers
  ssh-keygen -Y verify -f signers -I telemetry-release -n telemetry-release -s SHA256SUMS.sig < SHA256SUMS >/dev/null
  grep -E ' telemetry-mdm\.tar\.gz$' SHA256SUMS | sha256sum -c --quiet -
  tar -xzf telemetry-mdm.tar.gz
  echo "$tag verified"
  exec bash "$HOME/mdm/release/mdm/install-mdm.sh" "$@"
fi
version=v0.9.0
sum=1f5a65fc92c46618853c02d4e5bb6d8088f39499e4ae1bb79aef9e60cd53b185
root="$HOME/mdm"
public_port=9443
caddy_version=2.11.7
caddy_sum=727b91701a392de6ebc5027509f548bf39979e5216340d0faed8fa5e69c84f8b
policy="${POLICY:-$here/../macos/helium-policy.plist}"

mkdir -p "$root/bin" "$root/ca" "$root/db"
chmod 700 "$root" "$root/ca"
cd "$root"

if [[ ! -x bin/nanomdm ]]; then
  tmp=$(mktemp -d)
  # NANOMDM_ZIP names a copy fetched elsewhere; the server's downloads from
  # GitHub's release storage can stall.
  if [[ -n "${NANOMDM_ZIP:-}" ]]; then
    cp "$NANOMDM_ZIP" "$tmp/nanomdm.zip"
  else
    curl -fsSL --max-time 300 -o "$tmp/nanomdm.zip" "https://github.com/micromdm/nanomdm/releases/download/$version/nanomdm-linux-amd64-$version.zip"
  fi
  echo "$sum  $tmp/nanomdm.zip" | sha256sum -c -
  python3 -c 'import sys, zipfile; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])' "$tmp/nanomdm.zip" "$tmp"
  install -m 755 "$tmp/nanomdm-linux-amd64-$version/nanomdm-linux-amd64" bin/nanomdm
fi

if [[ ! -x bin/caddy ]]; then
  tmp=$(mktemp -d)
  if [[ -n "${CADDY_TGZ:-}" ]]; then
    cp "$CADDY_TGZ" "$tmp/caddy.tar.gz"
  else
    curl -fsSL --max-time 300 -o "$tmp/caddy.tar.gz" "https://github.com/caddyserver/caddy/releases/download/v$caddy_version/caddy_${caddy_version}_linux_amd64.tar.gz"
  fi
  echo "$caddy_sum  $tmp/caddy.tar.gz" | sha256sum -c -
  tar -xzf "$tmp/caddy.tar.gz" -C "$tmp" caddy
  install -m 755 "$tmp/caddy" bin/caddy
fi

read -r host address < <(tailscale status --json | python3 -c 'import json, sys; me = json.load(sys.stdin)["Self"]; print(me["DNSName"].rstrip("."), next(a for a in me["TailscaleIPs"] if ":" not in a))')

if [[ ! -f api.env ]]; then
  (umask 077; echo "NANOMDM_API=$(openssl rand -hex 24)" > api.env)
fi

# The CA that issues the Mac's device identity; NanoMDM accepts only
# identities from it.
if [[ ! -f ca/ca.pem ]]; then
  openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -keyout ca/ca.key -out ca/ca.pem \
    -subj "/CN=Telemetry MDM device CA" \
    -addext "basicConstraints=critical,CA:TRUE" -addext "keyUsage=critical,keyCertSign,cRLSign"
fi
# Each profile gets an identity of its own: NanoMDM ties one to the Mac that
# enrolls with it and refuses it from another. Macs enrolled earlier keep
# theirs, which the same CA issued.
(
  umask 077
  openssl req -newkey rsa:2048 -nodes -keyout ca/mac.key -out ca/mac.csr -subj "/CN=Telemetry MDM Mac identity" 2>/dev/null
  printf 'basicConstraints=CA:FALSE\nkeyUsage=critical,digitalSignature,keyEncipherment\nextendedKeyUsage=clientAuth\n' > ca/mac.ext
  openssl x509 -req -in ca/mac.csr -CA ca/ca.pem -CAkey ca/ca.key -CAcreateserial -days 3650 -extfile ca/mac.ext -out ca/mac.pem 2>/dev/null
  openssl rand -hex 16 > ca/mac.p12.password
  # Algorithms macOS imports.
  openssl pkcs12 -export -inkey ca/mac.key -in ca/mac.pem -out ca/mac.p12 -name "Telemetry MDM" \
    -certpbe PBE-SHA1-3DES -keypbe PBE-SHA1-3DES -macalg sha1 -passout "file:ca/mac.p12.password"
)

# The HTTPS certificate, from a CA that may only name this server.
mkdir -p tls
if [[ ! -f tls/ca.pem ]]; then
  openssl req -x509 -newkey rsa:2048 -nodes -days 3650 -keyout tls/ca.key -out tls/ca.pem \
    -subj "/CN=Telemetry MDM server CA ($host)" \
    -addext "basicConstraints=critical,CA:TRUE,pathlen:0" -addext "keyUsage=critical,keyCertSign,cRLSign" \
    -addext "nameConstraints=critical,permitted;DNS:$host,permitted;IP:$address/255.255.255.255"
fi
if [[ ! -f tls/server.pem ]] || ! openssl x509 -checkend $((30 * 86400)) -noout -in tls/server.pem >/dev/null; then
  openssl req -newkey rsa:2048 -nodes -keyout tls/server.key -out tls/server.csr -subj "/CN=$host"
  printf 'basicConstraints=CA:FALSE\nkeyUsage=critical,digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\nsubjectAltName=DNS:%s,IP:%s\n' "$host" "$address" > tls/server.ext
  # macOS accepts at most 825 days for a TLS server certificate.
  openssl x509 -req -in tls/server.csr -CA tls/ca.pem -CAkey tls/ca.key -CAcreateserial -days 800 -extfile tls/server.ext -out tls/server.pem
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
	reverse_proxy 127.0.0.1:9004
}
CADDY

# A topic is required in the profile; until a push certificate names the
# real one, this stands in and the Mac only talks to the MDM when it chooses.
[[ -f topic ]] || echo "com.apple.mgmt.External.$(cat /proc/sys/kernel/random/uuid)" > topic
[[ -n "${TOPIC:-}" ]] && echo "$TOPIC" > topic

mkdir -p "$HOME/.config/systemd/user"
for unit in telemetry-mdm telemetry-mdm-tls; do
  install -m 644 "$here/$unit.service" "$HOME/.config/systemd/user/$unit.service"
done
systemctl --user daemon-reload
for unit in telemetry-mdm telemetry-mdm-tls; do
  systemctl --user enable "$unit.service"
  systemctl --user restart "$unit.service"
done

(umask 077; python3 "$here/enrollment.py" "https://$host:$public_port" "$(cat topic)" ca/mac.p12 "$(cat ca/mac.p12.password)" "$policy" enroll.mobileconfig tls/ca.pem)
chmod 600 enroll.mobileconfig
printf '\nDone. On the Mac, with Tailscale on:\n'
printf '  1. Open the panel, Settings, Devices, and click "Download the profile".\n'
printf '  2. Open the file, then System Settings, General, Device Management, Telemetry, Install.\n'
printf '  3. Quit the browser completely and open it again.\n'
printf 'For another Mac, run this again first: each profile is for one Mac.\n'
printf 'The profile is also here: %s\n' "$root/enroll.mobileconfig"
