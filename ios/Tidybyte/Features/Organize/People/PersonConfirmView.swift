import SwiftUI

/// The confirm loop for one person. The rules live in `PersonConfirmSession`.
/// This model adds the faces confirmed across pages and the album request.
@MainActor
@Observable
final class PersonConfirmModel {
    private(set) var session: PersonConfirmSession
    /// Faces confirmed so far. The album is built from these.
    private(set) var confirmedFaces: [FaceItem] = []
    private(set) var isLoading = false
    private(set) var errorMessage: String?
    var name = ""
    /// The saved person's id when this group was opened before. The album key uses it, so Organize adds to the same album.
    private(set) var personId = UUID()
    private var hasStarted = false
    private let seed: [FaceItem]
    private let service: any PeopleServing

    init(seed: [FaceItem], service: any PeopleServing) {
        self.seed = seed
        session = PersonConfirmSession(seed: seed)
        self.service = service
    }

    /// Restores the saved person, then ranks the first page once. Later calls keep the state, so a view that reappears does not restart the loop.
    func loadIfNeeded() async {
        guard !hasStarted else { return }
        hasStarted = true
        await restoreSavedPerson()
        await loadPage()
    }

    func toggleWrong(_ key: String) {
        session.toggleWrong(key)
    }

    /// Commits the page, saves the person, and, while the loop goes on, ranks the next page.
    func next() async {
        guard session.status == .confirming, !isLoading else { return }
        let matches = session.page.filter { !session.markedWrong.contains($0.key) }
        session.commitPage()
        confirmedFaces.append(contentsOf: matches)
        await savePerson()
        if session.status == .confirming {
            await loadPage()
        }
    }

    /// The album proposal for the confirmed faces. nil when the name is empty or nothing is confirmed.
    func albumCandidate() -> OrganizeCandidate? {
        PersonAlbum.candidate(id: personId, name: name, confirmed: confirmedFaces)
    }

    /// True when the album can be created now: the gate has passed (or the loop stopped) and the name is set.
    var canCreateAlbum: Bool {
        session.canCreateAlbum && albumCandidate() != nil
    }

    /// Keeps the person, so a later run can use the same confirmed and rejected faces.
    func savePerson() async {
        let record = FaceStore.PersonRecord(
            id: personId,
            name: name.trimmingCharacters(in: .whitespacesAndNewlines),
            confirmedKeys: confirmedFaces.map(\.key),
            rejectedKeys: session.rejected.sorted())
        do {
            try await service.savePerson(record)
        } catch {
            AppLog.app.error("People could not save a person")
        }
    }

    /// Reopens the saved person for this seed group, with its confirmed and rejected faces.
    private func restoreSavedPerson() async {
        guard let saved = await service.savedPerson(overlapping: seed.map(\.key)) else { return }
        personId = saved.id
        name = saved.name
        let keys = Set(saved.confirmedKeys)
        confirmedFaces = await service.allFaces().filter { keys.contains($0.key) }
        session = PersonConfirmSession(seed: seed, saved: saved)
    }

    /// Ranks the next page. Before any page is committed, the seed faces are the reference.
    func loadPage() async {
        isLoading = true
        defer { isLoading = false }
        let references = session.committedPages == 0 ? session.pendingSeed : confirmedFaces
        do {
            session.showPage(from: try await service.rank(confirmed: references))
            errorMessage = nil
        } catch {
            errorMessage = L10n.string("Faces could not be ranked. Try again.")
        }
    }
}

/// Confirms the faces of one person, page by page, then opens the album review.
struct PersonConfirmView: View {
    @State private var model: PersonConfirmModel
    @State private var proposals: OrganizeProposalsViewModel?
    @State private var isShowingProposals = false
    private let service: any PeopleServing

    init(seed: [FaceItem], service: any PeopleServing) {
        _model = State(initialValue: PersonConfirmModel(seed: seed, service: service))
        self.service = service
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Spacing.lg) {
                TextField("Name", text: $model.name)
                    .textFieldStyle(.roundedBorder)
                    .submitLabel(.done)

                Text("Tap each face that is not this person. Faces you do not tap are added.")
                    .font(.subheadline)
                    .foregroundStyle(Color.footnoteText)

                if model.isLoading && model.session.page.isEmpty {
                    ProgressView()
                        .frame(maxWidth: .infinity, minHeight: 160)
                } else {
                    PersonFaceGrid(
                        faces: model.session.page,
                        markedWrong: model.session.markedWrong,
                        onToggle: { model.toggleWrong($0) },
                        crop: { await FaceCropStore.shared.crop(for: $0) })
                }

                statusLines
            }
            .padding(Spacing.lg)
        }
        .safeAreaInset(edge: .bottom) {
            if model.session.status != .notEnoughMatches {
                ActionBarView {
                    actionButton
                }
            }
        }
        .localizedNavigationTitle("Confirm Matches")
        .navigationBarTitleDisplayMode(.inline)
        .task { await model.loadIfNeeded() }
        .navigationDestination(isPresented: $isShowingProposals) {
            if let proposals {
                OrganizeProposalsView(viewModel: proposals)
            }
        }
    }

    @ViewBuilder
    private var statusLines: some View {
        VStack(alignment: .leading, spacing: Spacing.sm) {
            if let message = model.errorMessage {
                Text(verbatim: message)
                Button("Retry") {
                    Task { await model.loadPage() }
                }
                .frame(minHeight: 44)
            }
            switch model.session.status {
            case .confirming:
                if !model.session.page.isEmpty {
                    Text(verbatim: L10n.format("%lld of %lld faces will be added",
                                               model.session.matchesOnPage, model.session.page.count))
                }
            case .notEnoughMatches:
                Text("Not enough clear matches for this person.")
            case .noMoreMatches:
                Text("No more likely matches")
            }
            Text(verbatim: Self.confirmedCount(model.confirmedFaces.count))
        }
        .font(.subheadline)
        .foregroundStyle(Color.footnoteText)
    }

    @ViewBuilder
    private var actionButton: some View {
        switch model.session.status {
        case .confirming:
            let disabled = model.session.page.isEmpty || model.isLoading
            VStack(spacing: Spacing.sm) {
                Button {
                    Task { await model.next() }
                } label: {
                    PrimaryActionLabel(title: "Next", fill: disabled ? Color.neutralFill : nil)
                }
                .disabled(disabled)
                if model.canCreateAlbum {
                    Button("Create Album") {
                        createAlbum()
                    }
                    .frame(minHeight: 44)
                }
            }
        case .noMoreMatches:
            let canCreate = model.canCreateAlbum
            Button {
                createAlbum()
            } label: {
                PrimaryActionLabel(title: "Create Album", fill: canCreate ? nil : Color.neutralFill)
            }
            .disabled(!canCreate)
        case .notEnoughMatches:
            EmptyView()
        }
    }

    private func createAlbum() {
        guard let candidate = model.albumCandidate() else { return }
        Task { await model.savePerson() }
        proposals = OrganizeProposalsViewModel(
            candidates: [candidate],
            service: OrganizeServiceFactory.shared,
            fetchSummaries: { ids in PhotoLibraryService.shared.fetchSummaries(for: ids) })
        isShowingProposals = true
    }

    private static func confirmedCount(_ count: Int) -> String {
        count == 1 ? L10n.string("1 face confirmed") : L10n.format("%lld faces confirmed", count)
    }
}
