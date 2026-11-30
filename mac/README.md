# Telemetry Desktop (menu bar app)

The main program of `Telemetry Desktop.app`. The Go collector runs inside the
bundle as its supervised helper (`Contents/Helpers/telemetry-desktop`); the
app restarts it when it stops, shows that collection stopped, and offers
Copy logs. `mac/build-app.sh` builds the bundle; `deploy/macos/install-desktop.sh`
installs it.

- `TelemetryCore`: the answer's shapes and the rules followed offline
  (phases, progress wording, which question shows when). `swift test --package-path mac --disable-sandbox`.
- `TelemetryDesktop`: the main window (Dock icon while open; "Open
  Telemetry" in the menu bar, or a Dock click): a native sidebar of Today,
  Plan, Tasks and goals, Habits (the year's heatmap), Activity (timeline,
  top apps and sites, the week, the evening review), Settings and Setup,
  the phone's places. It reads and changes the same server routes as the
  phone and panel through the collector: device routes with the device
  credential, owner routes with a panel session the collector trades it
  for (a fixed list in `internal/collector/menubar.go`). The window shows
  its last saved copy at once (`desktop-window.json` in Application
  Support), applies a change at once and queues it to the server; a
  refusal shows as a toast. Settings → Browser and Setup offer the
  extension Easy (the browser's own prompt for the Firefox package the
  collector serves, or Load unpacked) or Strict (the managed preferences
  the installer writes, after the system's administrator prompt).
  Also: the menu bar panel, wind-down
  panel, break screen (the screens go black, then one colour drop per
  three minutes of the pomodoro lands and spreads), start effect, Focus Shortcuts, morning Dock bounce,
  first-run welcome (opens once; "What Telemetry does" in the panel opens it
  again; its permission ticks are checked only while it is open).

Looking at it without a server:

- `telemetry-desktop --demo <work|winddown|break|plan|idle|free|dead|gate|offline> [--show panel,plan,review,welcome] [--quit-after 30]`
  runs the app on made-up data (never the owner's). Demo mode never runs the
  Focus Shortcuts or holds the keyboard in a break.
- `telemetry-desktop --render <dir>` draws every scenario to PNG files
  without opening a window, the break at four moments (black, early,
  middle, end), and every page of the main window (`main-*.png`, drawn by
  AppKit in a window that is never shown; the glass sidebar is drawn as a
  plain list). Glass and AppKit controls in the panel are drawn flat there.

Building on a Mac with only the Command Line Tools: the macOS 27 SDK there
lacks the SwiftUI macro plugin, so build with the 26.5 SDK
(`SDKROOT=/Library/Developer/CommandLineTools/SDKs/MacOSX26.5.sdk swift build --package-path mac --disable-sandbox`).
The Command Line Tools have no XCTest; `CatalogTests` use Swift Testing
(`-Xswiftc -plugin-path -Xswiftc /Library/Developer/CommandLineTools/usr/lib/swift/host/plugins/testing`).

## Widget: not built yet

A WidgetKit widget needs an app extension (`.appex`) built with an Xcode
project, sandboxed, and registered by the system; with the self-signed
"Telemetry Desktop Signing" certificate it is unconfirmed whether macOS
loads it. It would read `GET http://127.0.0.1:5600/api/telemetry/now`
(network client entitlement) and show the session and the next unlock.
