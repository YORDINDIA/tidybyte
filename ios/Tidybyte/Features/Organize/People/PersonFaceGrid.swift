import SwiftUI

/// The faces of one page. A tap marks a face as wrong: it is veiled and crossed out.
/// Faces not marked are confirmed when the page is committed.
struct PersonFaceGrid: View {
    let faces: [FaceItem]
    let markedWrong: Set<String>
    let onToggle: (String) -> Void
    let crop: @MainActor @Sendable (FaceItem) async -> UIImage?

    private let columns = [GridItem(.adaptive(minimum: 88), spacing: Spacing.md)]

    var body: some View {
        LazyVGrid(columns: columns, spacing: Spacing.lg) {
            ForEach(faces) { face in
                let isWrong = markedWrong.contains(face.key)
                Button {
                    onToggle(face.key)
                } label: {
                    FaceCropView(face: face, crop: crop)
                        .overlay {
                            if isWrong {
                                Circle()
                                    .fill(Color.black.opacity(0.5))
                                    .overlay {
                                        Image(systemName: "xmark")
                                            .font(.title2.weight(.semibold))
                                            .foregroundStyle(.white)
                                    }
                            }
                        }
                }
                .buttonStyle(.plain)
                .accessibilityLabel(L10n.string("Face"))
                .accessibilityValue(isWrong ? L10n.string("Marked wrong") : L10n.string("Match"))
                .accessibilityAddTraits(.isToggle)
            }
        }
    }
}
