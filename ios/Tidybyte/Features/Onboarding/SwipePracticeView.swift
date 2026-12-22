import SwiftUI

/// The lesson has no library, session or permission dependencies. Keep the
/// direction resolver shared with the real deck, including its RTL policy.
struct SwipePracticeView: View {
    @Environment(\.layoutDirection) private var layoutDirection
    @Environment(\.accessibilityReduceMotion) private var systemReduceMotion
    @Environment(\.reduceSwipeMotion) private var reduceSwipeMotion
    @Environment(\.dynamicTypeSize) private var typeSize
    @GestureState private var drag: CGSize = .zero
    @State private var result: SwipeDirection?

    private var reduceMotion: Bool { systemReduceMotion || reduceSwipeMotion }
    private var isRTL: Bool { layoutDirection == .rightToLeft }

    var body: some View {
        let arrows = OnboardingView.gesturePreviewArrows(isRightToLeft: isRTL)
        let layout = typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(spacing: Spacing.sm))
            : AnyLayout(HStackLayout(alignment: .top, spacing: Spacing.sm))

        VStack(spacing: Spacing.md) {
            sample
                .frame(maxWidth: 224)
                .frame(height: 132)
                .padding(.vertical, Spacing.sm)
                .accessibilityElement(children: .ignore)
                .accessibilityAddTraits(.isImage)
                .accessibilityLabel("Preview photo")
                .accessibilityValue(selectionDescription)
                .accessibilityIdentifier("practice.photo")
                .accessibilityAction(named: Text("Marked for deletion")) { practice(.delete) }
                .accessibilityAction(named: Text("Choose Album")) { practice(.album) }
                .accessibilityAction(named: Text("Keep")) { practice(.keep) }

            layout {
                choice(.delete, arrow: arrows.delete, title: "Marked for deletion", color: .destructiveFill)
                choice(.album, arrow: "arrow.up", title: "Choose Album", color: .actionFill)
                choice(.keep, arrow: arrows.keep, title: "Keep", color: .successFill)
            }
        }
    }

    private var selectionDescription: Text {
        switch result {
        case .delete: Text("Marked for deletion")
        case .album: Text("Choose Album")
        case .keep: Text("Kept")
        case .skip, nil: Text(verbatim: "")
        }
    }

    private var sample: some View {
        GeometryReader { proxy in
            ZStack {
                RoundedRectangle(cornerRadius: CornerRadius.large)
                    .fill(Color.indigo.opacity(0.22))
                    .rotationEffect(.degrees(-5))
                PracticeLandscape()
                    .clipShape(RoundedRectangle(cornerRadius: CornerRadius.large))
                    .overlay {
                        if let result, drag == .zero {
                            stamp(result)
                        }
                    }
                    .rotationEffect(.degrees(reduceMotion ? 0 : Double(drag.width / 14)))
                    .offset(x: reduceMotion ? 0 : drag.width / 4, y: reduceMotion ? 0 : drag.height / 4)
            }
            .contentShape(Rectangle())
            .highPriorityGesture(DragGesture(minimumDistance: 8, coordinateSpace: .global)
                .updating($drag) { value, state, _ in state = value.translation }
                .onEnded { value in
                    if let direction = SwipeDirection.resolve(
                        translation: value.translation,
                        predicted: value.predictedEndTranslation,
                        cardWidth: proxy.size.width,
                        cardHeight: proxy.size.height,
                        isRightToLeft: isRTL
                    ) {
                        practice(direction)
                    }
                })
        }
    }

    @ViewBuilder
    private func stamp(_ direction: SwipeDirection) -> some View {
        switch direction {
        case .delete: badge("xmark", color: .destructiveFill)
        case .keep: badge("checkmark", color: .successFill)
        case .album: badge("folder.badge.plus", color: .actionFill)
        case .skip: EmptyView()
        }
    }

    private func badge(_ symbol: String, color: Color) -> some View {
        Image(systemName: symbol)
            .font(.system(size: 26, weight: .bold))
            .frame(width: 58, height: 58)
            .foregroundStyle(.white)
            .background(color, in: Circle())
            .overlay(Circle().stroke(.white, lineWidth: 3))
    }

    private func choice(_ direction: SwipeDirection, arrow: String, title: LocalizedStringKey, color: Color) -> some View {
        let layout = typeSize.isAccessibilitySize
            ? AnyLayout(HStackLayout(spacing: Spacing.sm))
            : AnyLayout(VStackLayout(spacing: Spacing.xs))
        return Button {
            practice(direction)
        } label: {
            layout {
                Image(systemName: arrow)
                    .environment(\.layoutDirection, .leftToRight)
                    .font(.headline.bold())
                    .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
                    .foregroundStyle(.white)
                    .scaledSquare(36)
                    .background(color, in: Circle())
                    .accessibilityHidden(true)
                Text(title)
                    .font(.caption.bold())
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, minHeight: 44, alignment: typeSize.isAccessibilitySize ? .leading : .center)
            .padding(.vertical, Spacing.sm)
            .background(result == direction ? color.opacity(0.12) : .clear, in: RoundedRectangle(cornerRadius: CornerRadius.medium))
            .overlay {
                if result == direction {
                    RoundedRectangle(cornerRadius: CornerRadius.medium).strokeBorder(color, lineWidth: 2)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(result == direction ? .isSelected : [])
        .accessibilityIdentifier("practice.\(direction)")
    }

    private func practice(_ direction: SwipeDirection) {
        HapticHelper.impact(.light)
        withAnimation(reduceMotion ? nil : .easeOut(duration: 0.16)) {
            result = direction
        }
    }
}

/// A stylized sunset, drawn locally even on a fresh install with no Photos access.
private struct PracticeLandscape: View {
    var body: some View {
        Canvas { context, size in
            let w = size.width, h = size.height
            context.fill(Path(CGRect(origin: .zero, size: size)), with: .linearGradient(
                Gradient(colors: [Color(red: 0.24, green: 0.39, blue: 0.87), .pink, .orange]),
                startPoint: .zero, endPoint: CGPoint(x: 0, y: h)
            ))
            context.fill(Path(ellipseIn: CGRect(x: w * 0.61, y: h * 0.23, width: 46, height: 46)), with: .color(.yellow))
            for layer in 0..<3 {
                let y = h * (0.54 + CGFloat(layer) * 0.14)
                var hill = Path()
                hill.move(to: CGPoint(x: 0, y: y))
                hill.addCurve(to: CGPoint(x: w, y: y - 10),
                              control1: CGPoint(x: w * 0.35, y: y + (layer == 1 ? 64 : -60)),
                              control2: CGPoint(x: w * 0.65, y: y + (layer == 1 ? -70 : 48)))
                hill.addLine(to: CGPoint(x: w, y: h))
                hill.addLine(to: CGPoint(x: 0, y: h))
                hill.closeSubpath()
                context.fill(hill, with: .color(Color(red: 0.10, green: 0.09, blue: 0.34).opacity(0.5)))
            }
        }
    }
}
