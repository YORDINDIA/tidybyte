import AVFoundation
import SwiftUI

/// The part of a video the trim editor keeps, in seconds. Pure value logic,
/// so the clamping rules are unit-tested without a player.
struct TrimSelection: Equatable, Sendable {
    /// Shortest clip the editor allows, unless the video itself is shorter.
    static let minimumLength: Double = 1
    /// One frame at 30 fps: closer than this to an edge counts as the edge.
    static let edgeTolerance: Double = 1.0 / 30

    let duration: Double
    private(set) var start: Double
    private(set) var end: Double

    init(duration: Double) {
        let total = duration.isFinite ? max(0, duration) : 0
        self.duration = total
        start = 0
        end = total
    }

    var minLength: Double { min(Self.minimumLength, duration) }
    var length: Double { end - start }
    /// The length as shown: whole seconds between the shown endpoints, so
    /// the header always matches the "0:09 – 0:17" range line.
    var shownLength: Double { end.rounded(.down) - start.rounded(.down) }

    /// True while the selection is still the whole video: nothing to save.
    var isFullLength: Bool {
        start <= Self.edgeTolerance && end >= duration - Self.edgeTolerance
    }

    mutating func moveStart(to time: Double) {
        start = min(max(0, time), end - minLength)
    }

    mutating func moveEnd(to time: Double) {
        end = max(min(duration, time), start + minLength)
    }

    /// `time` limited to the selection, for the playhead.
    func clamp(_ time: Double) -> Double {
        min(max(time, start), end)
    }

    /// The clip's size, assuming a constant bitrate. Passthrough keeps the
    /// bitrate, so this is close; a re-encode can differ.
    func estimatedBytes(originalSize: Int64) -> Int64 {
        guard duration > 0, originalSize > 0 else { return 0 }
        return Int64(Double(originalSize) * length / duration)
    }

    var timeRange: CMTimeRange {
        CMTimeRange(
            start: CMTime(seconds: start, preferredTimescale: 600),
            end: CMTime(seconds: end, preferredTimescale: 600)
        )
    }

    // MARK: Timeline geometry

    /// The time under `x` on a track `width` points wide, clamped to the video.
    static func time(atX x: CGFloat, width: CGFloat, duration: Double) -> Double {
        guard width > 0, duration > 0 else { return 0 }
        return min(max(Double(x / width) * duration, 0), duration)
    }

    static func x(at time: Double, width: CGFloat, duration: Double) -> CGFloat {
        guard duration > 0 else { return 0 }
        return CGFloat(min(max(time / duration, 0), 1)) * width
    }

    /// `m:ss`, or `h:mm:ss` past an hour, like the duration on the cards.
    static func clock(_ seconds: Double) -> String {
        let total = Int(max(0, seconds.isFinite ? seconds : 0).rounded(.down))
        let hours = total / 3600, minutes = (total % 3600) / 60, secs = total % 60
        return hours > 0
            ? String(format: "%d:%02d:%02d", hours, minutes, secs)
            : String(format: "%d:%02d", minutes, secs)
    }
}

/// What the trim editor did, reported to the screen that opened it.
enum TrimOutcome: Sendable {
    /// The clip was saved and the original deleted.
    case replaced(TrimResult)
    /// The clip was saved next to the original.
    case savedNew(TrimResult)
    /// Replace was chosen, but the original stayed (the user tapped Don't
    /// Allow, or the delete failed). The clip is saved.
    case originalKept(TrimResult)

    var result: TrimResult {
        switch self {
        case .replaced(let result), .savedNew(let result), .originalKept(let result): result
        }
    }

    /// The confirmation the opening screen shows.
    var message: String {
        switch self {
        case .replaced(let result):
            result.freedBytes > 0
                ? L10n.format("Trimmed. Freed %@.", result.freedBytes.formattedFileSize)
                : L10n.string("Trimmed. The original is in Recently Deleted.")
        case .savedNew:
            L10n.string("Clip saved to your library.")
        case .originalKept:
            L10n.string("Clip saved. The original is still in your library.")
        }
    }
}

@Observable
@MainActor
final class VideoTrimViewModel {
    enum LoadState: Equatable {
        case loading
        case ready
        case failed(String)
    }

    enum SavePhase: Equatable {
        case idle
        case saving(progress: Float)
        case removingOriginal
    }

    static let thumbnailCount = 10

    let asset: AssetSummary
    private let service: VideoCompressionService

    private(set) var loadState: LoadState = .loading
    private(set) var selection = TrimSelection(duration: 0)
    private(set) var currentTime: Double = 0
    private(set) var isPlaying = false
    private(set) var thumbnails: [CGImage?] = []
    /// Passthrough cannot write this video (slow-motion), so saving re-encodes.
    private(set) var needsReencode = false
    private(set) var savePhase: SavePhase = .idle
    var errorMessage: String?
    private(set) var player: AVPlayer?

    @ObservationIgnored private var video: UncheckedSendableBox<AVAsset>?
    @ObservationIgnored private var timeObserver: Any?
    @ObservationIgnored private var saveTask: Task<TrimResult, Error>?
    @ObservationIgnored private var isTornDown = false
    @ObservationIgnored private var previousAudio: (category: AVAudioSession.Category, mode: AVAudioSession.Mode)?

    init(asset: AssetSummary, service: VideoCompressionService) {
        self.asset = asset
        self.service = service
    }

    var isSaving: Bool { savePhase != .idle }
    var canSave: Bool { loadState == .ready && !selection.isFullLength && !isSaving }

    // MARK: - Loading

    func load() async {
        guard video == nil else { return }
        loadState = .loading
        let load = await service.loadVideo(assetId: asset.id)
        if let error = VideoCompressionService.loadError(for: load) {
            loadState = .failed(error.localizedDescription)
            return
        }
        guard case .loaded(let box) = load, !Task.isCancelled else { return }
        await prepare(box)
    }

    /// Builds the player for a loaded video. Internal, not private, so tests can
    /// run it without a photo library.
    func prepare(_ box: UncheckedSendableBox<AVAsset>) async {
        video = box

        let loadedDuration = (try? await box.value.load(.duration).seconds) ?? 0
        // `teardown` runs once, so a player made after it would keep its time
        // observer. "Try Again" loads in a task that closing does not cancel.
        guard !Task.isCancelled, !isTornDown else { return }
        selection = TrimSelection(duration: loadedDuration > 0 ? loadedDuration : asset.duration)

        let item = AVPlayerItem(asset: box.value)
        let player = AVPlayer(playerItem: item)
        player.actionAtItemEnd = .pause
        timeObserver = player.addPeriodicTimeObserver(
            forInterval: CMTime(value: 1, timescale: 30), queue: .main
        ) { [weak self] time in
            MainActor.assumeIsolated { self?.tick(time.seconds) }
        }
        self.player = player
        updatePlaybackEnd()
        loadState = .ready

        needsReencode = await VideoCompressionService.trimNeedsReencode(box)
        await loadThumbnails(from: box)
    }

    func retry() async {
        guard case .failed = loadState else { return }
        await load()
    }

    private func loadThumbnails(from box: UncheckedSendableBox<AVAsset>) async {
        let count = Self.thumbnailCount
        guard selection.duration > 0 else { return }
        let generator = AVAssetImageGenerator(asset: box.value)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: 240, height: 240)
        // Any frame near the slot is fine for a filmstrip, and much faster.
        let tolerance = CMTime(seconds: selection.duration / Double(count * 2), preferredTimescale: 600)
        generator.requestedTimeToleranceBefore = tolerance
        generator.requestedTimeToleranceAfter = tolerance
        let times = (0..<count).map {
            CMTime(seconds: selection.duration * (Double($0) + 0.5) / Double(count), preferredTimescale: 600)
        }
        var images = [CGImage?](repeating: nil, count: count)
        for await result in generator.images(for: times) {
            guard !Task.isCancelled else { return }
            if let index = times.firstIndex(of: result.requestedTime), let image = try? result.image {
                images[index] = image
                thumbnails = images
            }
        }
    }

    // MARK: - Playback

    private func tick(_ seconds: Double) {
        guard seconds.isFinite else { return }
        currentTime = seconds
        if isPlaying, seconds >= selection.end - TrimSelection.edgeTolerance {
            player?.pause()
            isPlaying = false
        }
    }

    func togglePlay() {
        guard let player else { return }
        if isPlaying {
            pause()
            return
        }
        // Play from the start grip when the playhead is at the end or outside.
        if currentTime >= selection.end - TrimSelection.edgeTolerance || currentTime < selection.start {
            seek(to: selection.start)
        }
        player.play()
        isPlaying = true
    }

    func pause() {
        player?.pause()
        isPlaying = false
    }

    func moveStart(to time: Double) {
        pause()
        selection.moveStart(to: time)
        updatePlaybackEnd()
        seek(to: selection.start)
    }

    func moveEnd(to time: Double) {
        pause()
        selection.moveEnd(to: time)
        updatePlaybackEnd()
        seek(to: selection.end)
    }

    func scrub(to time: Double) {
        pause()
        seek(to: selection.clamp(time))
    }

    /// Exact seek: the frame under a grip is the frame the clip starts or ends on.
    private func seek(to time: Double) {
        currentTime = time
        player?.seek(to: CMTime(seconds: time, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
    }

    private func updatePlaybackEnd() {
        player?.currentItem?.forwardPlaybackEndTime = CMTime(seconds: selection.end, preferredTimescale: 600)
    }

    // MARK: - Audio

    /// `.playback` so the preview has sound with the Ring/Silent switch on
    /// silent, as in Photos. The app's default category is restored on close.
    func activateAudio() {
        let session = AVAudioSession.sharedInstance()
        previousAudio = (session.category, session.mode)
        try? session.setCategory(.playback, mode: .moviePlayback)
        try? session.setActive(true)
    }

    func teardown() {
        isTornDown = true
        pause()
        saveTask?.cancel()
        if let timeObserver { player?.removeTimeObserver(timeObserver) }
        timeObserver = nil
        player?.replaceCurrentItem(with: nil)
        player = nil
        let session = AVAudioSession.sharedInstance()
        try? session.setActive(false, options: .notifyOthersOnDeactivation)
        if let previousAudio {
            try? session.setCategory(previousAudio.category, mode: previousAudio.mode)
        }
    }

    // MARK: - Saving

    /// Saves the selection as a new clip, then, for Replace, asks the
    /// opening screen to delete the original. Nil when cancelled or failed;
    /// a failure sets `errorMessage` and the editor stays open.
    func save(replace: Bool, deleteOriginal: ((TrimResult) async -> Bool)?) async -> TrimOutcome? {
        guard canSave, let video else { return nil }
        pause()
        errorMessage = nil
        savePhase = .saving(progress: 0)
        let task = Task { [service, asset, selection] in
            try await service.trimVideo(assetId: asset.id, asset: video, range: selection.timeRange) { progress in
                if case .saving = self.savePhase { self.savePhase = .saving(progress: progress) }
            }
        }
        saveTask = task
        defer {
            saveTask = nil
            savePhase = .idle
        }
        let result: TrimResult
        do {
            result = try await task.value
        } catch {
            if let error = error as? CompressionError, case .cancelled = error { return nil }
            errorMessage = error.localizedDescription
            return nil
        }
        guard replace, let deleteOriginal else { return .savedNew(result) }
        savePhase = .removingOriginal
        return await deleteOriginal(result) ? .replaced(result) : .originalKept(result)
    }

    func cancelSave() {
        saveTask?.cancel()
    }
}
