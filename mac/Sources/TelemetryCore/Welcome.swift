import Foundation

/// The first-run window: when it opens on its own.
public enum WelcomeRule {
    /// Remembered locally once the window has opened.
    public static let seenKey = "WelcomeShown"

    /// It opens once, on the first launch, after the first answer has been
    /// tried, and never over a break. Demo mode opens it only when asked
    /// and never remembers it.
    public static func opensByItself(seen: Bool, demo: Bool, polled: Bool, phase: Phase) -> Bool {
        !seen && !demo && polled && phase != .rest
    }
}
