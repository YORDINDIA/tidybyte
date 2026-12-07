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
        private func markSelection() { selections += 1 }

        private var enabledSelection: (() -> Void)? {
            guard selectionEnabled else { return nil }
            return { markSelection() }
        }

        private var target: some View {
            let noun = overPhoto ? "photo" : "file"
            return SelectToggle(isSelected: !selections.isMultiple(of: 2), itemName: noun,
                                overPhoto: overPhoto, action: markSelection)
                .disabled(!selectionEnabled)
        }

        private var tapProbe: some Gesture {
            SpatialTapGesture(coordinateSpace: .global).onEnded { value in
                lastPreviewPoint = value.location
            }
        }

        private var tile: some View {
            ZStack {
                Color.gray
                target
            }
                .frame(width: overPhoto ? 160 : 220, height: 76)
                .onSelectionOrPreviewTap(select: enabledSelection, preview: { previews += 1 })
                .simultaneousGesture(tapProbe)
        }

        private var counts: some View {
            let lastTouch = lastPreviewPoint.map { "Touch at \($0)" } ?? "No touch"
            return Text(verbatim: "\(selections)/\(previews)")
                .accessibilityIdentifier("counts-\(name)")
                .accessibilityValue(Text(verbatim: lastTouch))
        }

        var body: some View {
            VStack {
                tile
                counts
            }
        }
    }
}
#endif
