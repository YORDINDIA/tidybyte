import SwiftUI

/// Create Albums from Smart Categories: pick categories, then review the
/// albums they propose. The album rules live in the proposals flow.
struct SmartCategoryAlbumSheet: View {
    let photos: [CategorizedPhoto]
    let isPartial: Bool
    let scannedCount: Int
    let libraryTotal: Int
    let service: any OrganizeServicing

    @Environment(\.dismiss) private var dismiss
    @State private var selected: Set<PhotoCategory>
    @State private var proposalsModel: OrganizeProposalsViewModel?
    @State private var isShowingProposals = false
    @State private var isPreparing = false
    private let counts: [PhotoCategory: Int]

    init(photos: [CategorizedPhoto],
         isPartial: Bool,
         scannedCount: Int,
         libraryTotal: Int,
         service: any OrganizeServicing) {
        self.photos = photos
        self.isPartial = isPartial
        self.scannedCount = scannedCount
        self.libraryTotal = libraryTotal
        self.service = service
        let counts = Self.counts(of: photos)
        self.counts = counts
        _selected = State(initialValue: Self.defaultSelection(for: Self.nonEmpty(counts)))
    }

    /// Checked when the scan has photos in them. The rest start unchecked.
    static let defaultCategories: Set<PhotoCategory> = [.documents, .food, .pets, .nature, .savedFromApps]

    static func counts(of photos: [CategorizedPhoto]) -> [PhotoCategory: Int] {
        var counts: [PhotoCategory: Int] = [:]
        for photo in photos {
            for category in photo.categories {
                counts[category, default: 0] += 1
            }
        }
        return counts
    }

    /// The non-empty categories, in `PhotoCategory` order.
    static func nonEmpty(_ counts: [PhotoCategory: Int]) -> [PhotoCategory] {
        PhotoCategory.allCases.filter { (counts[$0] ?? 0) > 0 }
    }

    static func defaultSelection(for categories: [PhotoCategory]) -> Set<PhotoCategory> {
        Set(categories).intersection(defaultCategories)
    }

    /// The footnote for a partial scan. Nil when the scan is complete.
    static func partialNote(isPartial: Bool, scanned: Int, total: Int) -> String? {
        guard isPartial else { return nil }
        return L10n.format("Covers %lld of %lld photos scanned.", scanned, total)
    }

    nonisolated static func candidates(photos: [CategorizedPhoto], selected: Set<PhotoCategory>) -> [OrganizeCandidate] {
        CategoryCandidates.make(photos: photos, selected: selected)
    }

    /// The review inputs for the selected categories: candidates, and the
    /// summaries of the photos they name. Built off the main thread.
    nonisolated static func proposalInputs(photos: [CategorizedPhoto], selected: Set<PhotoCategory>)
        -> (candidates: [OrganizeCandidate], summaries: [String: AssetSummary]) {
        let summaries = Dictionary(photos.map { ($0.id, $0.asset) }, uniquingKeysWith: { first, _ in first })
        return (candidates(photos: photos, selected: selected), summaries)
    }

    private var categories: [PhotoCategory] {
        Self.nonEmpty(counts)
    }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(categories, id: \.self) { category in
                        categoryRow(category)
                    }
                } footer: {
                    footer
                }
            }
            .listStyle(.insetGrouped)
            .localizedNavigationTitle("Create Albums")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Cancel") {
                        dismiss()
                    }
                }
            }
            .safeAreaInset(edge: .bottom) {
                ActionBarView {
                    Button {
                        openProposals()
                    } label: {
                        PrimaryActionLabel(
                            title: "Next",
                            fill: selected.isEmpty || isPreparing ? Color.neutralFill : nil
                        )
                    }
                    .disabled(selected.isEmpty || isPreparing)
                }
            }
            .navigationDestination(isPresented: $isShowingProposals) {
                if let proposalsModel {
                    OrganizeProposalsView(viewModel: proposalsModel)
                }
            }
        }
    }

    private func categoryRow(_ category: PhotoCategory) -> some View {
        let isOn = selected.contains(category)
        return Button {
            if isOn {
                selected.remove(category)
            } else {
                selected.insert(category)
            }
        } label: {
            HStack(spacing: Spacing.md) {
                Image(systemName: isOn ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundStyle(isOn ? Color.actionFill : Color.secondary)
                    .accessibilityHidden(true)
                Text(category.title)
                    .foregroundStyle(.primary)
                Spacer()
                Text(verbatim: "\(counts[category] ?? 0)")
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
            }
        }
        .accessibilityAddTraits(.isToggle)
        .accessibilityValue(isOn ? L10n.string("Selected") : L10n.string("Not selected"))
    }

    private var footer: some View {
        VStack(alignment: .leading, spacing: Spacing.xs) {
            if categories.contains(.memes) || categories.contains(.selfies) {
                Text("Apple Photos already has Screenshots and Selfies albums.")
            }
            if let note = Self.partialNote(isPartial: isPartial, scanned: scannedCount, total: libraryTotal) {
                Text(verbatim: note)
            }
        }
        .font(.footnote)
        .foregroundStyle(.secondary)
    }

    /// Builds the proposals off the main thread, so a large scan does not
    /// freeze the sheet. The review stays on a copy of the same photos.
    private func openProposals() {
        let inputPhotos = photos
        let chosen = selected
        isPreparing = true
        Task {
            let inputs = await Task.detached {
                Self.proposalInputs(photos: inputPhotos, selected: chosen)
            }.value
            let summaries = inputs.summaries
            proposalsModel = OrganizeProposalsViewModel(
                candidates: inputs.candidates,
                service: service,
                fetchSummaries: { ids in
                    Dictionary(ids.compactMap { id in summaries[id].map { (id, $0) } }, uniquingKeysWith: { first, _ in first })
                }
            )
            isPreparing = false
            isShowingProposals = true
        }
    }
}
