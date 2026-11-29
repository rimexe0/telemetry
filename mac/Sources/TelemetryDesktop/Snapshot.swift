import AppKit

/// Demo only: `--snapshot <dir>` writes a PNG of each of the app's visible
/// windows (the menu bar icon, the panel opened from it, the plan window, the
/// break screen) and `--quit-after <seconds>` ends the app. For looking at
/// the UI where a screen recording is not allowed.
@MainActor
enum Snapshot {
    static func schedule(directory: String, after delay: TimeInterval, openPanel: Bool) {
        DispatchQueue.main.asyncAfter(deadline: .now() + delay * 0.4) {
            if openPanel { clickStatusItem() }
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + delay) {
            capture(into: URL(fileURLWithPath: directory))
        }
    }

    /// Opens the menu bar panel as a click on the icon would.
    static func clickStatusItem() {
        for window in NSApp.windows where String(describing: type(of: window)).contains("StatusBar") {
            if let button = findButton(window.contentView) {
                button.performClick(nil)
                return
            }
        }
    }

    private static func findButton(_ view: NSView?) -> NSButton? {
        guard let view else { return nil }
        if let button = view as? NSButton { return button }
        for child in view.subviews {
            if let found = findButton(child) { return found }
        }
        return nil
    }

    private typealias WindowImage = @convention(c) (CGRect, UInt32, UInt32, UInt32) -> Unmanaged<CGImage>?

    static func capture(into directory: URL) {
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        // The window server's own image keeps glass and materials; the
        // function is hidden from the newest SDK, so it is looked up.
        let symbol = dlsym(UnsafeMutableRawPointer(bitPattern: -2), "CGWindowListCreateImage")
        let windowImage = symbol.map { unsafeBitCast($0, to: WindowImage.self) }
        var index = 0
        for window in NSApp.windows where window.isVisible && window.frame.width > 4 {
            index += 1
            let kind = String(describing: type(of: window)).replacingOccurrences(of: "NS", with: "")
            let name = "\(index)-\(kind)\(window.title.isEmpty ? "" : "-" + window.title.replacingOccurrences(of: " ", with: "_")).png"
            var image: CGImage?
            if let windowImage {
                // optionIncludingWindow, boundsIgnoreFraming | bestResolution
                image = windowImage(.null, 1 << 3, UInt32(window.windowNumber), (1 << 0) | (1 << 3))?.takeRetainedValue()
            }
            if image == nil, let view = window.contentView?.superview ?? window.contentView,
               let rep = view.bitmapImageRepForCachingDisplay(in: view.bounds) {
                view.cacheDisplay(in: view.bounds, to: rep)
                image = rep.cgImage
            }
            guard let image else { continue }
            let rep = NSBitmapImageRep(cgImage: image)
            if let data = rep.representation(using: .png, properties: [:]) {
                try? data.write(to: directory.appendingPathComponent(name))
                appLog("snapshot \(name) \(image.width)x\(image.height)")
            }
        }
    }
}
