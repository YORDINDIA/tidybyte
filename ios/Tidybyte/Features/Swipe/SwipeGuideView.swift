import SwiftUI

/// Reference for a live deck. No permission prompt or onboarding state, and
/// no action on a real photo while reading the guide.
struct SwipeGuideView: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                Section("Swipe to Organize") {
                    // Arabic, Hebrew and Urdu translations reverse the physical
                    // directions to match the app language's layout direction.
                    Text("Review one photo at a time. Swipe left to mark it for deletion, right to keep it, or up to choose an album. Nothing is deleted until you confirm.")
                        .fixedSize(horizontal: false, vertical: true)
                    DisclosureGroup {
                        SwipePracticeView()
                            .padding(.vertical, Spacing.sm)
                    } label: {
                        Label("Practice swiping", systemImage: "hand.draw")
                            .foregroundStyle(Color.actionText)
                    }
                    step("Keep", icon: "checkmark", fill: .successFill,
                         hint: "Keeps this photo without prompting", arrow: "arrow.forward")
                    step("Delete", icon: "xmark", fill: .destructiveFill,
                         hint: "Marks this photo for deletion and shows the next one", arrow: "arrow.backward")
                    step("Add to Album", icon: "folder.badge.plus", fill: .actionFill,
                         hint: "Opens the album picker to file this photo", arrow: "arrow.up")
                }
                Section {
                    step("Skip", icon: "forward.fill", fill: .neutralFill,
                         hint: "Leaves this photo unchanged and won't show it in Not Swiped Yet unless reset")
                    step("Undo", icon: "arrow.uturn.backward", fill: .neutralFill,
                         hint: "Reverts your last swipe")
                    step("Zoom In", icon: "magnifyingglass", fill: .actionFill,
                         hint: "Pinch or double-tap a photo to inspect it")
                    step("Exit", icon: "chevron.backward", fill: .neutralFill,
                         hint: "Ends the session and reviews pending deletions")
                }
            }
            .localizedNavigationTitle("Swipe Guide")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
    }

    private func step(
        _ title: LocalizedStringKey, icon: String, fill: Color,
        hint: LocalizedStringKey, arrow: String? = nil
    ) -> some View {
        HStack(alignment: .top, spacing: Spacing.md) {
            Image(systemName: icon)
                .font(.body.bold())
                .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                .foregroundStyle(.white)
                .scaledSquare(36)
                .background(fill, in: Circle())
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: Spacing.xs) {
                HStack {
                    Text(title).font(.headline)
                    if let arrow {
                        // Use semantic arrows so the physical direction matches
                        // SwipeDirection.resolve in both layout directions.
                        Image(systemName: arrow)
                            .font(.subheadline.bold())
                            .foregroundStyle(Color.footnoteText)
                            .accessibilityHidden(true)
                    }
                }
                Text(hint).font(.subheadline).foregroundStyle(Color.footnoteText)
            }
            .fixedSize(horizontal: false, vertical: true)
        }
        .padding(.vertical, Spacing.xs)
        .accessibilityElement(children: .combine)
    }
}
