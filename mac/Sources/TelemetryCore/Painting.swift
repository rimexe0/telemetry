import Foundation

/// The break screen's painting: one colour drop per stretch of the
/// pomodoro, landing in turn across the break and spreading into the
/// colour already there. Positions are fractions of the screen; sizes are
/// fractions of the screen's scale (the square root of its area), so the
/// same session paints the same picture on every screen. No numbers.
public struct Painting: Equatable {
    public struct Drop: Equatable {
        /// What the stretch was mostly spent on.
        public var kind: Kind
        /// Centre, as fractions of the width and height.
        public var x: Double
        public var y: Double
        /// Full radius, as a fraction of the screen's scale.
        public var radius: Double
        /// Seconds after the break began when it lands.
        public var lands: TimeInterval
        /// Seconds it takes to spread.
        public var spread: TimeInterval
        /// Phases of the soft, uneven edge.
        public var phases: [Double]

        public init(kind: Kind, x: Double, y: Double, radius: Double, lands: TimeInterval, spread: TimeInterval, phases: [Double]) {
            self.kind = kind
            self.x = x
            self.y = y
            self.radius = radius
            self.lands = lands
            self.spread = spread
            self.phases = phases
        }
    }

    public enum Kind: String, Equatable {
        case task, other, distraction, none

        public init(_ raw: String) { self = Kind(rawValue: raw) ?? .none }

        /// Ember, deep blue, grey-violet, warm grey (break-drops design,
        /// 2026-11-29).
        public var rgb: (Double, Double, Double) {
            switch self {
            case .task: return (0xd9 / 255, 0x67 / 255, 0x2c / 255)
            case .other: return (0x2f / 255, 0x5f / 255, 0xa0 / 255)
            case .distraction: return (0x6f / 255, 0x6a / 255, 0x78 / 255)
            case .none: return (0x5a / 255, 0x55 / 255, 0x50 / 255)
            }
        }
    }

    /// The page under the drops, #0d0c11.
    public static let page = (0x0d / 255.0, 0x0c / 255.0, 0x11 / 255.0)
    /// The screens fade to black before the first drop.
    public static let fadeIn: TimeInterval = 1.8
    /// Calm blue and grey, when the server sent no drops.
    public static let calm: [Kind] = [.other, .none, .other, .other, .none, .other]

    public var drops: [Drop]

    public init(drops: [Drop]) { self.drops = drops }

    /// - Parameters:
    ///   - kinds: the session's drops, in order; empty for the calm default.
    ///   - seed: the session id, so a session always paints the same shapes.
    ///   - length: the break's length in seconds.
    public init(kinds: [String]?, seed: Int64?, length: TimeInterval) {
        let given = (kinds ?? []).map(Kind.init)
        let list = given.isEmpty ? Self.calm : given
        var random = Random(seed: UInt32(truncatingIfNeeded: seed ?? 19))
        // The first lands just after the screens are black; the last has
        // spread a little before the break's end, so the end is a finished
        // painting.
        let first = Self.fadeIn + 0.6
        let last = max(first, length - 24 - 10)
        drops = list.enumerated().map { index, kind in
            let x = 0.1 + 0.8 * random.next()
            let y = 0.06 + 0.8 * random.next()
            let radius = 0.22 + 0.21 * random.next()
            let spread = 18 + 6 * random.next()
            let phases = [random.next() * 6.3, random.next() * 6.3, random.next() * 6.3]
            let lands = list.count == 1 ? first : first + (last - first) * Double(index) / Double(list.count - 1)
            return Drop(kind: kind, x: x, y: y, radius: radius, lands: lands, spread: spread, phases: phases)
        }
    }

    /// How far a drop has spread at `elapsed` seconds into the break: nil
    /// before it lands, then 0...1, easing out.
    public static func spread(_ drop: Drop, at elapsed: TimeInterval) -> Double? {
        guard elapsed >= drop.lands else { return nil }
        let p = min(1, (elapsed - drop.lands) / drop.spread)
        return 1 - pow(1 - p, 2.4)
    }

    /// The drop's edge at angle `theta`, as a multiple of its radius: soft
    /// and uneven, drifting slowly with time.
    public static func edge(_ drop: Drop, theta: Double, time: Double) -> Double {
        1 + 0.13 * sin(2 * theta + drop.phases[0] + time * 0.04)
            + 0.06 * sin(5 * theta + drop.phases[1] - time * 0.03)
            + 0.03 * sin(13 * theta + drop.phases[2])
    }
}

/// The design mock's generator, so a seed gives the same layout here and
/// there.
struct Random {
    private var state: UInt32
    init(seed: UInt32) { state = seed }
    mutating func next() -> Double {
        state = state &* 1_664_525 &+ 1_013_904_223
        return Double(state) / 4_294_967_296
    }
}
