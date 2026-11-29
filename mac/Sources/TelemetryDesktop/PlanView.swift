import SwiftUI
import TelemetryCore

/// A day's plan: each task's minutes within its range, and whether it is a
/// recovery day. In the morning it confirms today with one tap; in the
/// evening review it saves tomorrow, prefilled.
struct PlanView: View {
    @ObservedObject var model: AppModel
    let day: String
    let morning: Bool
    var close: () -> Void = {}
    @State var plan: DayPlan?
    @State private var failed = false
    @State private var saving = false
    @State private var saved = false

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            if morning {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Today").font(.system(size: 22, weight: .semibold, design: .rounded))
                    Text(Date().formatted(date: .complete, time: .omitted)).font(.system(size: 12)).foregroundStyle(Palette.muted)
                }
            }
            if let binding = Binding($plan) {
                Toggle(isOn: binding.dead) {
                    VStack(alignment: .leading, spacing: 1) {
                        Text("Recovery day").font(.system(size: 13, weight: .medium))
                        Text("Tasks at their minimum, calm things unlock short grayscale windows")
                            .font(.system(size: 11)).foregroundStyle(Palette.muted)
                    }
                }
                .toggleStyle(FlatAwareSwitch())
                .controlSize(.small)
                VStack(spacing: 0) {
                    ForEach(binding.items) { $item in
                        PlanRow(item: $item, dead: binding.wrappedValue.dead)
                        if item.id != binding.wrappedValue.items.last?.id { Divider().opacity(0.5) }
                    }
                }
                .padding(.horizontal, 12)
                .card()
                HStack {
                    if saved {
                        Label(morning ? "Confirmed" : "Saved", systemImage: "checkmark")
                            .font(.system(size: 12)).foregroundStyle(Palette.done)
                            .transition(.opacity)
                    }
                    Spacer()
                    Button(morning ? "Confirm plan" : "Save tomorrow's plan") { save() }
                        .primaryButton()
                        .controlSize(.large)
                        .keyboardShortcut(.defaultAction)
                        .disabled(saving)
                }
            } else if failed {
                HStack {
                    Text("The plan can't be read right now.").font(.system(size: 12)).foregroundStyle(Palette.muted)
                    Spacer()
                    Button("Try again") { Task { await load() } }.quietButton()
                }
            } else {
                // Placeholders in the plan's own layout until it arrives.
                VStack(spacing: 8) {
                    ForEach(0..<3, id: \.self) { _ in
                        RoundedRectangle(cornerRadius: 6).fill(Palette.line.opacity(0.3)).frame(height: 44)
                    }
                }
            }
        }
        .padding(morning ? 24 : 0)
        .padding(.top, morning ? 12 : 0)
        .frame(width: morning ? 440 : nil, alignment: .topLeading)
        .task { if plan == nil { await load() } }
    }

    private func load() async {
        failed = false
        if let loaded = await model.loadPlan(day) {
            withAnimation(.easeOut(duration: 0.4)) { plan = loaded }
        } else {
            failed = true
        }
    }

    private func save() {
        guard var plan else { return }
        if plan.dead {
            for index in plan.items.indices { plan.items[index].minutes = plan.items[index].minMinutes ?? plan.items[index].minutes }
        }
        saving = true
        Task {
            let ok = await model.savePlan(plan, day: day, confirm: morning)
            saving = false
            withAnimation { saved = ok }
            if ok && morning {
                try? await Task.sleep(nanoseconds: 700_000_000)
                close()
            }
        }
    }
}

struct PlanRow: View {
    @Binding var item: PlanItem
    let dead: Bool

    /// The minimum is only for a recovery day: otherwise the range starts a
    /// quarter of the way up.
    private var range: ClosedRange<Double> {
        let low = item.minMinutes ?? 5
        let high = max(item.maxMinutes ?? max(item.minutes, 120), low + 5)
        let start = dead ? low : min(item.minutes, high - 5, ((low + (high - low) * 0.25) / 5).rounded() * 5)
        return start...high
    }

    var body: some View {
        HStack(spacing: 12) {
            Text(item.title ?? "Task \(item.taskId)").font(.system(size: 13, weight: .medium)).lineLimit(1)
                .frame(width: 130, alignment: .leading)
            if dead {
                Spacer()
                Text("\(Int(item.minMinutes ?? item.minutes)) min").font(.system(size: 12)).monospacedDigit().foregroundStyle(Palette.muted)
            } else {
                if flatStyle {
                    GeometryReader { geometry in
                        let share = (item.minutes - range.lowerBound) / (range.upperBound - range.lowerBound)
                        ZStack(alignment: .leading) {
                            Capsule().fill(Palette.line.opacity(0.6)).frame(height: 4)
                            Capsule().fill(Color.accentColor).frame(width: geometry.size.width * min(1, max(0, share)), height: 4)
                            Circle().fill(.white).shadow(radius: 1).frame(width: 14, height: 14)
                                .offset(x: geometry.size.width * min(1, max(0, share)) - 7)
                        }
                        .frame(maxHeight: .infinity)
                    }
                    .frame(height: 16)
                } else {
                    Slider(value: Binding(get: { min(max(item.minutes, range.lowerBound), range.upperBound) },
                                          set: { item.minutes = ($0 / 5).rounded() * 5 }),
                           in: range)
                        .controlSize(.small)
                }
                Text("\(Int(item.minutes)) min").font(.system(size: 12)).monospacedDigit().foregroundStyle(Palette.muted)
                    .frame(width: 52, alignment: .trailing)
            }
        }
        .padding(.vertical, 10)
    }
}

/// The evening review: the day's facts, the agent's insight if one was
/// written, then tomorrow's plan prefilled for one tap.
struct ReviewView: View {
    @ObservedObject var model: AppModel
    var close: () -> Void = {}
    @State private var day: [String: JSONValue]?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Text("Today").font(.system(size: 22, weight: .semibold, design: .rounded))
                VStack(spacing: 0) {
                    ForEach(model.tasks) { task in
                        HStack {
                            LevelDots(level: task.done == true ? 3 : (task.level ?? 0))
                            Text(task.title).font(.system(size: 13))
                            Spacer()
                            Text("\(Int((task.worked ?? 0).rounded())) min").font(.system(size: 12)).monospacedDigit().foregroundStyle(Palette.muted)
                        }
                        .padding(.vertical, 8)
                    }
                }
                .padding(.horizontal, 12)
                .card()
                facts
                Text("Tomorrow").font(.system(size: 17, weight: .semibold, design: .rounded))
                PlanView(model: model, day: Rules.nextDay(model.earn?.day ?? Rules.dayString(Date())), morning: false)
            }
            .padding(24)
            .padding(.top, 12)
        }
        .frame(width: 460, height: 620)
        .task { day = await model.loadDay(model.earn?.day ?? Rules.dayString(Date())) }
    }

    @ViewBuilder
    private var facts: some View {
        if let day {
            VStack(alignment: .leading, spacing: 6) {
                if case .array(let sessions)? = day["sessions"] {
                    let work = sessions.filter { $0["kind"]?.string == "work" }
                    Text("\(work.count) work sessions").font(.system(size: 13, weight: .medium))
                    ForEach(Array(work.enumerated()), id: \.offset) { _, session in
                        HStack {
                            Text(session["task"]?.string ?? "Work").font(.system(size: 12))
                            Spacer()
                            if let answer = session["answer"]?.string {
                                Text(answer == "yes" ? "for the task" : (answer == "partly" ? "partly" : "not for it"))
                                    .font(.system(size: 11)).foregroundStyle(Palette.muted)
                            }
                        }
                    }
                }
                if case .array(let sessions)? = day["sessions"] {
                    let open = sessions.filter { $0["kind"]?.string != "work" }
                    let minutes = open.compactMap { $0["minutes"]?.number }.reduce(0, +)
                    if !open.isEmpty {
                        Text("\(open.count) distraction sessions, \(Int(minutes.rounded())) min")
                            .font(.system(size: 12)).foregroundStyle(Palette.muted)
                    }
                }
                if let urgent = day["urgent_breaks"]?.number, urgent > 0 {
                    Text(urgent == 1 ? "1 break ended as urgent" : "\(Int(urgent)) breaks ended as urgent")
                        .font(.system(size: 12)).foregroundStyle(Palette.muted)
                }
                if let insight = day["insight"]?.string ?? day["insight"]?["text"]?.string {
                    Text(insight).font(.system(size: 12)).padding(10).frame(maxWidth: .infinity, alignment: .leading).card(tint: Palette.calm)
                }
            }
        }
    }
}

/// The system switch, or a drawn one when rendering offscreen.
struct FlatAwareSwitch: ToggleStyle {
    func makeBody(configuration: Configuration) -> some View {
        if flatStyle {
            HStack {
                configuration.label
                Spacer()
                Capsule().fill(configuration.isOn ? Color.accentColor : Palette.line)
                    .frame(width: 30, height: 18)
                    .overlay(Circle().fill(.white).padding(2), alignment: configuration.isOn ? .trailing : .leading)
            }
        } else {
            Toggle(configuration).toggleStyle(.switch)
        }
    }
}
