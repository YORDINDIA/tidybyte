import AppKit
import MacOSCleanerCore
import SwiftUI

struct MaintenanceCommandConfirmation {
    private(set) var pending: MaintenanceCommand?
    var isPresented = false

    mutating func request(_ command: MaintenanceCommand) {
        pending = command
        isPresented = true
    }

    mutating func cancel() {
        pending = nil
        isPresented = false
    }

    mutating func confirm(_ command: MaintenanceCommand, run: (MaintenanceCommand) -> Void) {
        guard pending == command else { return }
        cancel()
        run(command)
    }
}

struct SlaneToolView: View {
    @Bindable var model: AppViewModel
    let tool: SlaneTool

    @State private var report: SlaneToolReport?
    @State private var isLoading = false
    @State private var maintenanceMessage: String?
    @State private var shredderSelection: ShredderSelection?
    @State private var shredderOutcomes: [ShredderOutcome] = []
    @State private var isPreparingRemoval = false
    @State private var isRemoving = false
    @State private var maintenance = MaintenanceCommandConfirmation()

    private let service = SlaneToolService()

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Spacing.sectionGap) {
                header
                actions
                if tool == .shredder {
                    shredderStatus
                }
                if tool == .cloudCleanup {
                    CloudProviderConnectionsView()
                }
                if isLoading {
                    ProgressView()
                        .frame(maxWidth: .infinity, alignment: .leading)
                } else if let report {
                    Text(report.summary)
                        .foregroundStyle(.secondary)
                    if report.items.isEmpty {
                        ContentUnavailableView(
                            String(localized: "Nothing found"),
                            systemImage: tool.icon,
                            description: Text(String(localized: "Tidybyte did not find anything in this area."))
                        )
                    } else {
                        LazyVStack(alignment: .leading, spacing: Spacing.elementTight) {
                            ForEach(report.items) { item in
                                itemRow(item)
                            }
                        }
                    }
                }
            }
            .padding(Spacing.screenEdge)
        }
        .task(id: tool) { await reload() }
        .sheet(item: $shredderSelection) { selection in
            ShredderConfirmationSheet(selection: selection) {
                confirmRemoval(selection)
            }
        }
        .confirmationDialog(
            String(localized: "Run maintenance command?"),
            isPresented: $maintenance.isPresented,
            titleVisibility: .visible
        ) {
            if let command = maintenance.pending {
                Button(command.title) {
                    maintenance.confirm(command) { confirmed in
                        Task {
                            let result = await service.run(confirmed)
                            maintenanceMessage = result.message
                            await reload()
                        }
                    }
                }
            }
            Button(String(localized: "Cancel"), role: .cancel) {
                maintenance.cancel()
            }
        } message: {
            Text(String(localized: "This runs a macOS maintenance command and may take several minutes."))
        }
    }

    private var header: some View {
        HStack(alignment: .firstTextBaseline) {
            Label(tool.title, systemImage: tool.icon)
                .font(.title2.weight(.semibold))
            Spacer()
            Button {
                Task { await reload() }
            } label: {
                Label(String(localized: "Refresh"), systemImage: "arrow.clockwise")
            }
            .disabled(isLoading)
        }
    }

    @ViewBuilder
    private var actions: some View {
        HStack(spacing: Spacing.elementTight) {
            if let mode = tool.scanMode {
                Button {
                    model.runScan(mode: mode)
                } label: {
                    Label(String(localized: "Scan in Review"), systemImage: "magnifyingglass")
                }
                .buttonStyle(.borderedProminent)
                .disabled(model.isScanning || model.isExecuting)
            }
            if tool == .shredder {
                Button {
                    chooseFilesToErase()
                } label: {
                    Label(String(localized: "Choose Files"), systemImage: "folder")
                }
                .buttonStyle(.borderedProminent)
                .disabled(isPreparingRemoval || isRemoving || shredderSelection != nil)
            }
            if let maintenanceMessage {
                Text(maintenanceMessage)
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }
        }
    }

    private func itemRow(_ item: SlaneToolItem) -> some View {
        HStack(alignment: .top, spacing: Spacing.elementNormal) {
            Image(systemName: stateIcon(item.state))
                .foregroundStyle(stateColor(item.state))
                .frame(width: 20)
            VStack(alignment: .leading, spacing: 3) {
                Text(item.title)
                    .font(.headline)
                Text(item.detail)
                    .font(.callout)
                    .foregroundStyle(.secondary)
                if let url = item.url {
                    Text(url.path)
                        .font(.caption.monospaced())
                        .foregroundStyle(.secondary)
                        .textSelection(.enabled)
                }
            }
            Spacer(minLength: Spacing.elementNormal)
            VStack(alignment: .trailing, spacing: 4) {
                if let value = item.value {
                    Text(value)
                        .font(.callout.monospacedDigit())
                }
                if tool == .maintenance, let command = MaintenanceCommand(rawValue: item.id) {
                    Button(String(localized: "Run")) {
                        maintenance.request(command)
                    }
                    .buttonStyle(.bordered)
                } else if let url = item.url {
                    Button(String(localized: "Open")) {
                        NSWorkspace.shared.open(url)
                    }
                    .buttonStyle(.bordered)
                }
            }
        }
        .padding(Spacing.elementNormal)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: Radius.card))
        .overlay {
            RoundedRectangle(cornerRadius: Radius.card)
                .strokeBorder(SemanticScale.subtleBorder, lineWidth: 1)
        }
    }

    private func reload() async {
        isLoading = true
        report = await service.report(for: tool)
        isLoading = false
    }

    private func chooseFilesToErase() {
        let panel = NSOpenPanel()
        panel.allowsMultipleSelection = true
        panel.canChooseFiles = true
        panel.canChooseDirectories = true
        panel.prompt = String(localized: "Choose")
        guard panel.runModal() == .OK else { return }
        let urls = panel.urls
        guard !urls.isEmpty else { return }
        isPreparingRemoval = true
        Task {
            shredderSelection = await service.preparePermanentRemoval(urls: urls)
            isPreparingRemoval = false
        }
    }

    private func confirmRemoval(_ selection: ShredderSelection) {
        guard !isRemoving, shredderSelection?.id == selection.id else { return }
        shredderSelection = nil
        isRemoving = true
        shredderOutcomes = []
        Task {
            shredderOutcomes = await service.removePermanently(selection: selection)
            isRemoving = false
        }
    }

    @ViewBuilder
    private var shredderStatus: some View {
        if isPreparingRemoval || isRemoving {
            ProgressView()
                .frame(maxWidth: .infinity, alignment: .leading)
        } else if !shredderOutcomes.isEmpty {
            let removed = shredderOutcomes.filter { $0.status == .removed }.count
            let failed = shredderOutcomes.filter {
                $0.status == .failed || $0.status == .folderRemovalIncomplete
            }.count
            VStack(alignment: .leading, spacing: Spacing.elementTight) {
                Text(L10n.format(
                    "%lld successful · %lld failed · %lld unprocessed",
                    Int64(removed), Int64(failed), Int64(shredderOutcomes.count - removed - failed)))
                    .font(.headline)
                ForEach(shredderOutcomes) { outcome in
                    VStack(alignment: .leading, spacing: 3) {
                        Text(outcome.status.shredderLabel)
                            .font(.callout.weight(.medium))
                        shredderPath(outcome.url)
                    }
                }
            }
        }
    }

    private func stateIcon(_ state: SlaneToolItemState) -> String {
        switch state {
        case .safe: "checkmark.circle.fill"
        case .review: "exclamationmark.circle"
        case .enabled: "checkmark.shield.fill"
        case .unavailable: "questionmark.circle"
        case .information: "info.circle"
        }
    }

    private func stateColor(_ state: SlaneToolItemState) -> Color {
        switch state {
        case .safe, .enabled: SemanticScale.success
        case .review: SemanticScale.warning
        case .unavailable: SemanticScale.error
        case .information: .secondary
        }
    }
}

private struct ShredderConfirmationSheet: View {
    @Environment(\.dismiss) private var dismiss
    let selection: ShredderSelection
    let confirm: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: Spacing.elementNormal) {
            Text(ShredderSelection.confirmationTitle)
                .font(.title2.weight(.semibold))
            Text(String(localized: "This bypasses the Trash and cannot be undone. APFS does not guarantee forensic erasure."))
            if selection.targets.contains(where: { $0.isDirectory == true }) {
                Text(String(localized: "All contents of selected folders will also be removed."))
            }
            Text(L10n.format("%lld items", Int64(selection.targets.count)))
                .font(.headline)
            ScrollView {
                LazyVStack(alignment: .leading, spacing: Spacing.elementTight) {
                    ForEach(selection.targets) { target in
                        VStack(alignment: .leading, spacing: 3) {
                            if let isDirectory = target.isDirectory {
                                Text(isDirectory ? L10n.string("Folder") : L10n.string("File"))
                                    .font(.callout.weight(.medium))
                            }
                            shredderPath(target.url)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            HStack {
                Spacer()
                Button(String(localized: "Cancel")) { dismiss() }
                    .keyboardShortcut(.cancelAction)
                Button(String(localized: "Permanently Remove"), role: .destructive, action: confirm)
            }
        }
        .padding(Spacing.screenEdge)
        .frame(minWidth: 540, idealWidth: 660, minHeight: 360, idealHeight: 480)
    }
}

private func shredderPath(_ url: URL) -> some View {
    let text = url.isFileURL ? url.path : url.absoluteString
    // Make control characters visible rather than letting them change the path's visual order.
    let escaped = text.unicodeScalars.map { scalar in
        CharacterSet.controlCharacters.contains(scalar) ? "\\u{\(String(scalar.value, radix: 16))}" : String(scalar)
    }.joined()
    return Text(verbatim: escaped)
        .font(.caption.monospaced())
        .foregroundStyle(.secondary)
        .fixedSize(horizontal: false, vertical: true)
        .textSelection(.enabled)
}

private extension ShredderOutcome.Status {
    var shredderLabel: String {
        self == .changed ? L10n.string("The selection changed. Review it again before continuing.") : localizedLabel
    }
}
