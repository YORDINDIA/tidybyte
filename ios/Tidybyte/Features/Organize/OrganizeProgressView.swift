import SwiftUI

/// Shown while the write runs. Stop lets the current album finish first.
struct OrganizeProgressView: View {
    let viewModel: OrganizeProposalsViewModel

    var body: some View {
        VStack(spacing: Spacing.xl) {
            Spacer()

            Text("Creating albums…")
                .font(.title2.bold())

            if let progress = viewModel.writeProgress {
                VStack(spacing: Spacing.md) {
                    Text(verbatim: L10n.format("%@ · %lld of %lld",
                                               progress.albumTitle, progress.addedInAlbum, progress.totalInAlbum))
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                    ProgressView(value: viewModel.writeFraction)
                }
                .padding(.horizontal, Spacing.xxl)
            }

            Spacer()

            ActionBarView {
                Button {
                    Task { await viewModel.requestStop() }
                } label: {
                    Text("Stop After This Album")
                        .font(.body)
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.plain)
                .foregroundStyle(Color.actionText)
                .disabled(viewModel.isStopRequested)
            }
        }
    }
}
