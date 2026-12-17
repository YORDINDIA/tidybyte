import Foundation
import Observation
import Photos
import UIKit

/// Copy for the Organize screen's status lines.
enum OrganizeAlbumsText {
    /// "Last analyzed Jun 9, 2:02 PM · 12 new photos since".
    static func lastAnalyzed(_ date: Date, newPhotos: Int) -> String {
        let since: String
        switch newPhotos {
        case 0: since = L10n.string("No new photos since")
        case 1: since = L10n.string("1 new photo since")
        default: since = L10n.format("%lld new photos since", newPhotos)
        }
        return L10n.format("Last analyzed %@ · %@", shortDate(date), since)
    }

    /// The Cleanup Home card line: "Last analyzed Jun 9, 2:02 PM", or "Not analyzed yet".
    static func cardStatus(lastAnalyzedAt: Date?) -> String {
        guard let date = lastAnalyzedAt else { return L10n.string("Not analyzed yet") }
        return L10n.format("Last analyzed %@", shortDate(date))
    }

    /// "12 photos analyzed · 3 photos only in iCloud".
    static func summary(_ status: OrganizeLibraryStatus) -> String {
        L10n.format("%@ analyzed · %@ only in iCloud",
                    OrganizeText.photoCount(status.analyzed),
                    OrganizeText.photoCount(status.onlyInICloud))
    }

    private static func shortDate(_ date: Date) -> String {
        date.formatted(Date.FormatStyle(date: .abbreviated, time: .shortened).locale(Formatters.locale()))
    }
}

/// The Organize screen: analysis of the library, the proposals it produces, and
/// the re-run. The proposals themselves are `OrganizeProposalsViewModel`.
@Observable
@MainActor
final class OrganizeAlbumsViewModel {
    /// One instance for the app. A run goes on when the user leaves the screen,
    /// and the screen must show that run when the user comes back.
    static let shared = OrganizeAlbumsViewModel()

    enum Phase: Equatable {
        case idle
        case scanning
        case review
        case failed(String)
    }

    /// What the user can change in the list. A rebuild that differs from it would
    /// discard their work, so it waits.
    private struct EditState: Equatable {
        let id: String
        let title: String
        let isSelected: Bool
        let excluded: Set<String>
        let target: AlbumTarget
    }

    private(set) var phase: Phase = .idle
    /// Under limited access iOS hides albums, so the screen offers only the fix.
    private(set) var isLimited = false
    private(set) var status: OrganizeLibraryStatus?
    private(set) var lastAnalyzedAt: Date?
    private(set) var proposalsModel: OrganizeProposalsViewModel?
    /// Analysis finished while the user was editing the list. The list does not show it yet.
    private(set) var isListStale = false
    private(set) var scanProgress: Float = 0
    /// Photos the current run has handled.
    private(set) var scannedCount = 0
    var errorMessage: String?

    var isPaused: Bool { runner.isPaused }

    private let runner = ScanRunner(name: "organizeAlbums")
    private let store: LibraryAnalysisStore
    private let photos: PhotoLibraryService
    private let pipeline: OrganizeAnalysisPipeline
    private let service: any OrganizeServicing
    private let defaults: UserDefaults
    private static let lastAnalyzedKey = "organize.lastAnalyzedAt"

    private var listing: [OrganizeListedPhoto] = []
    private var baseline: [EditState] = []
    private var placeIndex: PlaceIndex?
    private var isPlaceIndexLoaded = false
    /// Set when the app enters the background. The pipeline reads it before each photo.
    private var stopRequested = false
    /// Counts rebuilds. Only the newest one may replace the list.
    private var rebuildGeneration = 0
    /// Taken when a read or a run starts, so a library change during the run drops the badge.
    private var badgeStart: ScanResults.ScanStart?

    init(store: LibraryAnalysisStore = .shared,
         photos: PhotoLibraryService = .shared,
         service: any OrganizeServicing = OrganizeServiceFactory.shared,
         defaults: UserDefaults = .standard) {
        self.store = store
        self.photos = photos
        self.service = service
        self.defaults = defaults
        pipeline = OrganizeAnalysisPipeline(store: store,
                                            images: PhotoLibraryImageLoader(photoService: photos),
                                            vision: VisionAnalysisService())
        lastAnalyzedAt = Self.storedLastAnalyzedAt(defaults)
        // The screen may not be on screen when the app backgrounds, so the stop is observed here.
        _ = NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification,
                                                   object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.stopForBackground() }
        }
    }

    /// The last analysis date the app stored, or nil. Cleanup Home reads it for its card.
    static func storedLastAnalyzedAt(_ defaults: UserDefaults = .standard) -> Date? {
        defaults.object(forKey: lastAnalyzedKey) as? Date
    }

    /// Whether any analysis rows exist. Decides between the review and the idle screen.
    private var hasAnalysis: Bool {
        guard let status else { return false }
        return status.analyzed + status.onlyInICloud > 0
    }

    // MARK: - Screen

    /// Called when the screen appears. Reads access, the listing and the stored
    /// rows. It analyzes nothing.
    func load() async {
        isLimited = PHPhotoLibrary.authorizationStatus(for: .readWrite) == .limited
        guard phase != .scanning else { return }
        badgeStart = ScanResults.captureStart(for: .organizeAlbums)
        do {
            try await store.load()
        } catch {
            finish(.failed(L10n.string("Organize could not read its saved analysis.")))
            return
        }
        listing = await readListing()
        await refreshStatus()
        guard hasAnalysis else {
            finish(.idle)
            return
        }
        if proposalsModel == nil {
            await rebuildList(discardEdits: true)
        }
        finish(.review)
    }

    /// Sets `phase` after an await in `load`. A run that started meanwhile owns `phase`.
    private func finish(_ next: Phase) {
        guard phase != .scanning else { return }
        phase = next
    }

    func togglePause() {
        runner.togglePause()
    }

    /// Ends the run now. Rows already written are kept.
    func cancelAnalysis() {
        guard runner.cancel() else { return }
        phase = hasAnalysis ? .review : .idle
    }

    /// The app entered the background. The run stops before its next photo and keeps the rows it has.
    func stopForBackground() {
        guard runner.isRunning else { return }
        stopRequested = true
    }

    /// Replaces the list with the newest results, discarding the user's edits to it.
    func showNewResults() async {
        await rebuildList(discardEdits: true)
    }

    // MARK: - Analysis

    /// Analyzes the photos that need it, then refreshes the list. Used by Analyze
    /// Library and Update. A second scan cannot start while one runs.
    func analyze() {
        guard !isLimited else { return }
        guard !runner.isRunning, ScanSessionCoordinator.shared.sessions.isEmpty else {
            errorMessage = L10n.string("Another scan is running. Wait for it to finish, then try again.")
            return
        }
        errorMessage = nil
        scanProgress = 0
        scannedCount = 0
        stopRequested = false
        badgeStart = ScanResults.captureStart(for: .organizeAlbums)
        phase = .scanning
        // Attach before start: the coordinator files the run under the visible tool.
        ScanSessionCoordinator.shared.attach(.organizeAlbums)
        runner.start { [weak self] token in
            await self?.runAnalysis(token: token)
        }
    }

    private func runAnalysis(token: Int) async {
        let pipeline = pipeline
        let runner = runner
        let pace: @Sendable () async -> Void = { await runner.pace() }
        let shouldStop: @Sendable () async -> Bool = { [weak self] in
            await MainActor.run { self?.stopRequested ?? true }
        }
        // `committed` counts rows written, for the analysis date. `handled` counts every photo
        // the run finished, Vision failures included, for the progress bar.
        var committed = 0
        var handled = 0
        var failed = 0
        var windowsSinceRebuild = 0
        var lastRebuildAt: ContinuousClock.Instant?
        do {
            listing = await readListing()
            try await store.load()
            let listing = listing
            // An empty listing means no library access, not an empty library. Keep the rows then.
            if !listing.isEmpty {
                let keep = await offMain { Set(listing.map(\.id)) }
                try await store.compact(keeping: keep)
            }
            let rows = await store.records
            let plan = await offMain { () -> (pending: [OrganizeListedPhoto], windows: [[OrganizeListedPhoto]]) in
                let pending = OrganizePendingPlanner.pending(listing, rows: rows,
                                                             pipelineVersion: OrganizeAnalysis.pipelineVersion)
                return (pending, OrganizeAnalysis.windows(of: pending))
            }
            let total = plan.pending.count
            for window in plan.windows {
                guard runner.isCurrent(token), !stopRequested else { break }
                let base = handled
                let report = try await pipeline.analyze(window, pace: pace, shouldStop: shouldStop) { [weak self] update in
                    Task { @MainActor in
                        self?.reportProgress(token: token, processed: base + update.processed, total: total)
                    }
                }
                committed += report.analyzed + report.unavailable
                handled += report.analyzed + report.unavailable + report.failed
                failed += report.failed
                await refreshStatus()
                windowsSinceRebuild += 1
                if Self.isRebuildDue(windowsSince: windowsSinceRebuild, since: lastRebuildAt) {
                    await rebuildList(discardEdits: false)
                    windowsSinceRebuild = 0
                    lastRebuildAt = ContinuousClock.now
                }
                if report.wasStopped { break }
            }
        } catch {
            errorMessage = L10n.string("Organize could not save its analysis. Free up space, then try again.")
        }
        if failed > 0 && committed == 0 {
            errorMessage = L10n.string("Photos could not be analyzed on this device. Try again later.")
        }
        // Rows a cancelled or stopped run wrote still count, so the list and the date follow them.
        if committed > 0 {
            let now = Date()
            lastAnalyzedAt = now
            defaults.set(now, forKey: Self.lastAnalyzedKey)
        }
        await refreshStatus()
        await rebuildList(discardEdits: false)
        if runner.isCurrent(token) {
            phase = hasAnalysis ? .review : .idle
        }
    }

    /// A rebuild runs after the first window, then no more often than every 5 windows and every 10 s.
    private static func isRebuildDue(windowsSince: Int, since last: ContinuousClock.Instant?) -> Bool {
        guard let last else { return true }
        return windowsSince >= 5 && last.duration(to: ContinuousClock.now) >= .seconds(10)
    }

    private func reportProgress(token: Int, processed: Int, total: Int) {
        let fraction: Float = total > 0 ? Float(processed) / Float(total) : 1
        runner.update(token, progress: fraction) {
            scannedCount = processed
            scanProgress = fraction
        }
    }

    // MARK: - List

    /// Rebuilds the proposals from the stored rows. A list the user has edited is
    /// kept unless `discardEdits` is set, and then `isListStale` says a newer
    /// result waits. A list that is being written is never replaced.
    private func rebuildList(discardEdits: Bool) async {
        if let model = proposalsModel, model.phase == .writing {
            isListStale = true
            return
        }
        if !discardEdits, let model = proposalsModel, editState(model) != baseline {
            isListStale = true
            return
        }
        rebuildGeneration += 1
        let generation = rebuildGeneration
        let editsAtStart = proposalsModel.map(editState)
        await ensurePlaceIndex()
        let rows = await store.records
        let listing = listing
        let index = placeIndex
        let locale = Formatters.locale()
        let candidates = await Task.detached(priority: .utility) {
            OrganizeCandidateAssembler.candidates(listing: listing, rows: rows, index: index,
                                                  calendar: .current, locale: locale)
        }.value
        let model: OrganizeProposalsViewModel? = candidates.isEmpty ? nil : OrganizeProposalsViewModel(
            candidates: candidates, service: service, fetchSummaries: Self.summaries(photos))
        await model?.load()

        // Re-check after the awaits. A newer rebuild owns the list. A write, or an edit made
        // during the awaits, keeps the list on screen and marks it stale.
        guard generation == rebuildGeneration else { return }
        if let current = proposalsModel, current.phase == .writing || editState(current) != editsAtStart {
            isListStale = true
            return
        }
        isListStale = false
        guard let model else {
            proposalsModel = nil
            baseline = []
            recordBadge(0)
            return
        }
        proposalsModel = model
        baseline = editState(model)
        recordBadge(model.proposals.count)
    }

    private func recordBadge(_ count: Int) {
        guard let badgeStart else { return }
        ScanResults.record(count: count, from: badgeStart)
    }

    private func editState(_ model: OrganizeProposalsViewModel) -> [EditState] {
        model.proposals.map {
            EditState(id: $0.id, title: $0.title, isSelected: $0.isSelected,
                      excluded: $0.excludedIds, target: $0.target)
        }
    }

    /// Detail summaries from PHAsset properties only. The detail screen does not read resources.
    private static func summaries(_ photos: PhotoLibraryService) -> @Sendable ([String]) async -> [String: AssetSummary] {
        { ids in photos.fetchPropertySummaries(for: ids) }
    }

    // MARK: - Loading helpers

    private func refreshStatus() async {
        let listing = listing
        let rows = await store.records
        status = await offMain {
            OrganizePendingPlanner.status(listing, rows: rows, pipelineVersion: OrganizeAnalysis.pipelineVersion)
        }
    }

    /// Runs a pass over every photo off the main actor. The caller assigns the result on the main actor.
    private func offMain<T: Sendable>(_ work: @escaping @Sendable () -> T) async -> T {
        await Task.detached(priority: .utility, operation: work).value
    }

    /// Every photo, newest first, read off the main actor. Properties only.
    private func readListing() async -> [OrganizeListedPhoto] {
        let fetch = await photos.organizeLibraryFetch()
        return await Task.detached(priority: .utility) { OrganizeListing.read(fetch.value) }.value
    }

    /// Loads the shipped place index once. A failure is logged inside the loader, and
    /// the run continues without trips and events.
    private func ensurePlaceIndex() async {
        guard !isPlaceIndexLoaded else { return }
        isPlaceIndexLoaded = true
        placeIndex = await Task.detached(priority: .utility) {
            OrganizeCandidateAssembler.loadPlaceIndex()
        }.value
    }
}
