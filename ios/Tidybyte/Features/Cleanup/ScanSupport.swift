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
            if let runner = runnerByTool.removeValue(forKey: tool) {
                toolByRunner.removeValue(forKey: ObjectIdentifier(runner))
            }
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

    /// Explicit registration hook for tools that can pass their `CleanupTool`
    /// into a runner. Existing models register through the visible destination
    /// until they adopt the overload on `ScanRunner`.
    func register(_ runner: ScanRunner, for tool: CleanupTool) {
        visibleTool = tool
        toolByRunner[ObjectIdentifier(runner)] = tool
        runnerByTool[tool] = runner
    }

    func didStart(_ runner: ScanRunner) {
        guard let tool = visibleTool else { return }
        let identity = ObjectIdentifier(runner)
        toolByRunner[identity] = tool
        runnerByTool[tool] = runner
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
        if visibleTool == tool { visibleTool = nil }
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
final class ScanRunner {
    private var task: Task<Void, Never>?
    private var generation = 0

    /// True while a scan is in flight — re-entry guard and cancel visibility.
    var isRunning: Bool { task != nil }

    /// The token for the active run. Callers that need to persist state before
    /// requesting cancellation can pass this token to their guarded helper.
    var currentToken: Int? { task == nil ? nil : generation }

    /// Starts `work` unless a scan is already running. `work` receives a token
    /// that identifies this run.
    func start(_ work: @escaping @MainActor (_ token: Int) async -> Void) {
        guard task == nil else { return }
        generation += 1
        let token = generation
        ScanSessionCoordinator.shared.didStart(self)
        task = Task { [weak self] in
            await work(token)
            // Only the current run may release the slot — a cancelled run
            // finishing late must not erase a newer run's handle (C1).
            guard let self, self.generation == token else { return }
            self.task = nil
            ScanSessionCoordinator.shared.didFinish(self)
        }
    }

    /// Starts a run with an explicit cleanup tool binding.
    func start(for tool: CleanupTool, _ work: @escaping @MainActor (_ token: Int) async -> Void) {
        ScanSessionCoordinator.shared.register(self, for: tool)
        start(work)
    }

    /// Binds this runner before a caller invokes the existing `start` method.
    func bind(to tool: CleanupTool) {
        ScanSessionCoordinator.shared.register(self, for: tool)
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
