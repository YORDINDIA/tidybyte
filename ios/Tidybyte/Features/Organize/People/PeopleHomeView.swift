import Photos
import SwiftUI

/// Owns the People home: the scan, the seed groups and the face counts.
@MainActor
@Observable
final class PeopleHomeModel {
    enum ScanState: Equatable {
        case idle
        case scanning(Double)
        case stopped(PeopleScanner.Summary)
        case finished(PeopleScanner.Summary)
        case failed
    }

    private(set) var status = PeopleStatus(photosScanned: 0, faces: 0)
    private(set) var groups: [PeopleSeedGroup] = []
    private(set) var suggestions: [PeopleSuggestion] = []
    private(set) var scanState: ScanState = .idle
    /// Limited access: People needs full access, so the screen shows the recovery card instead.
    private(set) var isLimited = false
    private let service: any PeopleServing
    private var scanTask: Task<Void, Never>?
    private var isCancelling = false

    init(service: any PeopleServing) {
        self.service = service
    }

    var isScanning: Bool { scanTask != nil }

    func load() async {
        isLimited = PHPhotoLibrary.authorizationStatus(for: .readWrite) == .limited
        status = await service.status()
        groups = (try? await service.seedGroups()) ?? []
        suggestions = (try? await service.suggestions()) ?? []
    }

    /// Scans in its own task, so the screen stays usable. The scan keeps what it
    /// finds, even when it stops early.
    func startScan() {
        guard scanTask == nil else { return }
        isCancelling = false
        scanState = .scanning(0)
        let service = service
        scanTask = Task { [weak self] in
            do {
                let summary = try await service.scan { progress in
                    Task { @MainActor in self?.report(progress) }
                }
                await self?.finish(summary.wasCancelled ? .stopped(summary) : .finished(summary))
            } catch {
                await self?.finish(.failed)
            }
        }
    }

    func cancelScan() {
        isCancelling = true
        scanTask?.cancel()
    }

    /// Progress that arrives after Stop is dropped, so the screen does not show a scan that has ended.
    private func report(_ progress: Double) {
        guard isScanning, !isCancelling, case .scanning = scanState else { return }
        scanState = .scanning(progress)
    }

    private func finish(_ state: ScanState) async {
        scanTask = nil
        isCancelling = false
        scanState = state
        await load()
    }
}

/// The People home. Scan, the groups the scan found, and a way to pick any face.
struct PeopleHomeView: View {
    @State private var model: PeopleHomeModel
    @State private var selectedGroup: PeopleSeedGroup?
    @State private var selectedSuggestion: PeopleSuggestion?
    private let service: any PeopleServing

    init(service: any PeopleServing) {
        self.service = service
        _model = State(initialValue: PeopleHomeModel(service: service))
    }

    var body: some View {
        Group {
            if model.isLimited {
                PhotoRecoveryCard(presentation: .limitedAlbumsNeedFullAccess) { action in
                    PhotoRecoveryPresentation.Action.perform(action)
                }
                .padding(Spacing.lg)
                .frame(maxHeight: .infinity, alignment: .top)
            } else {
                peopleList
            }
        }
        .localizedNavigationTitle("People (Beta)")
        .navigationBarTitleDisplayMode(.inline)
        .task { await model.load() }
        .navigationDestination(item: $selectedGroup) { group in
            PersonConfirmView(seed: group.faces, service: service)
        }
        .navigationDestination(item: $selectedSuggestion) { suggestion in
            PersonConfirmView(seed: suggestion.confirmed, service: service)
        }
    }

    private var peopleList: some View {
        List {
            Section {
                scanRows
            }
            if !model.groups.isEmpty {
                Section("People you photograph often") {
                    groupGrid
                }
            }
            if !model.suggestions.isEmpty {
                Section {
                    ForEach(model.suggestions) { suggestion in
                        Button {
                            selectedSuggestion = suggestion
                        } label: {
                            Text(verbatim: L10n.format("%lld possible new photos of %@",
                                                       suggestion.newPhotoCount, suggestion.person.name))
                        }
                    }
                }
            }
            Section {
                NavigationLink {
                    FacePickerView(service: service)
                } label: {
                    Text("Choose a Face")
                }
                .disabled(model.status.faces == 0)
            } footer: {
                Text("Pick any face. You confirm which photos belong to that person.")
            }
        }
        .listStyle(.insetGrouped)
    }

    @ViewBuilder
    private var scanRows: some View {
        if case .scanning(let progress) = model.scanState {
            VStack(alignment: .leading, spacing: Spacing.sm) {
                Text("Finding faces in your photos")
                ProgressView(value: progress)
                Button("Stop", role: .cancel) {
                    model.cancelScan()
                }
            }
            .padding(.vertical, Spacing.xs)
        } else {
            VStack(alignment: .leading, spacing: Spacing.sm) {
                Text(verbatim: photosLine)
                Text(verbatim: facesLine)
                    .foregroundStyle(Color.footnoteText)
                if let note = resultNote {
                    Text(verbatim: note)
                        .font(.footnote)
                        .foregroundStyle(Color.footnoteText)
                }
                Button(model.status.photosScanned == 0 ? "Scan Photos for Faces" : "Scan New Photos") {
                    model.startScan()
                }
            }
            .padding(.vertical, Spacing.xs)
        }
    }

    private var photosLine: String {
        model.status.photosScanned == 0
            ? L10n.string("No photos scanned yet.")
            : L10n.format("%lld photos scanned", model.status.photosScanned)
    }

    private var facesLine: String {
        L10n.format("%lld faces found", model.status.faces)
    }

    /// One line about the last scan. nil when there is nothing to say.
    private var resultNote: String? {
        switch model.scanState {
        case .stopped:
            return L10n.string("Scan stopped. The photos already scanned are kept.")
        case .failed:
            return L10n.string("The scan could not finish. Try again.")
        case .finished(let summary) where summary.unavailable > 0:
            return L10n.format("Photos only in iCloud were not scanned: %lld", summary.unavailable)
        default:
            return nil
        }
    }

    private var groupGrid: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 96), spacing: Spacing.md)], spacing: Spacing.lg) {
            ForEach(model.groups) { group in
                Button {
                    selectedGroup = group
                } label: {
                    VStack(spacing: Spacing.xs) {
                        FaceCropView(face: group.cover, crop: { await FaceCropStore.shared.crop(for: $0) })
                            .frame(width: 84)
                        Text(verbatim: L10n.format("%lld faces", group.faces.count))
                            .font(.footnote)
                            .foregroundStyle(Color.footnoteText)
                    }
                }
                .buttonStyle(.plain)
                .accessibilityLabel(L10n.format("Person with %lld faces", group.faces.count))
            }
        }
        .padding(.vertical, Spacing.sm)
    }
}

/// Every indexed face, newest photo first. Tapping one starts the confirm loop from it.
struct FacePickerView: View {
    let service: any PeopleServing
    @State private var faces: [FaceItem] = []

    private let columns = [GridItem(.adaptive(minimum: 88), spacing: Spacing.md)]

    var body: some View {
        ScrollView {
            LazyVGrid(columns: columns, spacing: Spacing.lg) {
                ForEach(faces) { face in
                    NavigationLink {
                        PersonConfirmView(seed: [face], service: service)
                    } label: {
                        FaceCropView(face: face, crop: { await FaceCropStore.shared.crop(for: $0) })
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(L10n.string("Face"))
                }
            }
            .padding(Spacing.lg)
        }
        .localizedNavigationTitle("Choose a Face")
        .navigationBarTitleDisplayMode(.inline)
        .task { faces = await service.allFaces() }
    }
}
