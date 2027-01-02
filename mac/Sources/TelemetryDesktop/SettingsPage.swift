import AppKit
import SwiftUI
import TelemetryCore

/// Settings: distractions (earned), bedtime and distraction times, what
/// counts as a distraction, the browser extension, devices, Focus, and
/// what Telemetry does.
struct SettingsPage: View {
    @ObservedObject var model: AppModel
    @ObservedObject var store: DataStore
    @ObservedObject var nav: Navigation

    var body: some View {
        Form {
            switch nav.settingsTab {
            case .distractions: EarnEditor(store: store, setup: false)
            case .times: TimesSettings(store: store)
            case .labels: LabelsSettings(store: store)
            case .browser: ExtensionSetup(model: model, store: store)
            case .devices: DevicesSettings(store: store)
            case .focus: FocusSettings(focus: model.focus)
            case .about: AboutSettings(model: model, helper: model.helper)
            }
        }
        .formStyle(.grouped)
        .navigationTitle("Settings")
        .toolbar {
            ToolbarItem(placement: .principal) {
                Picker("Settings", selection: $nav.settingsTab) {
                    ForEach(SettingsTab.allCases) { Text($0.rawValue).tag($0) }
                }
                .pickerStyle(.segmented)
                .labelsHidden()
            }
        }
        .task(id: nav.settingsTab) {
            switch nav.settingsTab {
            case .labels: await store.refresh(["labels", "policy", "lock"])
            case .devices: await store.refresh("devices")
            case .browser: await store.refresh("extensions")
            case .times: await store.refresh(["lock", "policy"])
            default: await store.refresh(["policy", "habits", "tasks"])
            }
        }
    }
}

/// Earned distractions, as the panel's Settings → Distractions: what must
/// be done before any window, what unlocks minutes, the calm things of a
/// dead day, and the pomodoro numbers under Advanced. Suggestions are only
/// offered; nothing is kept until Save.
struct EarnEditor: View {
    @ObservedObject var store: DataStore
    /// In Setup: earning stays as it is; Setup's last step turns it on.
    let setup: Bool
    @State private var draft = EarnConfig()
    @State private var synced = false
    @State private var newCalm = ""

    var body: some View {
        let shown = draft.filled()
        let habits = store.habits.filter { !$0.isArchived && $0.id > 0 }
        let tasks = store.tasks.filter { !$0.archived && $0.id > 0 }
        let groups = Array(Set(habits.compactMap { $0.group?.isEmpty == false ? $0.group : nil })).sorted()
        let options: [(String, [EarnItem])] = [("Groups", groups.map { EarnItem(kind: "group", id: $0) }),
                                               ("Habits", habits.map { EarnItem(kind: "habit", id: String($0.id)) }),
                                               ("Tasks", tasks.map { EarnItem(kind: "task", id: String($0.id)) })].filter { !$0.1.isEmpty }
        let name = { (item: EarnItem) in earnItemName(item, habits: store.habits, tasks: store.tasks) }
        Group {
            if !setup {
                Section {
                    Toggle("Earned distractions", isOn: $draft.enabled)
                    if let from = store.policy?.earnNextFrom, from > Date() {
                        Text("A looser change waits until \(from.formatted(date: .abbreviated, time: .shortened)).").foregroundStyle(.secondary)
                    }
                }
            }
            Section("Before any window") {
                if draft.required.isEmpty { Text("Any one habit").foregroundStyle(.secondary) }
                ForEach(draft.required, id: \.self) { item in
                    LabeledContent(name(item)) {
                        Button { draft.required.removeAll { $0 == item } } label: { Image(systemName: "minus.circle") }.buttonStyle(.borderless)
                    }
                }
                if !options.isEmpty {
                    Menu("Add") {
                        ForEach(options, id: \.0) { group in
                            Section(group.0) {
                                ForEach(group.1, id: \.self) { item in
                                    Button(name(item)) { draft.required.append(item) }.disabled(draft.required.contains(item))
                                }
                            }
                        }
                    }
                    .fixedSize()
                }
            }
            Section("Unlocks") {
                ForEach(draft.rules.indices, id: \.self) { index in
                    RuleRow(rule: $draft.rules[index], options: options, name: name) { draft.rules.remove(at: index) }
                }
                if let first = options.first?.1.first {
                    Button("Add an unlock") { draft.rules.append(EarnRule(item: first, minutes: shown.windowMinutes, grayscale: true)) }
                }
                let suggestions = draft.groupSuggestions(store.habits)
                if !suggestions.isEmpty {
                    FlowLayout(spacing: 6) {
                        ForEach(suggestions, id: \.self) { group in
                            SuggestionButton(title: "\(group) → \(shown.windowMinutes) min grayscale until 11:00") {
                                draft.rules.append(EarnRule(item: EarnItem(kind: "group", id: group), minutes: shown.windowMinutes, grayscale: true, until: "11:00"))
                            }
                        }
                    }
                }
            }
            Section("Calm things for dead days") {
                ForEach(draft.recovery, id: \.self) { item in
                    LabeledContent(item) {
                        Button { draft.recovery.removeAll { $0 == item } } label: { Image(systemName: "minus.circle") }.buttonStyle(.borderless)
                    }
                }
                if !draft.calmLeft.isEmpty {
                    FlowLayout(spacing: 6) {
                        ForEach(draft.calmLeft, id: \.self) { item in
                            SuggestionButton(title: item) { draft.recovery.append(item) }
                        }
                    }
                }
                HStack {
                    TextField("New calm thing", text: $newCalm).onSubmit(addCalm)
                    Button("Add", action: addCalm).disabled(newCalm.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            Section {
                DisclosureGroup("Advanced") {
                    NumberRow(label: "Pomodoro", unit: "min", value: $draft.workMinutes, placeholder: shown.workMinutes)
                    NumberRow(label: "Break", unit: "min", value: $draft.breakMinutes, placeholder: shown.breakMinutes)
                    NumberRow(label: "Long break", unit: "min", value: $draft.longBreakMinutes, placeholder: shown.longBreakMinutes)
                    NumberRow(label: "Long break every", unit: "pomodoros", value: $draft.longBreakEvery, placeholder: shown.longBreakEvery)
                    NumberRow(label: "Wind-down", unit: "min", value: $draft.windDownMinutes, placeholder: shown.windDownMinutes)
                    NumberRow(label: "A window opens at most", unit: "min", value: $draft.windowMinutes, placeholder: shown.windowMinutes)
                    NumberRow(label: "Free stretch", unit: "min", value: $draft.freeMinutes, placeholder: shown.freeMinutes)
                    NumberRow(label: "Break after a window or free stretch", unit: "min", value: $draft.freeBreakMinutes, placeholder: shown.freeBreakMinutes)
                    NumberRow(label: "A calm thing unlocks", unit: "min", value: $draft.recoveryMinutes, placeholder: shown.recoveryMinutes)
                }
            }
            if !setup {
                Section {
                    HStack {
                        Text("Asking less starts after the next bedtime.").font(.caption).foregroundStyle(.secondary)
                        Spacer()
                        Button("Save") { save() }.buttonStyle(.borderedProminent).disabled(store.policy == nil || draft == store.policy?.earn)
                    }
                }
            }
        }
        .onAppear(perform: sync)
        .onChange(of: store.policy) { _, _ in sync() }
        .onChange(of: draft) { _, value in if setup { store.setupEarn = value } }
    }

    private func sync() {
        guard !synced || (!setup && store.policy?.earn == nil) else { return }
        if let earn = setup ? (store.setupEarn ?? store.policy?.earn) : store.policy?.earn {
            draft = earn
            synced = true
        } else if store.policy != nil {
            synced = true
        }
    }

    private func addCalm() {
        let value = newCalm.trimmingCharacters(in: .whitespaces)
        newCalm = ""
        if !value.isEmpty && !draft.recovery.contains(where: { $0.lowercased() == value.lowercased() }) { draft.recovery.append(value) }
    }

    private func save() {
        guard var version = store.policy else { return }
        version.earn = draft
        store.savePolicy(version, note: "Earned distractions set in the Mac app")
    }
}

struct RuleRow: View {
    @Binding var rule: EarnRule
    let options: [(String, [EarnItem])]
    let name: (EarnItem) -> String
    let remove: () -> Void

    var body: some View {
        HStack {
            Picker("Item", selection: $rule.item) {
                ForEach(options, id: \.0) { group in
                    Section(group.0) { ForEach(group.1, id: \.self) { Text(name($0)).tag($0) } }
                }
                if !options.contains(where: { $0.1.contains(rule.item) }) { Text(name(rule.item)).tag(rule.item) }
            }
            .labelsHidden()
            .fixedSize()
            Text("→")
            TextField("Minutes", value: $rule.minutes, format: .number)
                .labelsHidden()
                .multilineTextAlignment(.trailing)
                .frame(width: 44)
            Text("min")
            Toggle("grayscale", isOn: Binding(get: { rule.grayscale ?? false }, set: { rule.grayscale = $0 })).toggleStyle(.checkbox)
            Text("until")
            TextField("Until", text: Binding(get: { rule.until ?? "" }, set: { rule.until = $0.isEmpty ? nil : $0 }), prompt: Text("HH:MM"))
                .labelsHidden()
                .frame(width: 60)
            Spacer()
            Button(action: remove) { Image(systemName: "minus.circle") }.buttonStyle(.borderless)
        }
        .controlSize(.small)
    }
}

/// A number where empty (zero) keeps the default, shown greyed.
struct NumberRow: View {
    let label: String
    let unit: String
    @Binding var value: Int
    let placeholder: Int
    var body: some View {
        LabeledContent(label) {
            HStack(spacing: 4) {
                TextField("", value: Binding(get: { value == 0 ? nil : value }, set: { value = $0 ?? 0 }), format: .number,
                          prompt: Text("\(placeholder)"))
                    .multilineTextAlignment(.trailing)
                    .frame(width: 56)
                Text(unit).foregroundStyle(.secondary)
            }
        }
    }
}

/// Bedtime and the times distractions may open.
struct TimesSettings: View {
    @ObservedObject var store: DataStore
    @State private var bedtime = LockReply.Bedtime(enabled: false)
    @State private var times: [TimeWindow] = []
    @State private var synced = false

    var body: some View {
        Group {
            Section {
                Toggle("Bedtime", isOn: $bedtime.enabled)
                if bedtime.enabled {
                    ClockPicker(label: "Starts", text: Binding(get: { bedtime.start ?? "23:00" }, set: { bedtime.start = $0 }))
                    ClockPicker(label: "Ends", text: Binding(get: { bedtime.end ?? "07:00" }, set: { bedtime.end = $0 }))
                }
                HStack {
                    if let from = store.lock?.bedtimeNextFrom.flatMap(JSON.parseDate), from > Date() {
                        Text("A looser change waits until \(from.formatted(date: .abbreviated, time: .shortened)).").font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button("Save bedtime") { store.saveBedtime(bedtime) }.disabled(store.lock == nil || bedtime == store.lock?.bedtime)
                }
            } header: {
                Text("Bedtime")
            } footer: {
                Text("Bedtime closes distractions only.")
            }
            Section("Distraction times") {
                if times.isEmpty { Text("Any time, once earned.").foregroundStyle(.secondary) }
                ForEach(times.indices, id: \.self) { index in
                    HStack {
                        ClockPicker(label: "From", text: $times[index].start)
                        ClockPicker(label: "until", text: $times[index].end)
                        Button { times.remove(at: index) } label: { Image(systemName: "minus.circle") }.buttonStyle(.borderless)
                    }
                }
                HStack {
                    Button("Add a time") { times.append(TimeWindow(start: "19:00", end: "22:00")) }
                    Spacer()
                    Button("Save times") {
                        guard var version = store.policy else { return }
                        version.distractionTimes = times
                        store.savePolicy(version, note: "Distraction times set in the Mac app")
                    }
                    .disabled(store.policy == nil || times == store.policy?.distractionTimes)
                }
            }
        }
        .onAppear(perform: sync)
        .onChange(of: store.lock) { _, _ in sync() }
        .onChange(of: store.policy) { _, _ in sync() }
    }

    private func sync() {
        guard !synced, let lock = store.lock, let policy = store.policy else { return }
        bedtime = lock.bedtime
        times = policy.distractionTimes
        synced = true
    }
}

/// An "HH:MM" text as the system's time field.
struct ClockPicker: View {
    let label: String
    @Binding var text: String
    var body: some View {
        DatePicker(label, selection: Binding(get: {
            let parts = text.split(separator: ":").compactMap { Int($0) }
            return Calendar.current.date(bySettingHour: parts.first ?? 0, minute: parts.count > 1 ? parts[1] : 0, second: 0, of: Date()) ?? Date()
        }, set: { date in
            let parts = Calendar.current.dateComponents([.hour, .minute], from: date)
            text = String(format: "%02d:%02d", parts.hour ?? 0, parts.minute ?? 0)
        }), displayedComponents: .hourAndMinute)
    }
}

/// What counts as a distraction: the groups, the labels (which drive
/// blocking) and the agent's proposals waiting for a yes.
struct LabelsSettings: View {
    @ObservedObject var store: DataStore
    var body: some View {
        Group {
            if let limit = store.lock?.postLimit { PostLimitSettings(store: store, limit: limit) }
            if let groups = store.policy?.distractionGroups, !groups.isEmpty {
                Section("Distraction groups") {
                    Text(groups.joined(separator: ", "))
                }
            }
            if let proposals = store.labels?.proposals.filter({ $0.status == "pending" }), !proposals.isEmpty {
                Section("Proposed") {
                    ForEach(proposals) { proposal in
                        VStack(alignment: .leading, spacing: 4) {
                            ForEach(proposal.changes, id: \.self) { change in
                                Text("\(change.action == "remove" ? "Remove" : "Label") \(change.match)\(change.label.map { " as \($0)" } ?? "")")
                            }
                            Text(proposal.reason).font(.caption).foregroundStyle(.secondary)
                            HStack {
                                Button("Accept") { store.decide(proposal, accept: true) }.buttonStyle(.borderedProminent)
                                Button("Reject") { store.decide(proposal, accept: false) }
                            }
                        }
                    }
                }
            }
            Section {
                if let labels = store.labels?.labels {
                    if labels.isEmpty { Text("No labels yet.").foregroundStyle(.secondary) }
                    ForEach(labels.sorted { $0.match < $1.match }) { label in
                        LabeledContent {
                            Button { store.removeLabel(label) } label: { Image(systemName: "minus.circle") }
                                .buttonStyle(.borderless)
                                .help("Remove this label")
                        } label: {
                            Text(label.match)
                            Text("\(label.kind == "site" ? "Site" : "App") · \(label.label)")
                        }
                    }
                } else {
                    PlaceholderRows()
                }
            } header: {
                Text("Labels")
            } footer: {
                Text("Labelled distractions are closed until earned.")
            }
        }
    }
}

/// How many social media posts a day may be seen, X and Reddit together.
struct PostLimitSettings: View {
    @ObservedObject var store: DataStore
    let limit: LockReply.PostLimit
    @State private var perDay = 0
    @State private var singlePages = false

    var body: some View {
        Section {
            LabeledContent("X and Reddit together") {
                TextField("", value: $perDay, format: .number).multilineTextAlignment(.trailing).frame(width: 56)
            }
            .disabled(singlePages)
            Toggle("Only single posts and videos, no feeds", isOn: $singlePages)
            HStack {
                if let from = store.lock?.postLimitNextFrom.flatMap(JSON.parseDate), from > Date() {
                    Text("A looser change waits until \(from.formatted(date: .abbreviated, time: .shortened)).").font(.caption).foregroundStyle(.secondary)
                }
                Spacer()
                Button("Save") { store.savePostLimit(.init(perDay: min(max(perDay, 0), 1000), singlePages: singlePages)) }
                    .disabled(perDay == limit.perDay && singlePages == (limit.singlePages ?? false))
            }
        } header: {
            Text("Posts a day")
        } footer: {
            Text("0 is no limit. Work, breaks and bedtime still close both.")
        }
        .onAppear { (perDay, singlePages) = (limit.perDay, limit.singlePages ?? false) }
        .onChange(of: limit) { _, next in (perDay, singlePages) = (next.perDay, next.singlePages ?? false) }
    }
}

struct DevicesSettings: View {
    @ObservedObject var store: DataStore
    var body: some View {
        Section("Devices") {
            if let devices = store.devices {
                ForEach(devices.filter { $0.revokedAt == nil }) { device in
                    LabeledContent(device.deviceName, value: device.deviceId)
                }
                if devices.isEmpty { Text("Add devices in the panel: Settings → Devices.").foregroundStyle(.secondary) }
            } else {
                PlaceholderRows(count: 2)
            }
        }
    }
}

struct FocusSettings: View {
    @ObservedObject var focus: FocusController
    var body: some View {
        Section {
            LabeledContent("Shortcuts") {
                Label(focus.available ? "Found" : "Not set up", systemImage: focus.available ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(focus.available ? AnyShapeStyle(.green) : AnyShapeStyle(.secondary))
            }
            ForEach(Array(FocusController.steps.enumerated()), id: \.offset) { index, step in
                Text("\(index + 1). \(step)")
            }
            HStack {
                Button("Open Shortcuts") { NSWorkspace.shared.open(URL(fileURLWithPath: "/System/Applications/Shortcuts.app")) }
                Button("Check again") { focus.check() }
            }
        } header: {
            Text("Focus during work sessions")
        } footer: {
            Text("Focus stays on until the session ends, so other apps stay quiet.")
        }
    }
}

struct AboutSettings: View {
    @ObservedObject var model: AppModel
    @ObservedObject var helper: HelperSupervisor
    var body: some View {
        Section {
            LabeledContent("Collector", value: collector)
            LabeledContent("What Telemetry does") { Button("Show") { model.windows.showWelcome() } }
            LabeledContent("Logs") { Button("Copy logs") { model.copyLogsNow() } }
        }
    }

    private var collector: String {
        switch helper.state {
        case .notManaged: return model.reachable ? "Running" : "Not answering"
        case .running: return "Running"
        case .stopped(let reason, _): return "Stopped (\(reason))"
        }
    }
}
