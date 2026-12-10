import SwiftUI
import UIKit

// Shared controls for the group tools (Duplicates, Similar Photos, Bursts), so
// all three behave the same: tap a thumbnail to preview it, tap the circle to
// mark it for deletion, and the keeper carries a visible "Keep" mark.

/// Circle that marks one photo for deletion. The glyph is small, the tap
/// target is 44 pt, so a miss does not open the preview instead.
struct DeleteToggle: View {
    let isMarked: Bool
    let action: () -> Void

    var body: some View {
        Button {
            HapticHelper.selection()
            action()
        } label: {
            Image(systemName: isMarked ? "checkmark.circle.fill" : "circle")
                .font(.body.weight(.semibold))
                .foregroundStyle(isMarked ? Color.destructive : .white)
                .shadow(color: .black.opacity(0.5), radius: 1, x: 0, y: 1)
                .frame(minWidth: 44, minHeight: 44, alignment: .topTrailing)
                .padding(Spacing.xs)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(isMarked ? "Marked for deletion" : "Not marked for deletion")
        .accessibilityHint(isMarked ? "Double-tap to keep this photo" : "Double-tap to mark this photo for deletion")
        .accessibilityAddTraits(isMarked ? .isSelected : [])
    }
}

/// Selection circle for the list and grid tools (Large Files, Screenshots,
/// Blurry, Smart Categories). `overPhoto` draws it white with a shadow, for a
/// grid cell.
struct SelectToggle: View {
    let isSelected: Bool
    /// Spoken noun, e.g. "photo" → "Select photo".
    let itemName: String
    var overPhoto = true
    let action: () -> Void
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(LanguageStore.self) private var languageStore: LanguageStore?
    @ScaledMetric(relativeTo: .title3) private var symbolSize: CGFloat = 20

    var body: some View {
        let side: CGFloat = max(44, symbolSize + (overPhoto ? 2 * Spacing.sm : 0))
        let language = languageStore?.effectiveLanguage
        let label = isSelected ? L10n.format("Deselect %@", language: language, itemName)
                               : L10n.format("Select %@", language: language, itemName)
        let target = HitTarget(isSelected: isSelected, overPhoto: overPhoto, reduceMotion: reduceMotion,
                               symbolSize: symbolSize, label: label, action: { Self.activate(action) })
        target.frame(width: side, height: side)
            .anchorPreference(key: SelectionBoundsKey.self, value: Anchor<CGRect>.Source.bounds) { bounds in
                Optional(bounds)
            }
    }

    fileprivate static func activate(_ action: () -> Void) {
        HapticHelper.selection()
        action()
    }

    // One view owns the symbol, rectangular touch surface, keyboard and VoiceOver action.
    private struct HitTarget: UIViewRepresentable {
        let isSelected: Bool
        let overPhoto: Bool
        let reduceMotion: Bool
        let symbolSize: CGFloat
        let label: String
        let action: () -> Void

        final class Coordinator: NSObject {
            var action: () -> Void
            init(action: @escaping () -> Void) { self.action = action }
            @objc func activate() { action() }
        }

        final class Button: UIButton {
            override func point(inside point: CGPoint, with event: UIEvent?) -> Bool { bounds.contains(point) }
        }

        func makeCoordinator() -> Coordinator { Coordinator(action: action) }

        func makeUIView(context: Context) -> Button {
            let button = Button(type: .custom)
            button.setImage(UIImage(systemName: "circle"), for: .normal)
            button.setImage(UIImage(systemName: "checkmark.circle.fill"), for: .selected)
            button.imageView?.clipsToBounds = false
            button.imageView?.layer.shadowRadius = 3
            button.imageView?.layer.shadowColor = UIColor.black.cgColor
            button.imageView?.layer.shadowOffset = .zero
            button.addTarget(context.coordinator, action: #selector(Coordinator.activate), for: .primaryActionTriggered)
            return button
        }

        func sizeThatFits(_ proposal: ProposedViewSize, uiView: Button, context: Context) -> CGSize? {
            proposal.replacingUnspecifiedDimensions(by: CGSize(width: 44, height: 44))
        }

        func updateUIView(_ button: Button, context: Context) {
            context.coordinator.action = action
            let changed = button.isSelected != isSelected
            button.isEnabled = context.environment.isEnabled
            button.isSelected = isSelected
            button.accessibilityLabel = label
            if isSelected {
                button.accessibilityTraits.insert(.selected)
            } else {
                button.accessibilityTraits.remove(.selected)
            }
            let symbol = UIImage.SymbolConfiguration(pointSize: symbolSize)
            button.setPreferredSymbolConfiguration(symbol, forImageIn: .normal)
            button.setPreferredSymbolConfiguration(symbol, forImageIn: .selected)
            button.tintColor = isSelected ? .systemBlue : (overPhoto ? .white : .secondaryLabel)
            button.imageView?.layer.shadowOpacity = overPhoto ? 0.4 : 0
            let scale: CGFloat = isSelected ? 1 : 0.9
            let updateScale = { button.imageView?.transform = CGAffineTransform(scaleX: scale, y: scale) }
            if changed && !reduceMotion && button.window != nil {
                UIView.animate(withDuration: 0.25, delay: 0, usingSpringWithDamping: 0.7, initialSpringVelocity: 0,
                               options: [.beginFromCurrentState, .allowUserInteraction], animations: { updateScale() })
            } else {
                updateScale()
            }
        }
    }
}

private enum SelectionBoundsKey: PreferenceKey {
    static var defaultValue: Anchor<CGRect>? { nil }
    static func reduce(value: inout Anchor<CGRect>?, nextValue: () -> Anchor<CGRect>?) {
        value = nextValue() ?? value
    }
}

extension View {
    /// A row or cell has one physical tap handler. The button remains independently
    /// accessible, while a touch anywhere in its rendered rectangle selects it.
    func onSelectionOrPreviewTap(select: (() -> Void)?, preview: @escaping () -> Void) -> some View {
        overlayPreferenceValue(SelectionBoundsKey.self) { bounds in
            GeometryReader { geometry in
                Color.clear.contentShape(Rectangle()).onTapGesture(coordinateSpace: .local) { point in
                    if let bounds, geometry[bounds].contains(point) {
                        if let select { SelectToggle.activate(select) }
                    } else {
                        preview()
                    }
                }
            }
            .accessibilityHidden(true)
        }
    }
}

/// Plain "Keep" line under the keeper. No pill behind it.
///
/// `reason` arrives already localized (see `BestReason.displayName`), so the
/// label is assembled through `L10n` rather than `Text("...")`: `Text`'s
/// `String` initializer renders verbatim, and a raw literal here stayed English
/// in all 20 languages while every coverage number read 100%.
struct KeeperMark: View {
    var reason: String?

    private var label: String {
        guard let reason else { return L10n.string("Keep") }
        return L10n.format("Keep: %@", reason)
    }

    var body: some View {
        HStack(spacing: 2) {
            Image(systemName: "star.fill")
                .foregroundStyle(.yellow)
                .accessibilityHidden(true)
            Text(label)
                .foregroundStyle(.primary)
        }
        .font(.caption2.bold())
        .lineLimit(1)
        .minimumScaleFactor(0.8)
    }
}

/// Plain "Keep" line under an extra photo that is protected from deletion.
struct KeptMark: View {
    var body: some View {
        HStack(spacing: 2) {
            Image(systemName: "checkmark.circle.fill")
                .foregroundStyle(Color.successText)
                .accessibilityHidden(true)
            Text(L10n.string("Keep"))
                .foregroundStyle(.primary)
        }
        .font(.caption2.bold())
        .lineLimit(1)
        .minimumScaleFactor(0.8)
        .accessibilityLabel("Kept")
    }
}

/// "Select" in a group header (Duplicates, Similar Photos, Bursts): marks every
/// photo in the group but the keeper.
/// Same glyph and colour as `DeleteToggle`, on the list background.
struct GroupSelectToggle: View {
    let isMarked: Bool
    let action: () -> Void

    var selectionHint: Text {
        isMarked ? Text("Unmarks every photo in this group")
            : Text("Marks every photo in this group for deletion, except the one to keep")
    }

    var body: some View {
        Button {
            HapticHelper.selection()
            action()
        } label: {
            HStack(spacing: Spacing.xs) {
                Image(systemName: isMarked ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(isMarked ? Color.destructive : .secondary)
                    .accessibilityHidden(true)
                Text("Select")
            }
            .font(.caption.bold())
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityHint(selectionHint)
        .accessibilityAddTraits(isMarked ? .isSelected : [])
    }
}

/// Text button under a non-keeper that makes it the recommended keeper.
struct MakeKeeperButton: View {
    let action: () -> Void

    var body: some View {
        Button {
            HapticHelper.selection()
            action()
        } label: {
            Text("Keep as Best")
                .font(.caption2.bold())
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .foregroundStyle(Color.actionText)
        .accessibilityLabel("Keep this photo instead")
    }
}

/// Full-screen preview target for `fullScreenCover(item:)`.
struct GroupPreviewContext: Identifiable {
    let id = UUID()
    let assets: [AssetSummary]
    let startIndex: Int
}
