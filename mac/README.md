# Telemetry Desktop (menu bar app)

The main program of `Telemetry Desktop.app`. The Go collector runs inside the
bundle as its supervised helper (`Contents/Helpers/telemetry-desktop`); the
app restarts it when it stops, shows that collection stopped, and offers
Copy logs. `mac/build-app.sh` builds the bundle; `deploy/macos/install-desktop.sh`
installs it.

- `TelemetryCore`: the answer's shapes and the rules followed offline
  (phases, progress wording, which question shows when). `swift test --package-path mac --disable-sandbox`.
- `TelemetryDesktop`: menu bar panel, plan and review windows, wind-down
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
  middle, end). Glass and AppKit controls are drawn flat there.

## Widget: not built yet

A WidgetKit widget needs an app extension (`.appex`) built with an Xcode
project, sandboxed, and registered by the system; with the self-signed
"Telemetry Desktop Signing" certificate it is unconfirmed whether macOS
loads it. It would read `GET http://127.0.0.1:5600/api/telemetry/now`
(network client entitlement) and show the session and the next unlock.
