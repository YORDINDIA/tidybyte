import SwiftUI

/// The Organize into Albums tool: analyze the library, then review the albums it proposes.
struct OrganizeAlbumsView: View {
    @Environment(\.scenePhase) private var scenePhase
    @State private var viewModel: OrganizeAlbumsViewModel

    init(viewModel: OrganizeAlbumsViewModel = .shared) {
        _viewModel = State(initialValue: viewModel)
    }

    var body: some View {
        content
            .localizedNavigationTitle("Organize into Albums")
            .task { await viewModel.load() }
            .onChange(of: scenePhase) { _, newPhase in
                if newPhase != .active { viewModel.stopForBackground() }
            }
    }

    @ViewBuilder
    private var content: some View {
        if viewModel.isLimited {
            PhotoRecoveryCard(presentation: .limitedAlbumsNeedFullAccess) { action in
                PhotoRecoveryPresentation.Action.perform(action)
            }
            .padding(Spacing.lg)
            .frame(maxHeight: .infinity, alignment: .top)
        } else {
            VStack(spacing: 0) {
                if let message = viewModel.errorMessage {
                    ToolErrorBanner(message: .runtimeText(message))
                        .padding(Spacing.lg)
                }
                switch viewModel.phase {
                case .idle:
                    idleView
                case .scanning:
                    scanningContent
                case .review:
                    reviewContent
                case .failed(let message):
                    ToolErrorBanner(
                        message: .runtimeText(message),
                        title: .key("Could Not Analyze Library"),
                        onRetry: { Task { await viewModel.load() } }
                    )
                    .padding(Spacing.lg)
                    .frame(maxHeight: .infinity, alignment: .top)
                }
                if viewModel.phase == .idle || viewModel.phase == .review {
                    peopleLink
                }
            }
        }
    }

    /// People (Beta) runs its own opt-in face scan, so it is reachable before and after analysis.
    private var peopleLink: some View {
        NavigationLink {
            PeopleFlowView()
        } label: {
            HStack {
                PeopleEntryRow()
                Spacer(minLength: Spacing.sm)
                Image(systemName: "chevron.right")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(.tertiary)
                    .accessibilityHidden(true)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .padding(.horizontal, Spacing.lg)
        .padding(.vertical, Spacing.md)
    }

    // MARK: - Idle

    private var idleView: some View {
        ToolIdleView(
            icon: "rectangle.stack.badge.plus",
            tint: .cyan,
            title: "Organize into Albums",
            message: "Finds trips, events, pets, activities, things and screenshot groups, and files them into albums. Analysis stays on this iPhone.",
            primaryTitle: "Analyze Library",
            primaryHint: "Reads your photos on this iPhone and proposes albums",
            footnote: "Photos that are only in iCloud are skipped until you download them.",
            primaryAction: {
                HapticHelper.impact(.light)
                viewModel.analyze()
            }
        )
    }

    // MARK: - Scanning

    @ViewBuilder
    private var scanningContent: some View {
        if let model = viewModel.proposalsModel {
            VStack(spacing: 0) {
                ToolScanningBanner(
                    tint: .cyan,
                    progress: viewModel.scanProgress,
                    detail: OrganizeText.photoCount(viewModel.scannedCount),
                    isPaused: viewModel.isPaused,
                    onTogglePause: { viewModel.togglePause() },
                    onCancel: {
                        HapticHelper.impact(.light)
                        viewModel.cancelAnalysis()
                    }
                )
                .padding(.horizontal, Spacing.lg)
                OrganizeProposalsView(viewModel: model)
            }
        } else {
            ToolScanningView(
                icon: "rectangle.stack.badge.plus",
                tint: .cyan,
                title: "Analyzing your library",
                progress: viewModel.scanProgress,
                detail: OrganizeText.photoCount(viewModel.scannedCount),
                onCancel: {
                    HapticHelper.impact(.light)
                    viewModel.cancelAnalysis()
                },
                isPaused: viewModel.isPaused,
                onTogglePause: { viewModel.togglePause() }
            )
        }
    }

    // MARK: - Review

    @ViewBuilder
    private var reviewContent: some View {
        VStack(spacing: 0) {
            statusHeader
            if viewModel.isListStale {
                staleNote
            }
            if let model = viewModel.proposalsModel {
                OrganizeProposalsView(viewModel: model)
            } else {
                EmptyStateView(
                    icon: "rectangle.stack",
                    title: "No albums to suggest",
                    message: "Analysis found no trips, events or groups in this library yet.",
                    iconColor: .cyan
                )
            }
        }
    }

    /// The last run, the photos it has not seen, and the Update action.
    private var statusHeader: some View {
        VStack(alignment: .leading, spacing: Spacing.xs) {
            HStack(alignment: .firstTextBaseline) {
                if let date = viewModel.lastAnalyzedAt, let status = viewModel.status {
                    Text(verbatim: OrganizeAlbumsText.lastAnalyzed(date, newPhotos: status.newSinceLastRun))
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                Spacer(minLength: Spacing.sm)
                Button("Update") {
                    HapticHelper.impact(.light)
                    viewModel.analyze()
                }
                .font(.subheadline.weight(.semibold))
            }
            if let status = viewModel.status {
                Text(verbatim: OrganizeAlbumsText.summary(status))
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .padding(.horizontal, Spacing.lg)
        .padding(.vertical, Spacing.sm)
    }

    /// Shown when a run finished while the user had edits. The edits stay until the user asks.
    private var staleNote: some View {
        HStack(alignment: .firstTextBaseline) {
            Text("New results are ready. Show them to discard your edits.")
                .font(.subheadline)
                .foregroundStyle(.secondary)
            Spacer(minLength: Spacing.sm)
            Button("Show Results") {
                Task { await viewModel.showNewResults() }
            }
            .font(.subheadline.weight(.semibold))
        }
        .padding(.horizontal, Spacing.lg)
        .padding(.bottom, Spacing.sm)
    }
}
