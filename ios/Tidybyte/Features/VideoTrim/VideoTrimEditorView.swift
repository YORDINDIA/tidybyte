import AVFoundation
import SwiftUI
import UIKit

/// Full-screen trim editor: the video, a filmstrip with a start and an end
/// grip, and Save. Save asks Replace Original or Save as New Clip, like Photos.
///
/// The clip is always saved first. For Replace, `deleteOriginal` then deletes
/// the original through the opening screen, so that screen's list, stats and
/// ledger update the same way as for its own Delete. Without it (a screen
/// that cannot delete), only Save as New Clip is offered.
struct VideoTrimEditorView: View {
    let deleteOriginal: ((TrimResult) async -> Bool)?
    let onFinish: (TrimOutcome) -> Void

    @State private var model: VideoTrimViewModel
    @State private var showSaveOptions = false
    @Environment(\.dismiss) private var dismiss

    init(
        asset: AssetSummary,
        service: VideoCompressionService = VideoCompressionService(photoService: .shared),
        deleteOriginal: ((TrimResult) async -> Bool)?,
        onFinish: @escaping (TrimOutcome) -> Void
    ) {
        self.deleteOriginal = deleteOriginal
        self.onFinish = onFinish
        _model = State(initialValue: VideoTrimViewModel(asset: asset, service: service))
    }

    var body: some View {
        VStack(spacing: 0) {
            topBar
                .padding(.horizontal, Spacing.lg)
                .padding(.top, Spacing.sm)

            videoArea
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .padding(.vertical, Spacing.md)

            if model.loadState == .ready {
                controls
                    .readableWidth(700)
                    .padding(.horizontal, Spacing.lg)
                    .padding(.bottom, Spacing.lg)
            }
        }
        .background(Color.black.ignoresSafeArea())
        .preferredColorScheme(.dark)
        .safeAreaInset(edge: .top, spacing: 0) {
            if let message = model.errorMessage {
                ToolErrorBanner(message: .runtimeText(message), onDismiss: { model.errorMessage = nil })
                    .padding(.horizontal, Spacing.lg)
                    .padding(.vertical, Spacing.sm)
            }
        }
        .task { await model.load() }
        .onAppear { model.activateAudio() }
        .onDisappear { model.teardown() }
        .confirmationDialog("Save Trimmed Video", isPresented: $showSaveOptions, titleVisibility: .visible) {
            if deleteOriginal != nil {
                Button("Replace Original", role: .destructive) { save(replace: true) }
            }
            Button("Save as New Clip") { save(replace: false) }
            Button("Cancel", role: .cancel) {}
        } message: {
            if deleteOriginal != nil {
                Text("Replace Original moves the original to Recently Deleted for 30 days.")
            } else {
                Text("The clip is saved next to the original.")
            }
        }
    }

    private func save(replace: Bool) {
        Task {
            guard let outcome = await model.save(replace: replace, deleteOriginal: deleteOriginal) else { return }
            HapticHelper.notification(.success)
            onFinish(outcome)
            dismiss()
        }
    }

    // MARK: - Top bar

    private var topBar: some View {
        HStack {
            Button("Cancel") {
                HapticHelper.impact(.light)
                dismiss()
            }
            .frame(minHeight: 44)
            .disabled(model.isSaving)

            Spacer()

            if model.loadState == .ready {
                VStack(spacing: 0) {
                    Text(verbatim: TrimSelection.clock(model.selection.shownLength))
                        .font(.headline.monospacedDigit())
                        .foregroundStyle(.white)
                    Text("of \(TrimSelection.clock(model.selection.duration))")
                        .font(.caption.monospacedDigit())
                        .foregroundStyle(.white.opacity(0.7))
                }
                .accessibilityElement(children: .combine)
                .accessibilityLabel("Clip length")
                .accessibilityValue("\(TrimSelection.clock(model.selection.shownLength)) of \(TrimSelection.clock(model.selection.duration))")
            }

            Spacer()

            Button {
                HapticHelper.impact(.light)
                model.pause()
                showSaveOptions = true
            } label: {
                Text("Save").bold()
            }
            .frame(minHeight: 44)
            .disabled(!model.canSave)
        }
        // Tint, not foregroundStyle: a fixed foreground color would hide
        // the disabled state of Save.
        .tint(.white)
    }

    // MARK: - Video

    @ViewBuilder
    private var videoArea: some View {
        switch model.loadState {
        case .loading:
            VStack(spacing: Spacing.md) {
                ProgressView().tint(.white)
                Text(model.asset.isLocallyAvailable ? "Loading video…" : "Downloading from iCloud…")
                    .font(.subheadline)
                    .foregroundStyle(.white.opacity(0.7))
            }
        case .failed(let message):
            VStack(spacing: Spacing.md) {
                Image(systemName: "video.slash")
                    .font(.largeTitle)
                    .foregroundStyle(.white.opacity(0.6))
                Text(verbatim: message)
                    .font(.subheadline)
                    .foregroundStyle(.white.opacity(0.8))
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, Spacing.xxl)
                Button("Try Again") { Task { await model.retry() } }
                    .font(.headline)
                    .foregroundStyle(.white)
                    .frame(minHeight: 44)
            }
        case .ready:
            if let player = model.player {
                PlayerLayerView(player: player)
                    .contentShape(Rectangle())
                    .onTapGesture { model.togglePlay() }
                    .accessibilityHidden(true)
            }
        }
    }

    // MARK: - Controls

    private var controls: some View {
        VStack(alignment: .leading, spacing: Spacing.md) {
            // 20 pt gap: the start grip's touch area reaches 20 pt past the
            // strip, so it must not cover the play button.
            HStack(spacing: Spacing.xl) {
                Button {
                    model.togglePlay()
                } label: {
                    Image(systemName: model.isPlaying ? "pause.fill" : "play.fill")
                        .font(.title2)
                        .foregroundStyle(.white)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(model.isSaving)
                .accessibilityLabel(model.isPlaying ? "Pause" : "Play selection")

                TrimTimeline(model: model)
                    .frame(height: TrimTimeline.height)
                    .disabled(model.isSaving)
            }

            if model.isSaving {
                saveProgress
            } else {
                infoLine
            }
        }
    }

    private var infoLine: some View {
        VStack(alignment: .leading, spacing: Spacing.xs) {
            HStack(alignment: .firstTextBaseline) {
                Text(verbatim: "\(TrimSelection.clock(model.selection.start)) – \(TrimSelection.clock(model.selection.end))")
                    .font(.footnote.monospacedDigit())
                    .foregroundStyle(.white)
                Spacer(minLength: Spacing.md)
                let bytes = model.selection.estimatedBytes(originalSize: model.asset.fileSize)
                if bytes > 0, !model.selection.isFullLength {
                    Text("New clip about \(bytes.formattedFileSize)")
                        .font(.footnote)
                        .foregroundStyle(.white.opacity(0.7))
                        .multilineTextAlignment(.trailing)
                }
            }
            if model.needsReencode {
                Text("This video re-encodes when saved, so the clip can look slightly different.")
                    .font(.caption)
                    .foregroundStyle(.white.opacity(0.7))
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(.leading, 44 + Spacing.xl)
    }

    private var saveProgress: some View {
        VStack(alignment: .leading, spacing: Spacing.sm) {
            if case .saving(let progress) = model.savePhase {
                ProgressView(value: Double(progress))
                    .tint(.white)
            } else {
                ProgressView(value: 1.0)
                    .tint(.white)
            }
            HStack {
                Text(progressText)
                    .font(.footnote)
                    .foregroundStyle(.white.opacity(0.8))
                Spacer()
                if case .saving = model.savePhase {
                    Button("Cancel") { model.cancelSave() }
                        .font(.footnote.bold())
                        .foregroundStyle(.white)
                        .frame(minHeight: 44)
                        .accessibilityLabel("Cancel saving")
                }
            }
        }
        .padding(.leading, 44 + Spacing.xl)
    }

    private var progressText: LocalizedStringKey {
        switch model.savePhase {
        case .removingOriginal: "Removing the original…"
        default: model.needsReencode ? "Re-encoding at the highest quality…" : "Saving clip…"
        }
    }
}

// MARK: - Timeline

/// The filmstrip with the selection frame, the two grips and the playhead.
/// Always left to right: time does not mirror in Arabic or Hebrew.
private struct TrimTimeline: View {
    static let height: CGFloat = 56
    /// Visible width of a grip. Its touch area is 44 pt (see `gripHitWidth`).
    static let gripWidth: CGFloat = 16
    static let gripHitWidth: CGFloat = 44
    static let borderWidth: CGFloat = 3

    let model: VideoTrimViewModel

    /// Grip offset from the finger, captured when a grip drag starts, so the
    /// grip does not jump to put its edge under the finger.
    @State private var dragAnchor: CGFloat?

    var body: some View {
        GeometryReader { proxy in
            let grip = Self.gripWidth
            let track = max(proxy.size.width - grip * 2, 1)
            let height = proxy.size.height
            let selection = model.selection
            let startX = grip + TrimSelection.x(at: selection.start, width: track, duration: selection.duration)
            let endX = grip + TrimSelection.x(at: selection.end, width: track, duration: selection.duration)

            ZStack(alignment: .topLeading) {
                filmstrip(width: track, height: height)
                    .offset(x: grip)

                // Dimmed outside the selection.
                Rectangle()
                    .fill(.black.opacity(0.55))
                    .frame(width: max(startX - grip, 0), height: height)
                    .offset(x: grip)
                Rectangle()
                    .fill(.black.opacity(0.55))
                    .frame(width: max(grip + track - endX, 0), height: height)
                    .offset(x: endX)

                // Selection frame: top and bottom borders between the grips.
                VStack(spacing: 0) {
                    Rectangle().fill(.white).frame(height: Self.borderWidth)
                    Spacer(minLength: 0)
                    Rectangle().fill(.white).frame(height: Self.borderWidth)
                }
                .frame(width: max(endX - startX, 0), height: height)
                .offset(x: startX)
                .allowsHitTesting(false)

                playhead(x: grip + TrimSelection.x(at: model.currentTime, width: track, duration: selection.duration), height: height)

                gripView(leading: true, height: height)
                    .offset(x: startX - Self.gripHitWidth + 8)
                    .gesture(gripDrag(edgeX: startX, track: track) { model.moveStart(to: $0) })
                    .accessibilityElement()
                    .accessibilityLabel("Clip start")
                    .accessibilityValue(TrimSelection.clock(selection.start))
                    .accessibilityAdjustableAction { direction in
                        model.moveStart(to: selection.start + (direction == .increment ? 1 : -1))
                    }

                gripView(leading: false, height: height)
                    .offset(x: endX - 8)
                    .gesture(gripDrag(edgeX: endX, track: track) { model.moveEnd(to: $0) })
                    .accessibilityElement()
                    .accessibilityLabel("Clip end")
                    .accessibilityValue(TrimSelection.clock(selection.end))
                    .accessibilityAdjustableAction { direction in
                        model.moveEnd(to: selection.end + (direction == .increment ? 1 : -1))
                    }
            }
            .frame(width: proxy.size.width, height: height, alignment: .topLeading)
            .contentShape(Rectangle())
            // Below the grips: a touch on the strip moves the playhead there.
            .gesture(
                DragGesture(minimumDistance: 0, coordinateSpace: .named(Self.space))
                    .onChanged { value in
                        model.scrub(to: TrimSelection.time(atX: value.location.x - grip, width: track, duration: selection.duration))
                    }
            )
            .coordinateSpace(name: Self.space)
            .accessibilityElement(children: .contain)
        }
        .environment(\.layoutDirection, .leftToRight)
    }

    private static let space = "trimTimeline"

    private func filmstrip(width: CGFloat, height: CGFloat) -> some View {
        let count = VideoTrimViewModel.thumbnailCount
        let thumbnails = model.thumbnails
        return HStack(spacing: 0) {
            ForEach(0..<count, id: \.self) { index in
                ZStack {
                    Color.white.opacity(0.08)
                    if index < thumbnails.count, let image = thumbnails[index] {
                        Image(decorative: image, scale: 1)
                            .resizable()
                            .aspectRatio(contentMode: .fill)
                    }
                }
                .frame(width: width / CGFloat(count), height: height)
                .clipped()
            }
        }
        .frame(width: width, height: height)
        .clipShape(RoundedRectangle(cornerRadius: 4))
        .accessibilityHidden(true)
    }

    private func playhead(x: CGFloat, height: CGFloat) -> some View {
        Capsule()
            .fill(.white)
            .overlay(Capsule().stroke(.black.opacity(0.35), lineWidth: 1))
            .frame(width: 4, height: height + 8)
            .offset(x: x - 2, y: -4)
            .allowsHitTesting(false)
            .accessibilityElement()
            .accessibilityLabel("Playhead")
            .accessibilityValue(TrimSelection.clock(model.currentTime))
            .accessibilityAdjustableAction { direction in
                model.scrub(to: model.currentTime + (direction == .increment ? 1 : -1))
            }
    }

    /// A 44 pt touch area with the visible grip on the side that meets the
    /// selection; the rest of the touch area extends outward, so two grips
    /// that sit close together never cover each other.
    private func gripView(leading: Bool, height: CGFloat) -> some View {
        let shape = UnevenRoundedRectangle(
            topLeadingRadius: leading ? 6 : 0, bottomLeadingRadius: leading ? 6 : 0,
            bottomTrailingRadius: leading ? 0 : 6, topTrailingRadius: leading ? 0 : 6
        )
        return ZStack(alignment: leading ? .trailing : .leading) {
            Color.clear
            shape
                .fill(.white)
                .frame(width: Self.gripWidth, height: height)
                .overlay {
                    Capsule()
                        .fill(.black.opacity(0.55))
                        .frame(width: 3, height: 18)
                }
                .padding(leading ? .trailing : .leading, 8)
        }
        .frame(width: Self.gripHitWidth, height: height)
        .contentShape(Rectangle())
    }

    /// Converts a grip drag to a time. `edgeX` is the selection edge the grip
    /// sits on, in the timeline's coordinate space.
    private func gripDrag(edgeX: CGFloat, track: CGFloat, move: @escaping (Double) -> Void) -> some Gesture {
        DragGesture(minimumDistance: 0, coordinateSpace: .named(Self.space))
            .onChanged { value in
                if dragAnchor == nil {
                    dragAnchor = edgeX - value.startLocation.x
                    HapticHelper.selection()
                }
                let x = value.location.x + (dragAnchor ?? 0) - Self.gripWidth
                move(TrimSelection.time(atX: x, width: track, duration: model.selection.duration))
            }
            .onEnded { _ in dragAnchor = nil }
    }
}

// MARK: - Player layer

/// A bare `AVPlayerLayer`: no system controls, which would scrub outside the
/// selection.
private struct PlayerLayerView: UIViewRepresentable {
    let player: AVPlayer

    func makeUIView(context: Context) -> PlayerView {
        let view = PlayerView()
        view.playerLayer.videoGravity = .resizeAspect
        view.playerLayer.player = player
        return view
    }

    func updateUIView(_ view: PlayerView, context: Context) {
        if view.playerLayer.player !== player { view.playerLayer.player = player }
    }

    final class PlayerView: UIView {
        override static var layerClass: AnyClass { AVPlayerLayer.self }
        // swiftlint:disable:next force_cast
        var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
    }
}
