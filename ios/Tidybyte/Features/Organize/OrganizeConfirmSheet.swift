import SwiftUI

/// The last step before any album changes: what will be created and added.
struct OrganizeConfirmSheet: View {
    let viewModel: OrganizeProposalsViewModel
    let onCreate: () -> Void

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        List {
            Section {
                Text(verbatim: OrganizeText.confirmHeadline(
                    newAlbums: viewModel.newAlbumCount,
                    existingAlbums: viewModel.existingAlbumCount,
                    photos: viewModel.addedPhotoCount))
                    .font(.title3.bold())
                    .foregroundStyle(.primary)
                    .fixedSize(horizontal: false, vertical: true)
                    .listRowBackground(Color.clear)
                    .listRowInsets(EdgeInsets(top: 0, leading: Spacing.xs, bottom: 0, trailing: Spacing.xs))
            } footer: {
                Text("Photos are added by reference. Nothing is copied or deleted. You can undo this afterwards.")
            }

            if viewModel.newAlbumCount > 0 {
                Section {
                    ForEach(newRows) { proposal in
                        HStack {
                            Text(verbatim: proposal.title)
                                .lineLimit(1)
                            Spacer()
                            Text(verbatim: "\(proposal.addCount)")
                                .foregroundStyle(.secondary)
                                .monospacedDigit()
                        }
                    }
                } header: {
                    sectionHeader("New albums", count: viewModel.newAlbumCount)
                }

                Section {
                    Toggle("Put new albums in a “TidyByte” folder", isOn: Binding(
                        get: { viewModel.useFolder },
                        set: { viewModel.folderOverride = $0 }
                    ))
                }
            }

            if viewModel.existingAlbumCount > 0 {
                Section {
                    ForEach(existingRows) { proposal in
                        HStack {
                            Text(verbatim: proposal.title)
                                .lineLimit(1)
                            Spacer()
                            Text(verbatim: "+\(proposal.addCount)")
                                .foregroundStyle(.secondary)
                                .monospacedDigit()
                        }
                    }
                } header: {
                    sectionHeader("Added to existing albums", count: viewModel.existingAlbumCount)
                }
            }
        }
        .listStyle(.insetGrouped)
        .safeAreaInset(edge: .bottom) {
            ActionBarView {
                VStack(spacing: Spacing.md) {
                    Button(action: onCreate) {
                        PrimaryActionLabel(title: viewModel.newAlbumCount > 0 ? "Create Albums" : "Add Photos")
                    }
                    .disabled(viewModel.selectedCount == 0)

                    Button("Back") {
                        dismiss()
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(Color.actionText)
                }
                .frame(maxWidth: .infinity)
            }
        }
    }

    private var newRows: [OrganizeProposal] {
        viewModel.selected.filter { $0.target == .newAlbum }
    }

    private var existingRows: [OrganizeProposal] {
        viewModel.selected.filter { $0.target != .newAlbum }
    }

    private func sectionHeader(_ title: LocalizedStringKey, count: Int) -> some View {
        HStack {
            Text(title)
                .font(.headline)
            Spacer()
            Text(verbatim: "\(count)")
                .font(.subheadline)
                .foregroundStyle(.secondary)
        }
        .textCase(nil)
    }
}
