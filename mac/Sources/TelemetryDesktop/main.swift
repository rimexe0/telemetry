import AppKit

// Collector commands (guard, login, …) run the helper in this process's
// place before any UI starts.
execHelperIfCommand(CommandLine.arguments)
if let index = CommandLine.arguments.firstIndex(of: "--render"), index + 1 < CommandLine.arguments.count {
    await Render.run(into: CommandLine.arguments[index + 1])
    exit(0)
}
TelemetryApp.main()
