import SwiftUI

/// The photos of one proposal. A tap on a photo's selection excludes it from
/// the album; a tap on the photo previews it.
struct OrganizeProposalDetailView: View {
    let viewModel: OrganizeProposalsViewModel
    let proposalId: String

    @State private var assets: [AssetSummary] = []
    @State private var previewStart: Int?
    @State private var isPickingTarget = false

    private var proposal: OrganizeProposal? {
        viewModel.proposals.first { $0.id == proposalId }
    }

    var body: some View {
        ScrollView {
            if let proposal {
                VStack(alignment: .leading, spacing: Spacing.lg) {
                    if let message = viewModel.errorMessage {
                        ToolErrorBanner(message: .runtimeText(message), onDismiss: { viewModel.errorMessage = nil })
                    }

                    Text(verbatim: header(for: proposal))
                        .font(.subheadline)
                        .foregroundStyle(.secondary)

                    LazyVGrid(columns: ResponsiveGrid.photo(), spacing: Spacing.xs) {
                        ForEach(Array(assets.enumerated()), id: \.element.id) { index, asset in
                            SelectableMediaGridCell(
                                asset: asset,
                                photoService: .shared,
                                isSelected: !proposal.excludedIds.contains(asset.id),
                                onPreview: { previewStart = index },
                                onToggleSelection: {
                                    Task { await viewModel.toggleExclusion(proposalId, photoId: asset.id) }
                                }
                            )
                        }
                    }

                    targetRow(for: proposal)
                }
                .padding(Spacing.lg)
            }
        }
        .navigationTitle(proposal?.title ?? "")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            assets = await loadAssets()
        }
        .fullScreenCover(isPresented: Binding(get: { previewStart != nil }, set: { if !$0 { previewStart = nil } })) {
            MediaPreviewView(
                assets: assets,
                startIndex: previewStart ?? 0,
                photoService: .shared
            )
        }
        .sheet(isPresented: $isPickingTarget) {
            OrganizeTargetSheet(viewModel: viewModel, proposalId: proposalId)
        }
    }

    /// The photos in the order the candidate lists them, newest first.
    private func loadAssets() async -> [AssetSummary] {
        guard let ids = proposal?.candidate.assetIds else { return [] }
        let found = await viewModel.fetchSummaries(ids)
        return ids.compactMap { found[$0] }
    }

    private func header(for proposal: OrganizeProposal) -> String {
        let excluded = proposal.excludedIds.count
        let included = proposal.candidate.assetIds.count - excluded
        return L10n.format("%@ · %lld excluded", OrganizeText.photoCount(included), excluded)
    }

    private func targetRow(for proposal: OrganizeProposal) -> some View {
        HStack(alignment: .center) {
            VStack(alignment: .leading, spacing: 2) {
                Text("Album")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Text(verbatim: targetName(for: proposal))
                    .font(.body)
            }
            Spacer()
            Button("Change") {
                isPickingTarget = true
            }
            .buttonStyle(.plain)
            .foregroundStyle(Color.actionText)
        }
    }

    private func targetName(for proposal: OrganizeProposal) -> String {
        switch proposal.target {
        case .newAlbum: L10n.string("New album")
        case .existing(_, let title): title
        }
    }
}
