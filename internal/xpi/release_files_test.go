package xpi

import (
	"encoding/json"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
)

// The extension is packed three times: for Firefox (Files), for Chromium
// (cmd/telemetry-crx) and as the folder loaded unpacked (release.yml). A
// script missing from one of them breaks the extension there, as posts.js
// did in r103's folder.
func TestEveryPackageCarriesEveryScript(t *testing.T) {
	root := filepath.Join("..", "..")
	read := func(path string) string {
		data, err := os.ReadFile(filepath.Join(root, path))
		if err != nil {
			t.Fatal(err)
		}
		return string(data)
	}
	var manifest struct {
		Background struct {
			ServiceWorker string `json:"service_worker"`
		} `json:"background"`
		Action struct {
			Popup string `json:"default_popup"`
		} `json:"action"`
		ContentScripts []struct {
			JS []string `json:"js"`
		} `json:"content_scripts"`
	}
	if err := json.Unmarshal([]byte(read("extensions/telemetry-blocker/manifest.json")), &manifest); err != nil {
		t.Fatal(err)
	}
	needed := []string{"manifest.json", manifest.Background.ServiceWorker, manifest.Action.Popup}
	for _, scripts := range manifest.ContentScripts {
		needed = append(needed, scripts.JS...)
	}
	folder := regexp.MustCompile(`(?m)^.*telemetry-extension\.tar\.gz.*$`).FindString(read(".github/workflows/release.yml"))
	chromium := read("cmd/telemetry-crx/main.go")
	for _, name := range needed {
		if !strings.Contains(strings.Join(Files, " ")+" ", name+" ") {
			t.Errorf("the Firefox package has no %s", name)
		}
		if !strings.Contains(chromium, `"`+name+`"`) {
			t.Errorf("the Chromium package has no %s", name)
		}
		if !strings.Contains(folder+" ", " "+name+" ") {
			t.Errorf("the unpacked folder has no %s", name)
		}
	}
	// What install-mdm.sh unpacks must exist, too.
	bundle := regexp.MustCompile(`(?m)^.*tar -C deploy -czf dist/telemetry-mdm\.tar\.gz (.*)$`).FindStringSubmatch(read(".github/workflows/release.yml"))
	if bundle == nil {
		t.Fatal("the release has no telemetry-mdm.tar.gz")
	}
	for _, file := range strings.Fields(bundle[1]) {
		if _, err := os.Stat(filepath.Join(root, "deploy", file)); err != nil {
			t.Error(err)
		}
	}
}
