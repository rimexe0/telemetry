package main

import (
	"os"
	"path/filepath"
	"testing"
)

func TestTheServerCarriesTheManagedMacSetup(t *testing.T) {
	home := t.TempDir()
	if _, err := manageMac(home, []string{"--explain"}); err != nil {
		t.Fatal(err)
	}
	for _, file := range []string{"mdm/install-mdm.sh", "mdm/enrollment.py", "mdm/telemetry-mdm.service", "mdm/telemetry-mdm-tls.service", "macos/helium-policy.plist"} {
		written, err := os.ReadFile(filepath.Join(home, "mdm", "setup", file))
		if err != nil {
			t.Fatal(err)
		}
		source, err := os.ReadFile(filepath.Join("..", "..", "deploy", file))
		if err != nil || string(written) != string(source) {
			t.Errorf("%s is not the one in deploy/: %v", file, err)
		}
	}
	// Explaining sets nothing up.
	entries, err := os.ReadDir(filepath.Join(home, "mdm"))
	if err != nil || len(entries) != 1 {
		t.Errorf("after --explain ~/mdm holds %v, %v", entries, err)
	}
}
