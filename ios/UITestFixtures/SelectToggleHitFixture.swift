#if DEBUG
import SwiftUI

/// Places the real grid and list controls over a preview that receives misses.
struct SelectToggleHitFixture: View {
    @State private var selectionEnabled = true

    var body: some View {
        VStack(spacing: 32) {
            Row(overPhoto: false, selectionEnabled: selectionEnabled)
            Row(overPhoto: true, selectionEnabled: selectionEnabled)
            Button { selectionEnabled.toggle() } label: { Text(verbatim: "Change selection availability") }
                .accessibilityIdentifier("change-selection-availability")
        }
    }

    private struct Row: View {
        let overPhoto: Bool
        let selectionEnabled: Bool
        @State private var selections = 0
        @State private var previews = 0
        @State private var lastPreviewPoint: CGPoint?

        private var name: String { overPhoto ? "grid" : "list" }
        private func select() { selections += 1 }

        var body: some View {
            VStack {
                ZStack {
                    Color.gray
                    SelectToggle(isSelected: !selections.isMultiple(of: 2), itemName: overPhoto ? "photo" : "file",
                                 overPhoto: overPhoto, action: select)
                    .disabled(!selectionEnabled)
                }
                .frame(width: overPhoto ? 160 : 220, height: 76)
                .onSelectionOrPreviewTap(select: selectionEnabled ? select : nil) { previews += 1 }
                .simultaneousGesture(SpatialTapGesture(coordinateSpace: .global).onEnded { lastPreviewPoint = $0.location })
                Text(verbatim: "\(selections)/\(previews)")
                    .accessibilityIdentifier("counts-\(name)")
                    .accessibilityValue(Text(verbatim: lastPreviewPoint.map { "Touch at \($0)" } ?? "No touch"))
            }
        }
    }
}
#endif
