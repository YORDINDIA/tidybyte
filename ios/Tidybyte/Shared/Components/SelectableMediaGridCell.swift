import SwiftUI

/// Reusable square photo/video cell for multi-select cleanup grids and batch review sheets.
struct SelectableMediaGridCell<MenuContent: View>: View {
    let asset: AssetSummary
    let photoService: PhotoLibraryService
    let isSelected: Bool
    let itemName: String
    let previewAccessibilityLabel: LocalizedStringKey
    var showsSelectionToggle: Bool = true
    var showsFavoriteMark: Bool = true
    var bottomBadgeText: String? = nil
    var scoreBar: (value: Float, color: Color, label: LocalizedStringKey)? = nil
    var selectionColor: Color = .blue
    var isSelectionDisabled: Bool = false
    let onPreview: () -> Void
    let onToggleSelection: () -> Void
    @ViewBuilder let menuContent: () -> MenuContent

    init(
        asset: AssetSummary,
        photoService: PhotoLibraryService = .shared,
        isSelected: Bool,
        itemName: String? = nil,
        previewAccessibilityLabel: LocalizedStringKey? = nil,
        showsSelectionToggle: Bool = true,
        showsFavoriteMark: Bool = true,
        bottomBadgeText: String? = nil,
        scoreBar: (value: Float, color: Color, label: LocalizedStringKey)? = nil,
        selectionColor: Color = .blue,
        isSelectionDisabled: Bool = false,
        onPreview: @escaping () -> Void,
        onToggleSelection: @escaping () -> Void,
        @ViewBuilder menuContent: @escaping () -> MenuContent = { EmptyView() }
    ) {
        self.asset = asset
        self.photoService = photoService
        self.isSelected = isSelected
        self.itemName = itemName ?? (asset.mediaType == .video ? L10n.string("Video") : L10n.string("Photo"))
        self.previewAccessibilityLabel = previewAccessibilityLabel ?? (
            asset.mediaType == .video
                ? "Preview video, \(asset.displaySize)"
                : "Preview photo, \(asset.displaySize)"
        )
        self.showsSelectionToggle = showsSelectionToggle
        self.showsFavoriteMark = showsFavoriteMark
        self.bottomBadgeText = bottomBadgeText
        self.scoreBar = scoreBar
        self.selectionColor = selectionColor
        self.isSelectionDisabled = isSelectionDisabled
        self.onPreview = onPreview
        self.onToggleSelection = onToggleSelection
        self.menuContent = menuContent
    }

    var body: some View {
        ZStack(alignment: .topTrailing) {
            Color.clear
                .aspectRatio(1, contentMode: .fit)
                .overlay {
                    AsyncThumbnailView(assetId: asset.id, modificationDate: asset.modificationDate, photoService: photoService)
                }
                .clipped()
                .clipShape(RoundedRectangle(cornerRadius: Spacing.xs))
                .accessibilityElement(children: .ignore)
                .accessibilityAddTraits(.isButton)
                .accessibilityLabel(previewAccessibilityLabel)
                .accessibilityAction(.default) { onPreview() }

            if showsFavoriteMark, asset.isFavorite {
                VStack {
                    HStack {
                        FavoriteMark()
                            .padding(Spacing.xs + 2)
                        Spacer()
                    }
                    Spacer()
                }
                .allowsHitTesting(false)
            }

            if let bottomBadgeText {
                VStack {
                    Spacer()
                    HStack {
                        MediaGridBadge(text: bottomBadgeText)
                        Spacer()
                    }
                }
                .allowsHitTesting(false)
            }

            if let scoreBar {
                VStack {
                    Spacer()
                    HStack {
                        GeometryReader { geo in
                            ZStack(alignment: .leading) {
                                Rectangle()
                                    .fill(Color.white.opacity(0.3))
                                Rectangle()
                                    .fill(scoreBar.color)
                                    .frame(width: geo.size.width * CGFloat(min(1, max(0, scoreBar.value))))
                            }
                        }
                        .frame(width: 40, height: 4)
                        .clipShape(Capsule())
                        .padding(Spacing.sm)
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(scoreBar.label)
                        .accessibilityValue("\(Int((scoreBar.value * 100).rounded())) percent")
                        Spacer()
                    }
                }
                .allowsHitTesting(false)
            }

            if showsSelectionToggle {
                SelectToggle(isSelected: isSelected, itemName: itemName) {
                    onToggleSelection()
                }
                .disabled(isSelectionDisabled)
            }
        }
        .overlay {
            if isSelected {
                RoundedRectangle(cornerRadius: Spacing.xs)
                    .strokeBorder(selectionColor, lineWidth: 2)
                    .allowsHitTesting(false)
            }
        }
        .onSelectionOrPreviewTap(select: isSelectionDisabled ? nil : onToggleSelection, preview: onPreview)
        .contextMenu {
            menuContent()
        }
    }
}

struct MediaGridBadge: View {
    let text: String

    var body: some View {
        Text(verbatim: text)
            .font(.caption2.monospacedDigit())
            // One line: at large text sizes a wrapped badge
            // covered half the photo.
            .lineLimit(1)
            .minimumScaleFactor(0.5)
            .foregroundStyle(.white)
            .padding(.horizontal, Spacing.xs + 2)
            .padding(.vertical, 2)
            .background(.black.opacity(0.68), in: Capsule())
            .padding(Spacing.xs)
    }
}
