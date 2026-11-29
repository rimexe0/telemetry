// swift-tools-version:5.10
// Telemetry Desktop: the menu bar app that is the main program of
// Telemetry Desktop.app. The Go collector runs inside the bundle as its
// supervised helper (Contents/Helpers/telemetry-desktop). build-app.sh
// makes the bundle.
import PackageDescription

let package = Package(
    name: "TelemetryDesktop",
    platforms: [.macOS(.v14)],
    targets: [
        // Models and the rules the app follows offline, without UI.
        .target(name: "TelemetryCore"),
        .executableTarget(name: "TelemetryDesktop", dependencies: ["TelemetryCore"]),
        .testTarget(name: "TelemetryCoreTests", dependencies: ["TelemetryCore"], resources: [.copy("Fixtures")]),
    ]
)
