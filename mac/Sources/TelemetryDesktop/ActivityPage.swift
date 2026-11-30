import Charts
import SwiftUI
import TelemetryCore

/// A day's activity: the timeline, top apps and sites, the week, and the
/// evening review with the agent's insight. Missing records are shown as
/// missing, never as time off.
struct ActivityPage: View {
    @ObservedObject var model: AppModel
    @ObservedObject var store: DataStore
    @ObservedObject var nav: Navigation

    private var day: String { nav.activityDay ?? store.today }

    var body: some View {
        let dayBinding = Binding(get: { day }, set: { nav.activityDay = $0 })
        Form {
            Section("Timeline") { timeline }
            Section("Top apps") { usage(\.apps) }
            Section("Top sites") { usage(\.sites) }
            Section("The week") { week }
            Section("Review") { review }
        }
        .formStyle(.grouped)
        .navigationTitle("Activity")
        .navigationSubtitle(Days.title(day, today: store.today))
        .toolbar {
            ToolbarItem(placement: .navigation) { DaySwitcher(day: dayBinding, today: store.today, latest: store.today) }
        }
        .modifier(SwipeDays { by in
            let next = Days.shift(day, by: by)
            if next <= store.today { nav.activityDay = next }
        })
        .task(id: day) {
            await store.refresh(["summary", "deviceDay", "review", "week"], day: day)
            // The day before is read ahead, so going back shows it at once.
            await store.refresh(["summary", "deviceDay", "review"], day: Days.shift(day, by: -1))
        }
    }

    @ViewBuilder
    private var timeline: some View {
        if let deviceDay = store.deviceDays[day] {
            DayTimeline(day: deviceDay)
        } else {
            DayTimeline(day: DemoCatalog.deviceDay(today: day, now: Date())).redacted(reason: .placeholder).opacity(0.3)
        }
    }

    @ViewBuilder
    private func usage(_ part: KeyPath<ActivitySummary.Device, [Usage]?>) -> some View {
        if let summary = store.summaries[day] {
            let merged = top(summary, part)
            if merged.isEmpty {
                Text("Nothing was recorded.").foregroundStyle(.secondary)
            }
            ForEach(merged, id: \.name) { item in
                LabeledContent {
                    Text(Days.minutes(item.minutes)).monospacedDigit()
                } label: {
                    HStack(spacing: 6) {
                        Text(item.name)
                        if item.distraction { Image(systemName: "exclamationmark.circle").foregroundStyle(.orange).help("A distraction") }
                    }
                    Text(item.devices)
                }
            }
        } else {
            PlaceholderRows()
        }
    }

    private struct Row {
        var name: String
        var minutes: Double
        var distraction: Bool
        var devices: String
    }

    /// The day's top items across devices, by time.
    private func top(_ summary: ActivitySummary, _ part: KeyPath<ActivitySummary.Device, [Usage]?>) -> [Row] {
        var rows: [String: Row] = [:]
        for device in summary.devices {
            for usage in device[keyPath: part] ?? [] {
                var row = rows[usage.shownName] ?? Row(name: usage.shownName, minutes: 0, distraction: false, devices: "")
                row.minutes += usage.minutes
                row.distraction = row.distraction || usage.label == "distraction"
                let name = device.device == "mac" ? "Mac" : (device.device == "phone" ? "Phone" : device.device)
                row.devices = row.devices.isEmpty ? name : (row.devices.contains(name) ? row.devices : row.devices + ", " + name)
                rows[usage.shownName] = row
            }
        }
        return Array(rows.values.sorted { $0.minutes > $1.minutes }.prefix(8))
    }

    @ViewBuilder
    private var week: some View {
        if let rows = store.weeks[day]?.days, !rows.isEmpty {
            Chart {
                ForEach(rows) { row in
                    BarMark(x: .value("Day", Days.title(row.date, today: store.today)), y: .value("Hours", row.screenMinutes / 60))
                        .foregroundStyle(by: .value("Kind", "Screen"))
                        .position(by: .value("Kind", "Screen"))
                    BarMark(x: .value("Day", Days.title(row.date, today: store.today)), y: .value("Hours", row.distractionMinutes / 60))
                        .foregroundStyle(by: .value("Kind", "Distractions"))
                        .position(by: .value("Kind", "Distractions"))
                }
            }
            .chartForegroundStyleScale(["Screen": Color.blue, "Distractions": Color.orange])
            .chartYAxisLabel("hours")
            .frame(height: 160)
        } else {
            Color.secondary.opacity(0.08).frame(height: 160).clipShape(RoundedRectangle(cornerRadius: 6))
        }
    }

    @ViewBuilder
    private var review: some View {
        if let review = store.reviews[day] {
            let work = review.sessions.filter { $0.kind == "work" }
            let open = review.sessions.filter { $0.kind != "work" }
            LabeledContent("Work sessions", value: "\(work.count)")
            ForEach(work) { session in
                LabeledContent(session.task ?? "Work") {
                    Text(answerText(session.answer)).foregroundStyle(.secondary)
                }
                .padding(.leading, 12)
            }
            if !open.isEmpty {
                LabeledContent("Distraction sessions", value: "\(open.count), \(Days.minutes(open.compactMap(\.minutes).reduce(0, +)))")
            }
            if review.urgentBreaks > 0 {
                LabeledContent("Breaks ended as urgent", value: "\(review.urgentBreaks)")
            }
            if !review.habits.isEmpty {
                LabeledContent("Habits", value: "\(review.habits.filter(\.done).count) of \(review.habits.count)")
            }
            if let insight = review.insight, !insight.text.isEmpty {
                GroupBox {
                    Label(insight.text, systemImage: "sparkles").frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            if day == store.today {
                HStack {
                    Spacer()
                    Button("Plan tomorrow") {
                        nav.planDay = Days.shift(store.today, by: 1)
                        nav.place = .plan
                    }
                    .buttonStyle(.borderedProminent)
                }
            }
        } else {
            PlaceholderRows()
        }
    }

    private func answerText(_ answer: String?) -> String {
        switch answer {
        case "yes": return "for the task"
        case "partly": return "partly"
        case "no": return "not for it"
        default: return "not answered"
        }
    }
}

/// The day as bars from waking to now, one line per device: task, other
/// and distraction time; gaps are times with no records.
struct DayTimeline: View {
    let day: DeviceDay

    var body: some View {
        let chunks = day.day.chunks
        let start = ([day.wokeAt].compactMap { $0 } + chunks.map(\.start)).min() ?? Date()
        let end = max(chunks.map(\.end).max() ?? start.addingTimeInterval(3600), start.addingTimeInterval(3600))
        let devices = Array(Set(chunks.map(\.device))).sorted()
        VStack(alignment: .leading, spacing: 6) {
            ForEach(devices.isEmpty ? ["mac"] : devices, id: \.self) { device in
                HStack(spacing: 8) {
                    Text(device == "mac" ? "Mac" : (device == "phone" ? "Phone" : device)).font(.caption).foregroundStyle(.secondary).frame(width: 44, alignment: .leading)
                    GeometryReader { geometry in
                        let span = end.timeIntervalSince(start)
                        ZStack(alignment: .leading) {
                            RoundedRectangle(cornerRadius: 3).fill(Color.secondary.opacity(0.08))
                            ForEach(Array(chunks.filter { $0.device == device }.enumerated()), id: \.offset) { _, chunk in
                                let x = geometry.size.width * chunk.start.timeIntervalSince(start) / span
                                let width = max(1, geometry.size.width * chunk.end.timeIntervalSince(chunk.start) / span)
                                RoundedRectangle(cornerRadius: 2)
                                    .fill(color(chunk.kind))
                                    .frame(width: width)
                                    .offset(x: x)
                                    .help("\(chunk.task ?? chunk.items?.first?.shownName ?? chunk.kind), \(Days.minutes(chunk.activeMinutes ?? 0))")
                            }
                        }
                    }
                    .frame(height: 16)
                }
            }
            HStack {
                Text(start.formatted(date: .omitted, time: .shortened))
                Spacer()
                legend("Task", .green)
                legend("Other", .gray)
                legend("Distraction", .orange)
                Spacer()
                Text(end.formatted(date: .omitted, time: .shortened))
            }
            .font(.caption2)
            .foregroundStyle(.secondary)
            .padding(.leading, 52)
        }
    }

    private func legend(_ title: String, _ color: Color) -> some View {
        HStack(spacing: 3) {
            Circle().fill(color).frame(width: 7, height: 7)
            Text(title)
        }
    }

    private func color(_ kind: String) -> Color {
        switch kind {
        case "task": return .green
        case "distraction": return .orange
        default: return .gray.opacity(0.6)
        }
    }
}
