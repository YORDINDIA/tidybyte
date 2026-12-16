import SwiftUI

/// The outcome of a run, or of an undo. Undo is offered for the newest run only.
struct OrganizeResultView: View {
    let viewModel: OrganizeProposalsViewModel

    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL

    var body: some View {
        VStack(spacing: 0) {
            if let message = viewModel.errorMessage {
                ToolErrorBanner(
                    message: .runtimeText(message),
                    onDismiss: { viewModel.errorMessage = nil }
                )
                .padding(.horizontal, Spacing.lg)
                .padding(.top, Spacing.sm)
            }

            ScrollView {
                VStack(spacing: Spacing.lg) {
                    Image(systemName: glyph.symbol)
                        .scaledGlyph(ScaledSize.stateGlyph / 2, weight: .light)
                        .foregroundStyle(glyph.tint)
                        .accessibilityHidden(true)

                    Text(verbatim: summary)
                        .font(.title3.bold())
                        .multilineTextAlignment(.center)

                    if let failed = viewModel.runResult?.failedGroups, !failed.isEmpty {
                        failedSection(failed.map(\.title))
                    }

                    actions
                }
                .padding(.horizontal, Spacing.xxl)
                .padding(.vertical, Spacing.xl)
                .frame(maxWidth: .infinity)
            }

            ActionBarView {
                Button {
                    dismiss()
                } label: {
                    PrimaryActionLabel(title: "Done")
                }
            }
        }
    }

    /// The glyph for the run's outcome. A bare symbol, with no tile behind it.
    private var glyph: (symbol: String, tint: Color) {
        switch viewModel.phase {
        case .result(let result):
            switch OrganizeText.outcome(result) {
            case .success: ("checkmark.circle", Color.successText)
            case .stopped: ("pause.circle", Color.secondary)
            case .declined: ("hand.raised.circle", Color.secondary)
            case .partialFailure: ("exclamationmark.circle", Color.destructiveText)
            }
        case .undone:
            ("arrow.uturn.backward.circle", Color.secondary)
        case .loading, .failed, .review, .writing:
            ("checkmark.circle", Color.successText)
        }
    }

    private var summary: String {
        switch viewModel.phase {
        case .result(let result):
            let counts = OrganizeText.resultSummary(result)
            if result.wasDeclined {
                return L10n.format("%@ Photos access was declined, so the run stopped.", counts)
            }
            if result.wasStopped {
                return L10n.format("%@ The run stopped after the current album.", counts)
            }
            return counts
        case .undone(let result):
            return OrganizeText.undoneSummary(result)
        case .loading, .failed, .review, .writing:
            return ""
        }
    }

    private func failedSection(_ titles: [String]) -> some View {
        VStack(alignment: .leading, spacing: Spacing.sm) {
            Text("Could not create")
                .font(.headline)
            ForEach(titles, id: \.self) { title in
                Text(verbatim: title)
                    .font(.subheadline)
            }
            Button("Retry Failed") {
                Task { await viewModel.retryFailed() }
            }
            .buttonStyle(.plain)
            .foregroundStyle(Color.actionText)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private var actions: some View {
        VStack(spacing: Spacing.md) {
            if let url = URL(string: "photos-redirect://") {
                Button("Open Photos") {
                    openURL(url)
                }
                .buttonStyle(.plain)
                .foregroundStyle(Color.actionText)
            }

            if viewModel.undoPreview != nil {
                Button("Undo This Run") {
                    Task { await viewModel.prepareUndo() }
                }
                .buttonStyle(.plain)
                .foregroundStyle(Color.actionText)
            }
        }
    }
}
