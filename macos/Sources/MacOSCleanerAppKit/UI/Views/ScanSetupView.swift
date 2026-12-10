import MacOSCleanerCore
import SwiftUI
import UniformTypeIdentifiers

/// The sheet owns these edits until Start Scan commits them.
struct ScanSetupDraft: Equatable {
    var mode: ScanMode
    var folders: [URL]
    var posture: CleanupPosture
    var includeAI: Bool

    @MainActor init(model: AppViewModel) {
        mode = model.selectedMode
        folders = model.selectedFolders
        posture = model.cleanupPosture
        includeAI = model.includeAI
    }

    @MainActor func commit(to model: AppViewModel) {
        model.selectedMode = mode
        model.selectedFolders = folders
        model.cleanupPosture = posture
        model.includeAI = includeAI
        model.saveSettings()
    }
}

struct ScanSetupView: View {
    @Bindable var model: AppViewModel
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openSettings) private var openSettings
    @State private var draft: ScanSetupDraft
    @State private var showsFolderPicker = false
    @State private var folderError: String?
    @State private var isDropTargeted = false

    init(model: AppViewModel) {
        self.model = model
        _draft = State(initialValue: ScanSetupDraft(model: model))
    }

    var body: some View {
        let override = model.languageStore.activeOverride
        VStack(spacing: 0) {
            Form {
                Section {
                    Picker(L10n.string("Scan", language: override), selection: $draft.mode) {
                        ForEach(ScanMode.allCases, id: \.self) { mode in
                            Text(mode.displayName).tag(mode)
                        }
                    }
                    if draft.mode == .selectedFolders {
                        folders(override: override)
                    }
                } header: {
                    Text(L10n.string("Choose what to scan", language: override))
                } footer: {
                    Text(L10n.string(
                        "Scanning does not change your files. Review proposed actions before applying them.",
                        language: override
                    ))
                }
                Section(L10n.string("Options", language: override)) {
                    Picker(L10n.string("Cleanup posture", language: override), selection: $draft.posture) {
                        Text(L10n.string("Conservative", language: override)).tag(CleanupPosture.conservative)
                        Text(L10n.string("Balanced", language: override)).tag(CleanupPosture.balanced)
                        Text(L10n.string("Aggressive", language: override)).tag(CleanupPosture.aggressive)
                    }
                    Toggle(L10n.string("Use configured AI provider", language: override), isOn: $draft.includeAI)
                        .disabled(model.providerSettings.privacyMode == .localOnly)
                    Text(
                        draft.includeAI
                            ? L10n.string(
                                "The AI & Privacy settings control which data is sent to your provider.",
                                language: override)
                            : L10n.string(
                                "This scan uses local rules. File data is not sent to an AI provider.",
                                language: override)
                    )
                    .font(.caption).foregroundStyle(.secondary)
                    Button(L10n.string("AI & Privacy Settings…", language: override)) {
                        model.settingsSection = .privacy
                        openSettings()
                    }
                }
            }
            .formStyle(.grouped)
            .dropDestination(for: URL.self) { urls, _ in
                handleDroppedFolders(urls, override: override)
            } isTargeted: { targeted in
                isDropTargeted = targeted
            }
            if let folderError {
                Label(folderError, systemImage: "exclamationmark.triangle")
                    .foregroundStyle(SemanticScale.error)
                    .padding(Spacing.cardPadding)
            }
            Divider()
            HStack {
                Button(L10n.string("Cancel", language: override)) { dismiss() }
                    .keyboardShortcut(.cancelAction)
                Spacer()
                Button(L10n.string("Start Scan", language: override)) {
                    commitAndScan()
                }
                .buttonStyle(.borderedProminent)
                .keyboardShortcut(.defaultAction)
                .disabled(!canScan)
            }
            .padding(Spacing.cardPadding)
        }
        .frame(minWidth: 520, minHeight: 460)
        .presentationSizing(.form)
        .fileImporter(
            isPresented: $showsFolderPicker,
            allowedContentTypes: [.folder],
            allowsMultipleSelection: true
        ) { result in
            switch result {
            case .success(let urls):
                addDraftFolders(urls)
                folderError = nil
            case .failure(let error):
                folderError = error.localizedDescription
            }
        }
    }

    private func folders(override: AppLanguage?) -> some View {
        VStack(alignment: .leading, spacing: Spacing.elementNormal) {
            ForEach(draft.folders, id: \.path) { url in
                folderRow(for: url, override: override)
            }
            dropTargetArea(override: override)
            folderButtons(override: override)
        }
    }

    private func folderRow(for url: URL, override: AppLanguage?) -> some View {
        HStack {
            Label(url.lastPathComponent, systemImage: "folder")
                .help(url.path)
            Spacer()
            Text(url.deletingLastPathComponent().path)
                .font(.caption)
                .foregroundStyle(.secondary)
                .lineLimit(1)
                .truncationMode(.middle)
            Button {
                let normalized = url.standardizedFileURL
                draft.folders.removeAll { $0.standardizedFileURL == normalized }
            } label: {
                Image(systemName: "minus.circle")
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(L10n.format("Remove %@", language: override, url.lastPathComponent))
        }
    }

    private func dropTargetArea(override: AppLanguage?) -> some View {
        VStack(spacing: Spacing.elementTight) {
            Label(
                L10n.string("Drop folders here to add them", language: override),
                systemImage: "folder.badge.plus"
            )
            .font(.caption)
            .foregroundStyle(isDropTargeted ? Primary.primary : .secondary)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, Spacing.elementNormal)
        .background(
            isDropTargeted ? Primary.selection : Color.primary.opacity(0.03),
            in: RoundedRectangle(cornerRadius: Radius.cardCompact, style: .continuous)
        )
        .overlay(
            RoundedRectangle(cornerRadius: Radius.cardCompact, style: .continuous)
                .strokeBorder(
                    isDropTargeted ? Color.accentColor : SemanticScale.subtleBorder,
                    style: StrokeStyle(lineWidth: isDropTargeted ? 2 : 1, dash: [5, 4])
                )
        )
    }

    private func folderButtons(override: AppLanguage?) -> some View {
        HStack {
            Button(L10n.string("Choose Folders…", language: override)) { showsFolderPicker = true }
            Button(L10n.string("Add Downloads", language: override)) {
                if let downloads = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first {
                    addDraftFolders([downloads])
                    folderError = nil
                } else {
                    folderError = L10n.string("Could not resolve Downloads folder.", language: override)
                }
            }
            if !draft.folders.isEmpty {
                Spacer()
                Button(L10n.string("Clear", language: override)) { draft.folders.removeAll() }
                    .foregroundStyle(.secondary)
            }
        }
    }

    private var canScan: Bool {
        !model.isScanning && !model.isExecuting && !model.isPlanning
            && (draft.mode != .selectedFolders || !draft.folders.isEmpty)
    }

    private func addDraftFolders(_ urls: [URL]) {
        for url in urls {
            let normalized = url.standardizedFileURL
            guard FileManager.default.fileExists(atPath: normalized.path),
                  !draft.folders.contains(where: { $0.standardizedFileURL == normalized }) else { continue }
            draft.folders.append(normalized)
        }
    }

    private func handleDroppedFolders(_ urls: [URL], override: AppLanguage?) -> Bool {
        let validFolders = urls.filter { AppViewModel.isLocalFolder($0) }
        guard !validFolders.isEmpty else {
            folderError = L10n.string("Only local folders can be added to a scan.", language: override)
            return false
        }
        addDraftFolders(validFolders)
        draft.mode = .selectedFolders
        folderError = nil
        return true
    }

    private func commitAndScan() {
        draft.commit(to: model)
        model.destination = .overview
        model.runScan()
        dismiss()
    }
}
