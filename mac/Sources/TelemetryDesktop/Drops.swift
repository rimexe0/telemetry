import AppKit
import SwiftUI
import TelemetryCore

/// The near-black page the break's drops land on, with a soft vignette and
/// fine film grain over everything (break-drops design, 2026-11-29).
struct DropPage<Content: View>: View {
    @ViewBuilder var content: Content

    var body: some View {
        ZStack {
            Color.rgb(Painting.page.0, Painting.page.1, Painting.page.2)
            content
            Vignette()
            FilmGrain()
        }
        .compositingGroup()
        .allowsHitTesting(false)
    }
}

/// A painting that grows with time: `elapsed` seconds after `start`, or
/// frozen at `frozen` seconds (--render). Redrawn at most 20 times a
/// second; the drops move slowly, so that is smooth and cheap.
struct DropsView: View {
    let painting: Painting
    let start: Date
    var frozen: TimeInterval?
    /// Stops redrawing while it cannot be seen.
    var paused = false

    var body: some View {
        if let frozen {
            Canvas { context, size in DropPainter.draw(&context, painting, size: size, elapsed: frozen) }
        } else {
            TimelineView(.animation(minimumInterval: 1 / 20, paused: paused)) { timeline in
                Canvas { context, size in
                    DropPainter.draw(&context, painting, size: size, elapsed: timeline.date.timeIntervalSince(start))
                }
            }
        }
    }
}

enum DropPainter {
    /// The mock's sizes are for a 200 × 420 page; blur and line widths
    /// scale with the page.
    private static let mockScale = (200.0 * 420.0).squareRoot()
    private static let heart = Color(.sRGB, red: 1, green: 0xf3 / 255, blue: 0xe0 / 255)

    static func draw(_ context: inout GraphicsContext, _ painting: Painting, size: CGSize, elapsed: TimeInterval) {
        let scale = (size.width * size.height).squareRoot()
        let k = scale / mockScale
        for drop in painting.drops {
            guard let e = Painting.spread(drop, at: elapsed) else { continue }
            let color = Color.rgb(drop.kind.rgb.0, drop.kind.rgb.1, drop.kind.rgb.2)
            let center = CGPoint(x: drop.x * size.width, y: drop.y * size.height)
            let radius = drop.radius * scale * (0.05 + 0.95 * e)
            // The colour itself: soft, its blur growing as it spreads.
            var fill = context
            fill.addFilter(.blur(radius: (3 + 16 * e) * k))
            fill.opacity = 0.75 - 0.3 * e
            fill.fill(shape(drop, center, radius, elapsed), with: .color(color))
            // A faint rim where the colour gathers at its edge.
            var rim = context
            rim.addFilter(.blur(radius: (1.5 + 4 * e) * k))
            rim.opacity = 0.28 * (1 - 0.6 * e)
            rim.stroke(shape(drop, center, radius * 0.97, elapsed), with: .color(color), lineWidth: 3 * k)
            // A brief brighter heart on landing.
            if e < 0.999 {
                var core = context
                core.addFilter(.blur(radius: 4 * k))
                core.opacity = 0.55 * (1 - e)
                core.fill(shape(drop, center, radius * 0.18, elapsed + 5), with: .color(heart))
            }
        }
    }

    private static func shape(_ drop: Painting.Drop, _ center: CGPoint, _ radius: Double, _ time: Double) -> Path {
        var path = Path()
        for step in 0...72 {
            let theta = Double(step) / 72 * 2 * .pi
            let r = radius * Painting.edge(drop, theta: theta, time: time)
            let point = CGPoint(x: center.x + cos(theta) * r, y: center.y + sin(theta) * r)
            step == 0 ? path.move(to: point) : path.addLine(to: point)
        }
        path.closeSubpath()
        return path
    }
}

/// Darker towards the corners.
private struct Vignette: View {
    var body: some View {
        GeometryReader { geometry in
            let reach = 0.9 * (geometry.size.width * geometry.size.width + geometry.size.height * geometry.size.height).squareRoot()
            RadialGradient(colors: [.clear, .black.opacity(0.5)], center: UnitPoint(x: 0.5, y: 0.45),
                           startRadius: reach * 0.25, endRadius: reach * 0.8)
        }
    }
}

/// Fine static grain: a noise tile laid over the page twice, once blended
/// and once plain, as in the design.
private struct FilmGrain: View {
    var body: some View {
        ZStack {
            Image(decorative: FilmGrain.tile, scale: 1).resizable(resizingMode: .tile).blendMode(.overlay)
            Image(decorative: FilmGrain.tile, scale: 1).resizable(resizingMode: .tile)
        }
    }

    @MainActor static let tile: CGImage = {
        let side = 256
        // A hash per pixel: a plain linear generator leaves faint stripes
        // in a square tile.
        var state: UInt64 = 5
        var pixels = [UInt8](repeating: 0, count: side * side * 4)
        let alpha = 18.0 / 255
        for index in stride(from: 0, to: pixels.count, by: 4) {
            state &+= 0x9E37_79B9_7F4A_7C15
            var z = state
            z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
            z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
            z ^= z >> 31
            let value = Double(z >> 11) / Double(1 << 53)
            // Premultiplied.
            let grey = UInt8(value * 255 * alpha)
            pixels[index] = grey
            pixels[index + 1] = grey
            pixels[index + 2] = grey
            pixels[index + 3] = 18
        }
        let context = CGContext(data: &pixels, width: side, height: side, bitsPerComponent: 8, bytesPerRow: side * 4,
                                space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
        return context.makeImage()!
    }()
}
