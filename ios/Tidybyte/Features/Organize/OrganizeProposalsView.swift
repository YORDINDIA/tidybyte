import SwiftUI

/// The review list: one section per kind, with a selection and an editable
/// title per row. The body switches on the view model's phase, so the
/// progress and result screens replace the list in place.
struct OrganizeProposalsView: View {
    @Bindable var viewModel: OrganizeProposalsViewModel

    @State private var detailId: String?
    @State private var pickerId: String?
    @State private var isConfirming = false

    var body: some View {
        content
            .localizedNavigationTitle(navigationTitleKey)
            .navigationBarTitleDisplayMode(.inline)
            .task { await viewModel.loadIfNeeded() }
            .navigationDestination(item: $detailId) { id in
                OrganizeProposalDetailView(viewModel: viewModel, proposalId: id)
            }
            .sheet(isPresented: $isConfirming) {
                OrganizeConfirmSheet(viewModel: viewModel) {
                    isConfirming = false
                    Task { await viewModel.write() }
                }
                .presentationDetents([.medium, .large])
            }
            .sheet(isPresented: Binding(get: { pickerId != nil }, set: { if !$0 { pickerId = nil } })) {
                if let pickerId {
                    OrganizeTargetSheet(viewModel: viewModel, proposalId: pickerId)
                }
            }
            .alert(L10n.string("Undo This Run"), isPresented: $viewModel.isConfirmingUndo) {
                Button("Cancel", role: .cancel) {}
                Button("Undo This Run", role: .destructive) {
                    Task { await viewModel.undo() }
                }
            } message: {
                Text(verbatim: viewModel.undoAlertMessage)
            }
    }

    /// Localization keys. `localizedNavigationTitle` resolves them per language.
    private var navigationTitleKey: String {
        switch viewModel.phase {
        case .loading, .failed, .review: "Review Albums"
        case .writing: "Creating Albums"
        case .result, .undone: "Create Albums"
        }
    }

    @ViewBuilder
    private var content: some View {
        switch viewModel.phase {
        case .loading:
            ProgressView("Finding albums…")
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        case .failed(let message):
            ToolErrorBanner(
                message: .runtimeText(message),
                title: .key("Could Not Find Albums"),
                onRetry: { Task { await viewModel.load() } }
            )
            .padding(Spacing.lg)
            .frame(maxHeight: .infinity, alignment: .top)
        case .review:
            reviewBody
        case .writing:
            OrganizeProgressView(viewModel: viewModel)
        case .result, .undone:
            OrganizeResultView(viewModel: viewModel)
        }
    }

    @ViewBuilder
    private var reviewBody: some View {
        if viewModel.proposals.isEmpty {
            EmptyStateView(
                icon: "rectangle.stack",
                title: "No Albums to Create",
                message: "The selected categories have no photos to add.",
                iconColor: .secondary
            )
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            VStack(spacing: 0) {
                if let message = viewModel.errorMessage {
                    ToolErrorBanner(
                        message: .runtimeText(message),
                        onDismiss: { viewModel.errorMessage = nil }
                    )
                    .padding(.horizontal, Spacing.lg)
                    .padding(.top, Spacing.sm)
                }
                List {
                    ForEach(viewModel.sections) { section in
                        Section {
                            ForEach(section.rows) { proposal in
                                OrganizeProposalRow(
                                    proposal: proposal,
                                    onToggleSelection: { viewModel.toggleSelection(proposal.id) },
                                    onRename: { viewModel.setTitle(proposal.id, to: $0) },
                                    onOpenDetail: { detailId = proposal.id },
                                    onChangeTarget: { pickerId = proposal.id }
                                )
                                .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                                    Button("Not Now") {
                                        Task { await viewModel.dismiss(proposal.id) }
                                    }
                                }
                            }
                            if section.hiddenCount > 0 {
                                Button("Show all") {
                                    viewModel.expand(section.kind)
                                }
                            }
                        } header: {
                            HStack {
                                Text(section.kind.title)
                                    .font(.title3.bold())
                                Spacer()
                                Text(verbatim: "\(section.total)")
                                    .font(.subheadline)
                                    .foregroundStyle(.secondary)
                            }
                            .textCase(nil)
                        }
                    }
                }
                .listStyle(.insetGrouped)
            }
            .safeAreaInset(edge: .bottom) {
                ActionBarView {
                    Button {
                        isConfirming = true
                    } label: {
                        PrimaryActionLabel(
                            title: LocalizedStringKey(reviewButtonTitle),
                            fill: viewModel.selectedCount == 0 ? Color.neutralFill : nil
                        )
                    }
                    .disabled(viewModel.selectedCount == 0)
                }
            }
        }
    }

    private var reviewButtonTitle: String {
        let count = viewModel.selectedCount
        return count == 1 ? L10n.string("Review 1 Album") : L10n.format("Review %lld Albums", count)
    }
}
