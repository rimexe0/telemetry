// Package deploy carries the managed Mac setup inside the server, so setting
// it up downloads no script: it is part of the program whose signature was
// checked when it was installed.
package deploy

import "embed"

// ManagedMac holds install-mdm.sh and the files it uses, laid out as here.
//
//go:embed mdm/install-mdm.sh mdm/enrollment.py mdm/telemetry-mdm.service mdm/telemetry-mdm-tls.service macos/helium-policy.plist
var ManagedMac embed.FS
