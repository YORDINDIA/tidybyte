import SwiftUI

/// One proposal in the review list: selection, cover, title, counts and target.
/// Each control is its own borderless button, so a tap on one never fires another.
struct OrganizeProposalRow: View {
    let proposal: OrganizeProposal
    let onToggleSelection: () -> Void
    let onRename: (String) -> Void
    let onOpenDetail: () -> Void
    let onChangeTarget: () -> Void

    var body: some View {
        HStack(alignment: .center, spacing: Spacing.md) {
            Button(action: onToggleSelection) {
                Image(systemName: proposal.isSelected ? "checkmark.circle.fill" : "circle")
                    .font(.title2)
                    .foregroundStyle(glyphStyle)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .disabled(proposal.isAlreadyComplete)
            .accessibilityLabel(proposal.title)
            .accessibilityAddTraits(.isToggle)
            .accessibilityValue(proposal.isSelected ? L10n.string("Selected") : L10n.string("Not selected"))

            Button(action: onOpenDetail) {
                cover
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(L10n.string("Show photos"))

            VStack(alignment: .leading, spacing: 2) {
                TextField(L10n.string("Album name"), text: Binding(
                    get: { proposal.title },
                    set: onRename
                ))
                .font(.body)
                .lineLimit(1)
                .submitLabel(.done)

                Text(verbatim: OrganizeText.caption(
                    count: proposal.candidate.assetIds.count - proposal.excludedIds.count,
                    facts: proposal.candidate.facts))
                    .font(.caption)
                    .foregroundStyle(.secondary)

                Button(action: onChangeTarget) {
                    HStack(spacing: Spacing.xs) {
                        Text(verbatim: OrganizeText.targetLine(proposal))
                        Image(systemName: "chevron.right")
                            .font(.caption2.bold())
                            .accessibilityHidden(true)
                    }
                    .font(.caption)
                    .foregroundStyle(Color.actionText)
                    .frame(minHeight: 44, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)

                if proposal.candidate.facts.isLessCertain {
                    Text("Less certain")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private var glyphStyle: Color {
        if proposal.isAlreadyComplete { return Color(.tertiaryLabel) }
        return proposal.isSelected ? Color.actionFill : Color.secondary
    }

    @ViewBuilder
    private var cover: some View {
        Color.clear
            .overlay {
                if let assetId = proposal.candidate.assetIds.first {
                    AsyncThumbnailView(assetId: assetId, photoService: .shared)
                } else {
                    Rectangle().fill(Color.cardSurface)
                }
            }
            .frame(width: 48, height: 48)
            .clipped()
            .clipShape(RoundedRectangle(cornerRadius: CornerRadius.small))
            .accessibilityHidden(true)
    }
}

/// The target picker for one proposal: the shared album picker fed with the
/// service's eligible albums, plus a "New Album" row.
struct OrganizeTargetSheet: View {
    let viewModel: OrganizeProposalsViewModel
    let proposalId: String

    var body: some View {
        AlbumPickerSheet(
            photoService: .shared,
            onAlbumSelected: { albumId in
                await viewModel.chooseExistingAlbum(albumId, for: proposalId)
            },
            onSkip: {},
            fetchAlbums: { _ in (albums: await viewModel.pickerAlbums(for: proposalId), emptyReason: nil) },
            title: L10n.string("Choose Album"),
            skipTitle: nil,
            onNewAlbum: { viewModel.chooseNewAlbum(for: proposalId) }
        )
        .presentationDetents([.medium, .large])
    }
}
