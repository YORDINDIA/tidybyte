import Foundation
import Observation
import UIKit

/// App-level monitor that turns PhotoKit change notifications into an
/// observable `generation` counter. Views re-run their load/refresh task via
/// `.task(id: monitor.generation)`, so returning to a tab after the library
/// changed (in-app deletion, compression, or edits made in the Photos app)
/// shows fresh data without a manual pull-to-refresh.
@Observable
@MainActor
final class LibraryChangeMonitor {
    /// Monotonically increasing token bumped (debounced) on every photo
    /// library change. `Int.min` is reserved by consumers as "never synced".
    private(set) var generation = 0

    private let photoService = PhotoLibraryService.shared
    private var isObserving = false
    private var debounceTask: Task<Void, Never>?
    /// App-lifetime observer (the monitor lives as long as the app), so no
    /// removal needed.
    private var memoryWarningObserver: NSObjectProtocol?

    /// The monitor that `start()` registered. Organize writes reach it here, so
    /// they need no change to the view that owns the monitor.
    private(set) static weak var current: LibraryChangeMonitor?
    /// True while an Organize write changes the library. Bumps are dropped, not queued.
    private(set) var isSuppressed = false

    func start() async {
        Self.current = self
        guard !isObserving else { return }
        isObserving = true
        await photoService.startObservingChanges { [weak self] in
            Task { @MainActor [weak self] in
                self?.scheduleGenerationBump()
            }
        }
        // Cache eviction on library change is owned by PhotoLibraryService
        // (selective id eviction, SHARED-08) — but a memory warning still
        // wants the whole image cache dropped, and nothing else did that.
        // The cached resource reads stay: they are a few small values per
        // asset, and dropping them costs a full library re-read.
        memoryWarningObserver = NotificationCenter.default.addObserver(
            forName: UIApplication.didReceiveMemoryWarningNotification,
            object: nil,
            queue: .main
        ) { _ in
            Task { await ImageCache.shared.removeAll() }
        }
    }

    /// Permission transitions do not always produce a PhotoKit change callback.
    func permissionDidChange() {
        debounceTask?.cancel()
        debounceTask = nil
        generation += 1
        ScanResults.permissionChanged()
        Task { [photoService] in
            await photoService.discardCachedResources()
            await ImageCache.shared.removeAll()
        }
    }

    /// PHPhotoLibrary posts one change per mutation, so a bulk delete of N
    /// assets can fire N times in quick succession — coalesce into one bump.
    func scheduleGenerationBump() {
        guard !isSuppressed else { return }
        debounceTask?.cancel()
        debounceTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(500))
            guard !Task.isCancelled else { return }
            guard let self else { return }
            self.debounceTask = nil
            self.publishLibraryChange()
        }
    }

    /// Drops library-change bumps until `endSuppression()`. A bump already waiting
    /// on the debounce would publish inside the write, so it is cancelled.
    func beginSuppression() {
        debounceTask?.cancel()
        debounceTask = nil
        isSuppressed = true
    }

    /// Ends suppression with one debounced bump. The debounce also absorbs the
    /// change callbacks that PhotoKit delivers after the last write returns.
    func endSuppression() {
        isSuppressed = false
        scheduleGenerationBump()
    }

    /// Publish a coalesced change once. Scans started on the previous generation
    /// cannot publish stale counts after the sheets and lists have reloaded.
    func publishLibraryChange() {
        generation += 1
        ScanResults.libraryChanged(to: generation)
    }
}
