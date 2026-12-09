import Foundation
import Observation

/// Shared scan lifecycle for the cleanup tools (C1/C2/C16).
enum ScanState: Equatable {
    case idle
    case scanning(Float)
    case completed
}

struct ScanSessionSnapshot: Equatable, Identifiable {
    let tool: CleanupTool
    var progress: Float
    var isDetached: Bool

    var id: CleanupTool { tool }
}

/// Keeps an in-flight cleanup scan alive while its navigation destination is
/// away from the screen. Completed results still belong to the view models and
/// `SavedScanStore`.
@MainActor
@Observable
final class ScanSessionCoordinator {
    static let shared = ScanSessionCoordinator()

    private(set) var sessions: [CleanupTool: ScanSessionSnapshot] = [:]
    private var runnerByTool: [CleanupTool: ScanRunner] = [:]
    private var toolByRunner: [ObjectIdentifier: CleanupTool] = [:]
    private var visibleTool: CleanupTool?

    func session(for tool: CleanupTool) -> ScanSessionSnapshot? {
        sessions[tool]
    }

    func isRunning(_ tool: CleanupTool) -> Bool {
        sessions[tool] != nil
    }

    func attach(_ tool: CleanupTool) {
        visibleTool = tool
        guard var session = sessions[tool] else { return }
        session.isDetached = false
        sessions[tool] = session
    }

    func detach(_ tool: CleanupTool) {
        guard var session = sessions[tool] else {
            if visibleTool == tool { visibleTool = nil }
            return
        }
        session.isDetached = true
        sessions[tool] = session
        if visibleTool == tool { visibleTool = nil }
    }

    func prepareForNavigation(from oldPath: [CleanupTool], to newPath: [CleanupTool]) {
        let oldVisible = oldPath.last
        let newVisible = newPath.last
        if oldVisible != newVisible, let oldVisible {
            detach(oldVisible)
        }
        guard let newVisible else { return }
        // A running session remains detached until the continuation host
        // renders it. A new destination gets the registration slot for its
        // next ScanRunner.start call.
        if !isRunning(newVisible) {
            attach(newVisible)
        } else {
            visibleTool = newVisible
        }
    }

    func prepareForTabChange(from oldTab: AppTab, to newTab: AppTab, path: [CleanupTool]) {
        guard oldTab != newTab else { return }
        if oldTab == .cleanup, let tool = path.last {
            detach(tool)
        }
        if newTab == .cleanup, let tool = path.last, !isRunning(tool) {
            attach(tool)
        }
    }

    func shouldPreserve(_ runner: ScanRunner) -> Bool {
        guard let tool = toolByRunner[ObjectIdentifier(runner)] else { return false }
        return sessions[tool]?.isDetached == true
    }

    func didStart(_ runner: ScanRunner) {
        guard let tool = visibleTool else { return }
        if let previous = runnerByTool.updateValue(runner, forKey: tool) {
            toolByRunner.removeValue(forKey: ObjectIdentifier(previous))
        }
        toolByRunner[ObjectIdentifier(runner)] = tool
        sessions[tool] = ScanSessionSnapshot(tool: tool, progress: 0, isDetached: false)
    }

    func didProgress(_ runner: ScanRunner, progress: Float) {
        guard let tool = toolByRunner[ObjectIdentifier(runner)], var session = sessions[tool] else { return }
        session.progress = min(max(progress, 0), 1)
        sessions[tool] = session
    }

    func didFinish(_ runner: ScanRunner) {
        remove(runner)
    }

    func didCancel(_ runner: ScanRunner) {
        remove(runner)
    }

    func startOver(_ tool: CleanupTool) {
        if let checkpointName = tool.scanCheckpointName {
            SavedScanStore.removeCheckpoint(name: checkpointName)
        }
        guard let runner = runnerByTool[tool] else {
            sessions.removeValue(forKey: tool)
            return
        }
        runner.forceCancel()
    }

    private func remove(_ runner: ScanRunner) {
        let identity = ObjectIdentifier(runner)
        guard let tool = toolByRunner.removeValue(forKey: identity) else { return }
        runnerByTool.removeValue(forKey: tool)
        sessions.removeValue(forKey: tool)
    }
}

private extension CleanupTool {
    var scanCheckpointName: String? {
        switch self {
        case .duplicates: "duplicates"
        case .similar: "similar"
        case .blurry: "blurry"
        case .smartCategories: "smartCategories"
        case .textPhotos: "textPhotos"
        default: nil
        }
    }
}

/// Owns a cancellable scan task plus a generation token, so the two races that
/// plagued the per-VM `scanTask` pattern are structurally impossible:
///
/// - **Clobber (C1):** a cancelled scan's completion wrapper used to stomp
///   `scanState` and nil the *new* scan's task handle, leaving an
///   uncancellable background scan. Here the wrapper can only clear the handle
///   if its token is still current.
/// - **Resurrection (C2):** a queued progress update used to flip the state
///   back to `.scanning` after cancel. Here every write is dropped once the
///   token is stale.
///
/// VMs route ALL scan-state writes through `update(_:_)` and guard final
/// result assignment with `isCurrent(_:)`.
@MainActor
@Observable
final class ScanRunner {
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var generation = 0
    private let interruptionGuard: ScanInterruptionGuard?

    /// The user paused this scan. The scan stops at its next `pace()` and waits
    /// there, keeping everything it has found; `resume()` lets it go on.
    private(set) var isPaused = false
    @ObservationIgnored private var pausedWaiters: [CheckedContinuation<Void, Never>] = []

    /// `name` identifies the tool for crash-loop protection: a scan that starts
    /// and is never ended (the process died) is counted, and after
    /// `ScanInterruptionGuard.maxAutoResumes` of them in a row the tool stops
    /// restarting itself when its screen opens. Starting it by hand still works.
    init(name: String? = nil) {
        interruptionGuard = name.map { ScanInterruptionGuard(tool: $0) }
    }

    func pause() {
        guard task != nil else { return }
        isPaused = true
    }

    func resume() {
        isPaused = false
        releasePausedWaiters()
    }

    func togglePause() {
        if isPaused { resume() } else { pause() }
    }

    private func releasePausedWaiters() {
        let waiters = pausedWaiters
        pausedWaiters = []
        for waiter in waiters { waiter.resume() }
    }

    /// Called by a scan between units of work. Waits while the user has paused
    /// the scan, then waits or slows as the device's heat, battery and memory
    /// require (`ScanGovernor`). Returns at once when the task is cancelled, so
    /// a paused scan can always be cancelled; the caller checks for that.
    func pace() async {
        if isPaused, !Task.isCancelled {
            await withTaskCancellationHandler {
                await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
                    pausedWaiters.append(continuation)
                }
            } onCancel: {
                Task { @MainActor [weak self] in self?.releasePausedWaiters() }
            }
        }
        guard !Task.isCancelled else { return }
        await ScanGovernor.shared.throttle()
    }

    /// False after repeated runs that never ended, so opening the screen does
    /// not start the scan that keeps killing the app.
    var mayAutoResume: Bool {
        interruptionGuard?.shouldAutoResume ?? true
    }

    /// True while a scan is in flight — re-entry guard and cancel visibility.
    var isRunning: Bool { task != nil }

    /// The token for the active run. Callers that need to persist state before
    /// requesting cancellation can pass this token to their guarded helper.
    var currentToken: Int? { task == nil ? nil : generation }

    /// A checkpoint read yields the actor. A fresh result or a scan started in
    /// the meantime owns the screen, even if the old checkpoint still exists.
    func resumeCheckpointIfAvailable(
        while eligible: @MainActor () -> Bool,
        load: @MainActor () async -> Bool,
        resume: @MainActor () -> Void
    ) async -> Bool {
        guard !Task.isCancelled, !isRunning, mayAutoResume, eligible(), await load() else { return false }
        guard !Task.isCancelled, !isRunning, eligible() else { return false }
        resume()
        return true
    }

    /// Starts `work` unless a scan is already running. `work` receives a token
    /// that identifies this run.
    func start(_ work: @escaping @MainActor (_ token: Int) async -> Void) {
        guard task == nil else { return }
        generation += 1
        let token = generation
        interruptionGuard?.scanStarted()
        isPaused = false
        ScanSessionCoordinator.shared.didStart(self)
        task = Task { [weak self] in
            await work(token)
            // Only the current run may release the slot — a cancelled run
            // finishing late must not erase a newer run's handle (C1).
            guard let self, self.generation == token else { return }
            self.interruptionGuard?.scanEnded()
            self.isPaused = false
            self.releasePausedWaiters()
            self.task = nil
            ScanSessionCoordinator.shared.didFinish(self)
        }
    }

    /// Runs `work` as a runner-owned run and awaits its completion, so callers
    /// like pull-to-refresh get the same generation token + `cancel()`
    /// coverage as `start` while suspending until the results land. Serializes
    /// behind an in-flight run instead of overlapping it; no-op when cancelled
    /// or when a newer run started while waiting.
    func run(_ work: @escaping @MainActor (_ token: Int) async -> Void) async {
        if let current = task {
            await current.value
        }
        guard !Task.isCancelled, task == nil else { return }
        start(work)
        await task?.value
    }

    /// Cancels the in-flight scan, if any. Callers set their own visible state
    /// (e.g. `scanState = .idle`) right after. Cancellation propagates to
    /// structured children of the run — keep scan work structured (cf.
    /// `AlbumMembershipLoader`); detached tasks would not observe it.
    @discardableResult
    func cancel() -> Bool {
        guard task != nil, !ScanSessionCoordinator.shared.shouldPreserve(self) else { return false }
        forceCancel()
        return true
    }

    /// Cancels a run even when it is detached from the navigation stack.
    fileprivate func forceCancel() {
        task?.cancel()
        if task != nil { interruptionGuard?.scanEnded() }
        isPaused = false
        releasePausedWaiters()
        task = nil
        ScanSessionCoordinator.shared.didCancel(self)
    }

    /// True when `token` still names the live scan.
    func isCurrent(_ token: Int) -> Bool {
        generation == token && task != nil
    }

    /// Applies `apply` only while `token` names the live scan. Progress updates
    /// that land after `cancel()` are dropped instead of resurrecting the
    /// scanning state with no scan behind it (C2).
    func update(_ token: Int, _ apply: @MainActor () -> Void) {
        guard isCurrent(token) else { return }
        apply()
    }

    func update(_ token: Int, progress: Float, _ apply: @MainActor () -> Void) {
        guard isCurrent(token) else { return }
        apply()
        ScanSessionCoordinator.shared.didProgress(self, progress: progress)
    }
}

/// Writes at most one periodic checkpoint per `minInterval`. A checkpoint of a
/// large scan is megabytes, so a write per batch of photos made the cost of
/// saving grow faster than the scan. Explicit saves (cancel, background) do not
/// go through the throttle.
struct CheckpointThrottle {
    let minInterval: Duration
    private var last: ContinuousClock.Instant?

    init(minInterval: Duration = .seconds(5)) {
        self.minInterval = minInterval
    }

    /// True when a write is due now. Counts the write when it is.
    mutating func shouldWrite(now: ContinuousClock.Instant = .now) -> Bool {
        if let last, now - last < minInterval { return false }
        last = now
        return true
    }

    mutating func reset() {
        last = nil
    }
}

/// Splits the scan of a large library into windows.
///
/// A library of 25,000 photos takes many minutes to analyze, and a user who
/// opens a tool usually wants the newest photos first. Past `minimumRemaining`
/// photos still to scan, a run analyzes `windowSize` of them and stops as a
/// finished, partial scan: its results are on screen and can be acted on, and
/// scrolling to the end of them (or the Scan More button) scans the next window.
/// A library that is small enough, or a last stretch that is short enough, is
/// scanned in one run, so nobody sees a window of a handful of photos.
enum ScanWindow {
    /// New photos analyzed by one windowed run.
    nonisolated static let windowSize = 1_000
    /// A run windows only when more than this many photos remain.
    nonisolated static let minimumRemaining = 2_500

    /// How many new photos this run should analyze, or nil for all of them.
    nonisolated static func budget(remaining: Int) -> Int? {
        remaining > minimumRemaining ? windowSize : nil
    }

    /// The index in `assets` at which a run that analyzes `budget` photos not in
    /// `processed` stops, or `assets.count` when `budget` is nil or not reached.
    /// Photos in `processed` are skipped over and do not count.
    nonisolated static func cutIndex(in assets: [String], skipping processed: Set<String>, budget: Int?) -> Int {
        guard let budget else { return assets.count }
        var taken = 0
        for (index, id) in assets.enumerated() where !processed.contains(id) {
            taken += 1
            if taken == budget { return index + 1 }
        }
        return assets.count
    }
}

/// Pure rules for resuming a scan from a checkpoint after the library moved on.
///
/// A checkpoint records the id list it scanned in order and a cursor: every id
/// before the cursor is finished. Photos added, removed or reordered since do
/// not invalidate that, so only the ids it did not finish are scanned again.
enum ScanResume {
    /// A checkpoint whose cursor points outside its own list is corrupt.
    nonisolated static func isUsable(cursor: Int, listCount: Int) -> Bool {
        cursor >= 0 && cursor <= listCount
    }

    /// The ids a checkpoint finished.
    nonisolated static func processedIds(in savedIds: [String], cursor: Int) -> Set<String> {
        guard isUsable(cursor: cursor, listCount: savedIds.count) else { return [] }
        return Set(savedIds.prefix(cursor))
    }

    /// A checkpoint is evidence about a specific version of an asset, not just
    /// its local identifier. Only the checkpoint's processed prefix can be
    /// reused. Older checkpoints can prove the versions of the results they
    /// saved; unversioned misses are analyzed once rather than silently skipped.
    nonisolated static func reusableIds(
        in savedIds: [String],
        cursor: Int,
        modificationDates: [Date?]?,
        current: [String: AssetSummary],
        legacyResultDates: () -> [String: Date?]
    ) -> Set<String> {
        guard isUsable(cursor: cursor, listCount: savedIds.count), cursor > 0 else { return [] }
        let legacy = modificationDates?.count == savedIds.count ? [:] : legacyResultDates()
        var reusable = Set<String>()
        reusable.reserveCapacity(min(cursor, current.count))
        for index in 0..<cursor {
            let id = savedIds[index]
            guard let asset = current[id] else { continue }
            let savedDate: Date?
            if let modificationDates, modificationDates.count == savedIds.count {
                savedDate = modificationDates[index]
            } else if let knownDate = legacy[id] {
                savedDate = knownDate
            } else {
                continue
            }
            if SavedScanStore.sameModification(savedDate, asset.modificationDate) {
                reusable.insert(id)
            }
        }
        return reusable
    }

    /// How many leading entries of `ids` are already processed. The new cursor:
    /// every entry before it is finished.
    nonisolated static func leadingProcessedCount(in ids: [String], processed: Set<String>) -> Int {
        guard !processed.isEmpty else { return 0 }
        var count = 0
        while count < ids.count, processed.contains(ids[count]) { count += 1 }
        return count
    }

    /// The results whose photo still exists and has the modification date it
    /// was analyzed with. Used when the library changed during a scan, so a
    /// change drops the affected results instead of the whole scan.
    nonisolated static func keepingUnchanged<Item>(
        _ items: [Item],
        id: (Item) -> String,
        modified: (Item) -> Date?,
        current: (String) -> (exists: Bool, modified: Date?)
    ) -> [Item] {
        items.filter { item in
            let now = current(id(item))
            return now.exists && SavedScanStore.sameModification(modified(item), now.modified)
        }
    }
}

/// Counts how many times in a row a tool's scan started and never ended. A scan
/// that ends, finished or cancelled by the user, resets the count; one the
/// system killed (out of memory) leaves it standing. Without this, a scan that
/// crashes the app is restarted by the next visit to its screen, every time.
@MainActor
struct ScanInterruptionGuard {
    /// Interrupted runs in a row after which the screen stops restarting itself.
    static let maxAutoResumes = 2

    private let key: String
    private let defaults: UserDefaults
    /// Tests turn it on or off; nil follows `SavedScanStore.isEnabled`, which is
    /// off in unit tests so they leave nothing behind.
    private let enabledOverride: Bool?

    init(tool: String, defaults: UserDefaults = .standard, enabled: Bool? = nil) {
        key = "scanInterruptions.\(tool)"
        self.defaults = defaults
        enabledOverride = enabled
    }

    private var isEnabled: Bool { enabledOverride ?? SavedScanStore.isEnabled }

    var interruptedRuns: Int {
        isEnabled ? defaults.integer(forKey: key) : 0
    }

    var shouldAutoResume: Bool {
        interruptedRuns < Self.maxAutoResumes
    }

    func scanStarted() {
        guard isEnabled else { return }
        defaults.set(defaults.integer(forKey: key) + 1, forKey: key)
    }

    func scanEnded() {
        guard isEnabled else { return }
        defaults.removeObject(forKey: key)
    }
}
