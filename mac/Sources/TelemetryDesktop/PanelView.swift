import AppKit
import SwiftUI
import TelemetryCore

/// The menu bar icon: a quiet ring that fills across a session with the
/// minutes left beside it, a plain ring otherwise, and a small dot when
/// something waits in the panel. Nothing in a break.
struct MenuBarLabel: View {
    @ObservedObject var model: AppModel

    var body: some View {
        let moment = model.moment
        let progress = moment.phase == .rest ? nil : moment.progress(at: model.clock)
        let dot = model.hasNotice
        HStack(spacing: 3) {
            Image(nsImage: menuIcon(progress: progress, dot: dot, open: moment.phase == .open))
            if let minutes = Rules.label(moment, at: model.clock) {
                Text(minutes).monospacedDigit()
            }
        }
    }
}

func menuIcon(progress: Double?, dot: Bool, open: Bool) -> NSImage {
    let size = NSSize(width: 16, height: 16)
    let image = NSImage(size: size, flipped: false) { rect in
        let ring = NSBezierPath(ovalIn: rect.insetBy(dx: 2, dy: 2))
        ring.lineWidth = 1.6
        NSColor.labelColor.withAlphaComponent(progress == nil ? 0.9 : 0.35).setStroke()
        ring.stroke()
        if let progress {
            let center = NSPoint(x: rect.midX, y: rect.midY)
            let arc = NSBezierPath()
            arc.appendArc(withCenter: center, radius: rect.width / 2 - 2, startAngle: 90, endAngle: 90 - 360 * max(0.02, progress), clockwise: true)
            arc.lineWidth = 2
            arc.lineCapStyle = .round
            NSColor.labelColor.setStroke()
            arc.stroke()
        } else {
            let core = NSBezierPath(ovalIn: NSRect(x: rect.midX - 2, y: rect.midY - 2, width: 4, height: 4))
            NSColor.labelColor.withAlphaComponent(open ? 0.9 : 0.6).setFill()
            core.fill()
        }
        if dot {
            NSColor(Palette.notice).setFill()
            NSBezierPath(ovalIn: NSRect(x: rect.maxX - 5.5, y: rect.maxY - 5.5, width: 5.5, height: 5.5)).fill()
        }
        return true
    }
    // A template keeps the menu bar's own colours; the dot needs its own.
    image.isTemplate = !dot
    return image
}

/// The panel that drops from the menu bar.
struct PanelView: View {
    @ObservedObject var model: AppModel
    @ObservedObject var helper: HelperSupervisor
    @ObservedObject var focus: FocusController

    init(model: AppModel) {
        self.model = model
        helper = model.helper
        focus = model.focus
    }

    var body: some View {
        let moment = model.moment
        let calm = moment.phase == .work || moment.phase == .windDown
        VStack(alignment: .leading, spacing: 10) {
            header(moment)
            notices
            if moment.phase == .work || moment.phase == .windDown || moment.phase == .open {
                SessionCard(model: model, moment: moment)
            }
            if moment.phase == .rest {
                Text("Break. Everything else waits.")
                    .font(.system(size: 13))
                    .foregroundStyle(Palette.muted)
            } else if !calm {
                dayContent(moment)
            }
            footer
        }
        .padding(14)
        .frame(width: 340, alignment: .leading)
        .animation(.easeInOut(duration: 0.35), value: model.moment.phase)
        .task { if !model.headless { await model.store.refresh(["habits", "review", "tasks"]) } }
    }

    private func header(_ moment: Moment) -> some View {
        HStack(spacing: 6) {
            Text(headline(moment))
                .font(.system(size: 13, weight: .semibold))
            Spacer()
            if model.stale || !model.reachable {
                Image(systemName: "icloud.slash")
                    .font(.system(size: 11))
                    .foregroundStyle(Palette.muted)
                    .help("Offline: following the saved timeline")
            }
        }
    }

    private func headline(_ moment: Moment) -> String {
        if model.earn?.enabled != true, model.reply != nil {
            return moment.decision.map { modeName($0.mode) } ?? "Telemetry"
        }
        switch moment.phase {
        case .work, .windDown: return "Working"
        case .open: return model.earn?.free == true ? "Free time" : "Distractions open"
        case .rest: return "Break"
        case .idle:
            if model.earn?.free == true { return "Everything is done" }
            if model.earn?.dead == true { return "Recovery day" }
            return "Today"
        }
    }

    @ViewBuilder
    private var notices: some View {
        if case .stopped(let reason, let restartAt) = helper.state {
            NoticeRow(color: .red) {
                VStack(alignment: .leading, spacing: 6) {
                    Text("Collection stopped (\(reason)).").font(.system(size: 12, weight: .medium))
                    if let restartAt {
                        Text("Starting it again \(restartAt, style: .relative).").font(.system(size: 11)).foregroundStyle(Palette.muted)
                    }
                    HStack {
                        Button("Restart now") { helper.restartNow() }.quietButton()
                        Button("Copy logs") { model.copyLogsNow() }.quietButton()
                    }
                }
            }
        } else if !model.reachable, model.demo == nil {
            NoticeRow(color: .red) {
                HStack {
                    Text("The collector isn't answering.").font(.system(size: 12))
                    Spacer()
                    Button("Copy logs") { model.copyLogsNow() }.quietButton()
                }
            }
        } else if model.stale, let fetched = model.reply?.fetchedAt {
            NoticeRow(color: Palette.muted) {
                Text("Offline since \(fetched.formatted(date: .omitted, time: .shortened)). Following the saved timeline.")
                    .font(.system(size: 12)).foregroundStyle(Palette.muted)
            }
        }
        if let hint = model.visibleBackdate {
            NoticeRow(color: Palette.notice) {
                VStack(alignment: .leading, spacing: 6) {
                    Text("Looks like you started \(hint.task) at \(hint.since.formatted(date: .omitted, time: .shortened)). Start from then?")
                        .font(.system(size: 12))
                    HStack {
                        Button("Start from \(hint.since.formatted(date: .omitted, time: .shortened))") { model.backdate(hint) }.primaryButton()
                        Button("No") { model.backdateDismissed.insert(hint.sessionId) }.quietButton()
                    }
                }
            }
        }
        if let prompt = model.prompt, model.moment.phase != .rest {
            NoticeRow(color: Palette.notice) {
                VStack(alignment: .leading, spacing: 6) {
                    Text(prompt.title).font(.system(size: 12, weight: .medium))
                    if let detail = prompt.detail, !detail.isEmpty {
                        Text(detail).font(.system(size: 11)).foregroundStyle(Palette.muted)
                    }
                    HStack {
                        ForEach(Array(prompt.options.enumerated()), id: \.offset) { index, option in
                            Button(option) { model.answerPrompt(prompt, choice: index) }.quietButton()
                        }
                    }
                }
            }
        }
        if focus.needsSetup, model.moment.phase != .work, model.moment.phase != .windDown {
            FocusSetupRow(focus: focus)
        }
        if let error = model.lastError {
            Text(error).font(.system(size: 11)).foregroundStyle(.red)
        }
    }

    @ViewBuilder
    private func dayContent(_ moment: Moment) -> some View {
        let earn = model.earn
        if earn?.enabled == true {
            if Rules.planDue(earn) {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Today's plan").font(.system(size: 13, weight: .medium))
                        Text("Not confirmed yet").font(.system(size: 11)).foregroundStyle(Palette.muted)
                    }
                    Spacer()
                    Button("Open plan") { model.windows.showPlan(day: earn?.day ?? Rules.dayString(Date())) }.primaryButton()
                }
                .padding(10)
                .card(tint: Palette.notice)
            }
            if earn?.free == true {
                HStack {
                    Text("Every task is done. Distractions are free until bedtime, with breaks.")
                        .font(.system(size: 12))
                    Spacer()
                    if moment.phase == .idle {
                        Button("Start") { model.startFree() }.quietButton()
                    }
                }
                .padding(10)
                .card(tint: Palette.done)
            }
            TaskList(model: model, startable: moment.phase == .idle)
            if earn?.dead == true, let recovery = earn?.recovery, !recovery.isEmpty {
                RecoveryRow(model: model, items: recovery)
            }
            if earn?.free != true {
                BankRow(model: model, startable: moment.phase == .idle)
            }
            if let question = earn?.question, !model.answered.contains(question.sessionId) {
                PendingQuestionRow(model: model, question: question)
            }
            NextHabitRow(store: model.store)
        } else if model.reply == nil, model.reachable {
            // Placeholders in the real layout while the first answer comes.
            ForEach(0..<3, id: \.self) { _ in
                RoundedRectangle(cornerRadius: 6).fill(Palette.line.opacity(0.35)).frame(height: 30)
            }
        }
    }

    /// One row when it fits; otherwise the day's links above the app's.
    private var footer: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 12) {
                dayLinks
                Spacer()
                welcomeLink
                copyLink
            }
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 12) { dayLinks }
                HStack(spacing: 12) {
                    welcomeLink
                    Spacer()
                    copyLink
                }
            }
        }
        .lineLimit(1)
        .padding(.top, 2)
    }

    @ViewBuilder
    private var dayLinks: some View {
        Button("Open Telemetry") { model.windows.showMain() }
            .buttonStyle(.plain)
            .font(.system(size: 12, weight: .medium))
        if model.earn?.enabled == true, [.idle, .open].contains(model.moment.phase) {
            let evening = Calendar.current.component(.hour, from: model.clock) >= 20
            Button("Review the day") { model.windows.showReview() }
                .buttonStyle(.plain)
                .font(.system(size: 12, weight: evening ? .semibold : .regular))
                .foregroundStyle(evening ? Color.primary : Palette.muted)
            Button("Plan") { model.windows.showPlan(day: model.earn?.day ?? Rules.dayString(Date())) }
                .buttonStyle(.plain)
                .font(.system(size: 12))
                .foregroundStyle(Palette.muted)
        }
    }

    private var welcomeLink: some View {
        Button("What Telemetry does") { model.windows.showWelcome() }
            .buttonStyle(.plain)
            .font(.system(size: 12))
            .foregroundStyle(Palette.muted)
    }

    private var copyLink: some View {
        Button("Copy logs") { model.copyLogsNow() }
            .buttonStyle(.plain)
            .font(.system(size: 12))
            .foregroundStyle(Palette.muted)
    }
}

func modeName(_ mode: String) -> String {
    switch mode {
    case "work": return "Work time"
    case "break": return "Break"
    case "closed": return "Focus hours"
    case "leisure": return "Free time"
    case "bedtime": return "Bedtime"
    case "morning": return "Morning"
    case "recovery": return "Recovery"
    default: return mode.prefix(1).uppercased() + mode.dropFirst().replacingOccurrences(of: "_", with: " ")
    }
}

struct NoticeRow<Content: View>: View {
    let color: Color
    @ViewBuilder let content: Content
    var body: some View {
        HStack(alignment: .top, spacing: 8) {
            Circle().fill(color).frame(width: 7, height: 7).padding(.top, 4)
            content
            Spacer(minLength: 0)
        }
    }
}

struct SessionCard: View {
    @ObservedObject var model: AppModel
    let moment: Moment

    var body: some View {
        let task = model.sessionTask
        let kind = moment.session?.kind ?? "work"
        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline) {
                Text(kind == "work" ? (task?.title ?? "Work") : (kind == "free" ? "Free time" : "Window"))
                    .font(.system(size: 15, weight: .semibold))
                Spacer()
                if let left = moment.minutesLeft(at: model.clock) {
                    Text("\(left) min").font(.system(size: 12)).monospacedDigit().foregroundStyle(Palette.muted)
                }
            }
            QuietProgress(value: moment.progress(at: model.clock) ?? 0, tint: kind == "work" ? Palette.calm : Palette.notice)
            if kind == "work", let task {
                HStack {
                    LevelDots(level: task.level ?? 0)
                    Text(Rules.progressText(task, settings: model.settings))
                        .font(.system(size: 11)).foregroundStyle(Palette.muted)
                        .fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 6)
                    // Stopping is possible, never promoted: in a menu
                    // (drawn as its icon offscreen).
                    if flatStyle {
                        Image(systemName: "ellipsis.circle").foregroundStyle(Palette.muted)
                    } else {
                        stopMenu
                    }
                }
            }
        }
        .padding(12)
        .card(cornerRadius: 14)
    }

    private var stopMenu: some View {
                    Menu {
                        Button("Done for today") { model.stop(done: true) }
                        Button("Stop") { model.stop(done: false) }
                    } label: {
                        Image(systemName: "ellipsis.circle").foregroundStyle(Palette.muted)
                    }
                    .menuStyle(.borderlessButton)
                    .menuIndicator(.hidden)
                    .fixedSize()
    }
}

struct TaskList: View {
    @ObservedObject var model: AppModel
    let startable: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(model.tasks) { task in
                HStack(spacing: 10) {
                    LevelDots(level: task.done == true ? 3 : (task.level ?? 0))
                    VStack(alignment: .leading, spacing: 1) {
                        Text(task.title).font(.system(size: 13, weight: .medium)).lineLimit(1)
                        Text(Rules.progressText(task, settings: model.settings))
                            .font(.system(size: 11)).foregroundStyle(task.done == true ? Palette.done : Palette.muted)
                    }
                    Spacer()
                    if task.done != true && startable {
                        Button("Start") { model.startWork(task) }.primaryButton()
                    } else if task.done == true {
                        Image(systemName: "checkmark").font(.system(size: 11, weight: .semibold)).foregroundStyle(Palette.done)
                    }
                }
                .padding(.vertical, 7)
                if task.id != model.tasks.last?.id {
                    Divider().opacity(0.5)
                }
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 4)
        .card()
    }
}

struct BankRow: View {
    @ObservedObject var model: AppModel
    let startable: Bool

    var body: some View {
        let earn = model.earn
        let minutes = Int((earn?.bank?.minutes ?? 0).rounded())
        let gray = (earn?.bank?.grayscaleMinutes ?? 0) >= (earn?.bank?.minutes ?? 0) && minutes > 0 || earn?.dead == true
        let needs = earn?.gate?.met == false ? (earn?.gate?.needs ?? []).map(\.title) : []
        let canOpen = earn?.canOpen ?? (minutes > 0 && needs.isEmpty)
        HStack(spacing: 10) {
            Image(systemName: "sparkles").font(.system(size: 12)).foregroundStyle(minutes > 0 ? Palette.notice : Palette.muted)
            VStack(alignment: .leading, spacing: 1) {
                Text(minutes > 0 ? "Distractions: \(minutes) min" + (gray ? ", grayscale" : "") : "Distractions: none yet")
                    .font(.system(size: 12, weight: .medium))
                if !needs.isEmpty {
                    Text("Opens after \(needs.joined(separator: ", "))").font(.system(size: 11)).foregroundStyle(Palette.muted)
                } else if minutes > 0, !canOpen, let reason = earn?.openReason, !reason.isEmpty {
                    Text(reason).font(.system(size: 11)).foregroundStyle(Palette.muted)
                } else if minutes == 0 {
                    Text("Each level of a task adds some").font(.system(size: 11)).foregroundStyle(Palette.muted)
                }
            }
            Spacer()
            if canOpen && startable {
                Button("Open") { model.openWindow() }.quietButton()
            }
        }
        .padding(10)
        .card()
    }
}

struct RecoveryRow: View {
    @ObservedObject var model: AppModel
    let items: [Recovery]

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Calm things").font(.system(size: 12, weight: .medium))
            FlowRow(items: items) { item in
                Button {
                    if !item.done { model.recovery(item.item) }
                } label: {
                    HStack(spacing: 4) {
                        if item.done { Image(systemName: "checkmark").font(.system(size: 9, weight: .bold)) }
                        Text(item.item)
                    }
                    .font(.system(size: 12))
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .foregroundStyle(item.done ? Palette.done : Color.primary)
                    .background(Capsule().fill(item.done ? Palette.done.opacity(0.15) : Palette.line.opacity(0.35)))
                }
                .buttonStyle(.plain)
            }
        }
        .padding(10)
        .card()
    }
}

/// Chips that wrap onto the next line.
struct FlowRow<Item: Hashable, Content: View>: View {
    let items: [Item]
    @ViewBuilder let content: (Item) -> Content
    var body: some View {
        FlowLayout(spacing: 6) {
            ForEach(items, id: \.self) { content($0) }
        }
    }
}

struct FlowLayout: Layout {
    var spacing: CGFloat
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? 300
        var x: CGFloat = 0, y: CGFloat = 0, line: CGFloat = 0
        for view in subviews {
            let size = view.sizeThatFits(.unspecified)
            if x + size.width > width, x > 0 { x = 0; y += line + spacing; line = 0 }
            x += size.width + spacing
            line = max(line, size.height)
        }
        return CGSize(width: width, height: y + line)
    }
    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX, y = bounds.minY, line: CGFloat = 0
        for view in subviews {
            let size = view.sizeThatFits(.unspecified)
            if x + size.width > bounds.maxX, x > bounds.minX { x = bounds.minX; y += line + spacing; line = 0 }
            view.place(at: CGPoint(x: x, y: y), proposal: .unspecified)
            x += size.width + spacing
            line = max(line, size.height)
        }
    }
}

/// The next habit not ticked today, with its tick.
struct NextHabitRow: View {
    @ObservedObject var store: DataStore
    var body: some View {
        let weekday = Days.weekday(store.today)
        if let habit = store.habits.first(where: { !$0.isArchived && $0.id > 0 && $0.applies(on: weekday) && !store.ticked($0.id) }),
           store.reviews[store.today] != nil {
            HStack(spacing: 10) {
                Image(systemName: "circle").font(.system(size: 12)).foregroundStyle(Palette.muted)
                VStack(alignment: .leading, spacing: 1) {
                    Text(habit.name).font(.system(size: 12, weight: .medium))
                    Text("Next habit").font(.system(size: 11)).foregroundStyle(Palette.muted)
                }
                Spacer()
                Button("Done") { store.tick(habit.id, true) }.quietButton()
            }
            .padding(10)
            .card()
        }
    }
}

struct PendingQuestionRow: View {
    @ObservedObject var model: AppModel
    let question: Question
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Was the last session for \(question.task ?? "the task")?").font(.system(size: 12, weight: .medium))
            HStack {
                Button("Yes") { model.answer(question, "yes") }.quietButton()
                Button("Partly") { model.answer(question, "partly") }.quietButton()
                Button("No") { model.answer(question, "no") }.quietButton()
            }
        }
        .padding(10)
        .card()
    }
}

struct FocusSetupRow: View {
    @ObservedObject var focus: FocusController
    @State private var open = false
    var body: some View {
        NoticeRow(color: Palette.calm) {
            VStack(alignment: .leading, spacing: 6) {
                Button {
                    withAnimation { open.toggle() }
                } label: {
                    HStack(spacing: 4) {
                        Text("Set up Focus for work sessions").font(.system(size: 12, weight: .medium))
                        Image(systemName: open ? "chevron.up" : "chevron.down").font(.system(size: 9))
                    }
                }
                .buttonStyle(.plain)
                if open {
                    ForEach(Array(FocusController.steps.enumerated()), id: \.offset) { index, step in
                        Text("\(index + 1). \(step)").font(.system(size: 11)).foregroundStyle(Palette.muted)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    HStack {
                        Button("Open Shortcuts") { NSWorkspace.shared.open(URL(fileURLWithPath: "/System/Applications/Shortcuts.app")) }.quietButton()
                        Button("Check again") { focus.check() }.quietButton()
                        Button("Not now") { focus.hideSetup() }.buttonStyle(.plain).font(.system(size: 11)).foregroundStyle(Palette.muted)
                    }
                }
            }
        }
    }
}
