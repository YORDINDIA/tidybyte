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
    @State private var selectedEraseURLs: [URL] = []
    @State private var showsEraseConfirmation = false
    @State private var maintenance = MaintenanceCommandConfirmation()

    private let service = SlaneToolService()

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Spacing.sectionGap) {
                header
                actions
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
        .confirmationDialog(
            String(localized: "Remove selected files from the filesystem?"),
            isPresented: $showsEraseConfirmation,
            titleVisibility: .visible
        ) {
            Button(String(localized: "Permanently Remove"), role: .destructive) {
                let urls = selectedEraseURLs
                selectedEraseURLs = []
                Task {
                    maintenanceMessage = await service.removePermanently(urls: urls)
                    await reload()
                }
            }
            Button(String(localized: "Cancel"), role: .cancel) { selectedEraseURLs = [] }
        } message: {
            Text(String(localized: "This bypasses the Trash and cannot be undone. APFS does not guarantee forensic erasure."))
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
        selectedEraseURLs = panel.urls
        showsEraseConfirmation = !selectedEraseURLs.isEmpty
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
