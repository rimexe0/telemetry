import SwiftUI
import TelemetryCore

/// Today: the plan's tasks with their levels and Start, the running
/// session, the pending question, the distractions, the calm things of a
/// dead day and today's habits.
struct TodayPage: View {
    @ObservedObject var model: AppModel
    @ObservedObject var store: DataStore

    var body: some View {
        let moment = model.moment
        let earn = model.earn
        Form {
            if [.work, .windDown, .open].contains(moment.phase) {
                Section("Now") { SessionRow(model: model, moment: moment) }
            } else if moment.phase == .rest {
                Section { Text("Break. Everything else waits.").foregroundStyle(.secondary) }
            }
            if let question = earn?.question, !model.answered.contains(question.sessionId), moment.phase != .rest {
                Section("Was the last session for \(question.task ?? "the task")?") {
                    QuestionRow(model: model, question: question)
                }
            }
            if Rules.planDue(earn) {
                Section {
                    LabeledContent("Today's plan isn't confirmed yet") {
                        Button("Open plan") { model.navigation.place = .plan }.buttonStyle(.borderedProminent)
                    }
                }
            }
            Section("Tasks") { tasks(moment) }
            if earn?.enabled == true {
                Section("Distractions") { DistractionsRow(model: model, startable: moment.phase == .idle) }
            }
            if earn?.dead == true, let recovery = earn?.recovery, !recovery.isEmpty {
                Section("Calm things") {
                    ForEach(recovery, id: \.item) { item in
                        Toggle(item.item, isOn: Binding(get: { item.done }, set: { if $0 && !item.done { model.recovery(item.item) } }))
                            .toggleStyle(.checkbox)
                            .disabled(item.done)
                    }
                }
            }
            Section("Habits") { HabitTicks(store: store) }
        }
        .formStyle(.grouped)
        .navigationTitle("Today")
        .navigationSubtitle(Date().formatted(date: .complete, time: .omitted))
    }

    @ViewBuilder
    private func tasks(_ moment: Moment) -> some View {
        if model.reply == nil && model.reachable {
            PlaceholderRows()
        } else if model.tasks.isEmpty {
            LabeledContent(store.tasks.isEmpty ? "No tasks yet" : "No tasks planned today") {
                Button(store.tasks.isEmpty ? "Add tasks" : "Plan today") { model.navigation.place = store.tasks.isEmpty ? .tasks : .plan }
            }
        } else {
            ForEach(model.tasks) { task in
                TaskProgressRow(model: model, task: task, startable: moment.phase == .idle)
            }
        }
    }
}

struct TaskProgressRow: View {
    @ObservedObject var model: AppModel
    let task: EarnTask
    let startable: Bool

    var body: some View {
        HStack(spacing: 10) {
            Levels(level: task.done == true ? 3 : (task.level ?? 0))
            VStack(alignment: .leading, spacing: 2) {
                Text(task.title)
                Text(Rules.progressText(task, settings: model.settings))
                    .font(.caption)
                    .foregroundStyle(task.done == true ? AnyShapeStyle(.green) : AnyShapeStyle(.secondary))
            }
            Spacer()
            if task.done == true {
                Image(systemName: "checkmark").foregroundStyle(.green)
            } else if startable {
                Button("Start") { model.startWork(task) }.buttonStyle(.borderedProminent)
            }
        }
    }
}

struct SessionRow: View {
    @ObservedObject var model: AppModel
    let moment: Moment

    var body: some View {
        let kind = moment.session?.kind ?? "work"
        let task = model.sessionTask
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(kind == "work" ? (task?.title ?? "Work") : (kind == "free" ? "Free time" : "Distractions open")).font(.headline)
                Spacer()
                if let left = moment.minutesLeft(at: model.clock) {
                    Text("\(left) min left").monospacedDigit().foregroundStyle(.secondary)
                }
                if kind == "work" {
                    // Stopping is possible, never promoted.
                    Menu {
                        Button("Done for today") { model.stop(done: true) }
                        Button("Stop") { model.stop(done: false) }
                    } label: { Image(systemName: "ellipsis.circle") }
                        .menuStyle(.borderlessButton)
                        .menuIndicator(.hidden)
                        .fixedSize()
                }
            }
            ProgressView(value: moment.progress(at: model.clock) ?? 0)
            if kind == "work", let task {
                HStack {
                    Levels(level: task.level ?? 0)
                    Text(Rules.progressText(task, settings: model.settings)).font(.caption).foregroundStyle(.secondary)
                }
            }
        }
    }
}

struct QuestionRow: View {
    @ObservedObject var model: AppModel
    let question: Question
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            ForEach(question.seenItems.prefix(4), id: \.self) { item in
                LabeledContent(item.name, value: "\(Int(item.minutes.rounded())) min")
            }
            ForEach(Rules.insightLines(question.insights), id: \.self) { line in
                Text(line).font(.caption).foregroundStyle(.secondary)
            }
            HStack {
                Button("Yes") { model.answer(question, "yes") }.buttonStyle(.borderedProminent)
                Button("Partly") { model.answer(question, "partly") }
                Button("No") { model.answer(question, "no") }
            }
        }
    }
}

/// The distractions: the gate, the earned minutes and Open.
struct DistractionsRow: View {
    @ObservedObject var model: AppModel
    let startable: Bool

    var body: some View {
        let earn = model.earn
        let minutes = Int((earn?.bank?.minutes ?? 0).rounded())
        let gray = earn?.dead == true || (minutes > 0 && (earn?.bank?.grayscaleMinutes ?? 0) >= (earn?.bank?.minutes ?? 0))
        let needs = earn?.gate?.met == false ? (earn?.gate?.needs ?? []).map(\.title) : []
        let canOpen = earn?.canOpen ?? (minutes > 0 && needs.isEmpty)
        if earn?.free == true {
            LabeledContent("Every task is done. Distractions are free until bedtime, with breaks.") {
                if startable { Button("Start") { model.startFree() } }
            }
        } else {
            LabeledContent {
                if canOpen && startable { Button("Open") { model.openWindow() } }
            } label: {
                Text(minutes > 0 ? "\(minutes) min earned" + (gray ? ", grayscale" : "") : "None earned yet")
                if !needs.isEmpty {
                    Text("Opens after \(needs.joined(separator: ", "))")
                } else if minutes > 0, !canOpen, let reason = earn?.openReason, !reason.isEmpty {
                    Text(reason)
                } else if minutes == 0 {
                    Text("Each level of a task adds some")
                }
            }
        }
    }
}

/// Today's habits as checkboxes.
struct HabitTicks: View {
    @ObservedObject var store: DataStore
    var body: some View {
        let today = Days.weekday(store.today)
        let shown = store.habits.filter { !$0.isArchived && $0.applies(on: today) }
        if !store.loaded.contains("habits") && shown.isEmpty {
            PlaceholderRows(count: 2)
        } else if shown.isEmpty {
            LabeledContent("No habits yet") { Button("Add habits") { store.model.navigation.place = .habits } }
        } else {
            ForEach(shown) { habit in
                Toggle(isOn: Binding(get: { store.ticked(habit.id) }, set: { store.tick(habit.id, $0) })) {
                    Text(habit.name)
                    if let group = habit.group, !group.isEmpty { Text(group) }
                }
                .toggleStyle(.checkbox)
            }
        }
    }
}
