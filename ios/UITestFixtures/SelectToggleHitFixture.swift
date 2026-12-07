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

        private var name: String { overPhoto ? "grid" : "list" }

        var body: some View {
            VStack {
                ZStack {
                    Color.gray.contentShape(Rectangle()).onTapGesture { previews += 1 }
                    SelectToggle(isSelected: !selections.isMultiple(of: 2), itemName: "photo", overPhoto: overPhoto) {
                        selections += 1
                    }
                    .accessibilityIdentifier("select-\(name)")
                }
                .frame(width: 160, height: 76)
                Text(verbatim: "\(selections)/\(previews)")
                    .accessibilityIdentifier("counts-\(name)")
            }
        }
    }
}
#endif
