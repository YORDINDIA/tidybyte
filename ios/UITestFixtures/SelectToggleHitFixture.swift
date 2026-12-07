#if DEBUG
import SwiftUI

/// Places the real grid and list controls over a preview that receives misses.
struct SelectToggleHitFixture: View {
    var body: some View {
        VStack(spacing: 32) {
            Row(overPhoto: false)
            Row(overPhoto: true)
        }
    }

    private struct Row: View {
        let overPhoto: Bool
        @State private var selections = 0
        @State private var previews = 0
        @State private var lastPreviewPoint: CGPoint?

        private var name: String { overPhoto ? "grid" : "list" }

        var body: some View {
            VStack {
                ZStack {
                    Color.gray.contentShape(Rectangle()).onTapGesture(coordinateSpace: .global) { point in
                        lastPreviewPoint = point
                        previews += 1
                    }
                    SelectToggle(isSelected: !selections.isMultiple(of: 2), itemName: overPhoto ? "photo" : "file", overPhoto: overPhoto) {
                        selections += 1
                    }
                }
                .frame(width: 160, height: 76)
                Text(verbatim: "\(selections)/\(previews)")
                    .accessibilityIdentifier("counts-\(name)")
                    .accessibilityValue(Text(verbatim: lastPreviewPoint.map { "Preview at \($0)" } ?? "No preview"))
            }
        }
    }
}
#endif
