import MacOSCleanerCore
import SwiftUI

struct CommandPaletteView: View {
    @Bindable var model: AppViewModel
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openSettings) private var openSettings
    @State private var query = ""
    @FocusState private var isFocused: Bool

    static func commands(language: AppLanguage?) -> [PaletteCommand] {
        var values = [
            PaletteCommand(
                id: "scan",
                title: String(localized: "Scan Now"),
                subtitle: String(localized: "Find cleanup opportunities"),
                icon: "magnifyingglass",
                action: .scan
            ),
            PaletteCommand(
                id: "settings",
                title: String(localized: "Open Settings"),
                subtitle: String(localized: "Change Tidybyte preferences"),
                icon: "gearshape",
                action: .settings
            ),
            PaletteCommand(
                id: "undo",
                title: String(localized: "Undo Last Cleanup"),
                subtitle: String(localized: "Restore the latest completed cleanup"),
                icon: "arrow.uturn.backward",
                action: .undo
            )
        ]
        if DistributionChannel.supportsAdvanced {
            values.insert(
                PaletteCommand(
                    id: "ask",
                    title: String(localized: "Ask Tidybyte"),
                    subtitle: String(localized: "Describe a cleanup plan"),
                    icon: "text.bubble",
                    action: .planner
                ),
                at: 2
            )
        }
        values.append(contentsOf: AppDestination.available.map { destination in
            PaletteCommand(
                id: destination.id,
                title: destination.title(language: language),
                subtitle: String(localized: "Open this Tidybyte area"),
                icon: destination.icon,
                action: .destination(destination)
            )
        })
        return values
    }

    private var filteredCommands: [PaletteCommand] {
        let commands = Self.commands(language: model.languageStore.activeOverride)
        let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return commands }
        return commands.filter {
            $0.title.localizedCaseInsensitiveContains(text)
                || $0.subtitle.localizedCaseInsensitiveContains(text)
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            TextField(String(localized: "Search commands"), text: $query)
                .textFieldStyle(.plain)
                .font(.title3)
                .focused($isFocused)
                .padding(Spacing.elementNormal)
            Divider()
            if filteredCommands.isEmpty {
                ContentUnavailableView.search(text: query)
                    .frame(height: 180)
            } else {
                List(filteredCommands) { command in
                    Button {
                        perform(command.action)
                    } label: {
                        HStack(spacing: Spacing.elementNormal) {
                            Image(systemName: command.icon)
                                .frame(width: 24)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(command.title)
                                Text(command.subtitle)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
                .listStyle(.inset)
            }
        }
        .frame(width: 560, height: 480)
        .onAppear { isFocused = true }
        .onKeyPress(.escape) {
            dismiss()
            return .handled
        }
    }

    private func perform(_ action: PaletteCommand.Action) {
        dismiss()
        switch action {
        case .scan:
            model.scanAll()
        case .settings:
            openSettings()
        case .planner:
            Task { @MainActor in
                await Task.yield()
                model.showsPlanner = true
            }
        case .undo:
            Task { @MainActor in await AppDelegate.shared?.undoLastAction() }
        case .destination(let destination):
            model.destination = destination
        }
    }
}

struct PaletteCommand: Identifiable {
    enum Action {
        case scan
        case settings
        case planner
        case undo
        case destination(AppDestination)
    }

    let id: String
    let title: String
    let subtitle: String
    let icon: String
    let action: Action
}
