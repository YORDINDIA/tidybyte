import SwiftUI
import SwiftData

struct StorageCategory: Identifiable, Sendable {
    let id: String
    let name: String
    let bytes: Int64
    let count: Int
    let color: Color
}

/// Unified action for Storage row taps — cleanup tools or swipe sessions.
enum StorageAction: Sendable {
    case cleanup(CleanupTool)
    /// `deckKey` names the saved swipe deck the row resumes.
    case swipe(SwipeFilter, deckKey: String? = nil)
    case activity

    static func reviewBucket(_ id: String, assetIds: [String]) -> Self {
        .swipe(.customAssetIds(assetIds), deckKey: "storage.\(id)")
    }

    @MainActor
    func open(in navigation: AppNavigation) {
        switch self {
        case .cleanup(let tool):
            navigation.showCleanup(tool: tool)
        case .swipe(let filter, let deckKey):
            navigation.showSwipeSession(filter: filter, deckKey: deckKey)
        case .activity:
            navigation.showActivity()
        }
    }
}

/// A reclaimable bucket: estimated bytes that could be freed, plus where to tap to do it.
struct ReclaimWin: Identifiable, Sendable {
    let id: String
    let bytes: Int64               // estimated reclaimable — drives sort and primary action
    let count: Int
    let color: Color
    let action: StorageAction

    // Resolve localized copy when drawn. A language change should never
    // require another library scan just to rebuild the review labels.
    var title: String {
        switch id {
        case "screenshots": L10n.format("%lld screenshot", fallback: "%lld screenshots", count)
        case "livePhotos": L10n.format("%lld Live Photos", count)
        case "largeVideos": L10n.format("%lld videos over %lld MB", count, ReclaimBucketer.largeVideoByteThreshold / 1_000_000)
        case "savedFromApps": L10n.format("%lld saved from apps", count)
        default: L10n.format("%lld large file", fallback: "%lld large files", count)
        }
    }

    var detail: String {
        guard bytes > 0 else { return L10n.string("Sizes unavailable") }
        return switch id {
        case "screenshots": L10n.format("Free up %@", bytes.formattedFileSize)
        case "livePhotos": L10n.format("Save ~%@ by converting", bytes.formattedFileSize)
        case "largeVideos": L10n.format("Compress to save ~%@", bytes.formattedFileSize)
        default: L10n.format("%@ total", bytes.formattedFileSize)
        }
    }
}

/// A bucket for by‑year / by‑source breakdowns, carrying asset IDs for deep‑linking.
struct StorageBreakdownBucket: Identifiable, Sendable {
    let id: String                 // e.g. "year.2019" or "savedFromApp"
    private let labelKey: String
    var label: String { id.hasPrefix("year.") && id != "year.0" ? labelKey : L10n.string(labelKey) }
    let bytes: Int64
    let count: Int
    let assetIds: [String]

    init(id: String, label: String, bytes: Int64, count: Int, assetIds: [String]) {
        self.id = id
        self.labelKey = label
        self.bytes = bytes
        self.count = count
        self.assetIds = assetIds
    }

    var swipeAction: StorageAction { .reviewBucket(id, assetIds: assetIds) }
}

enum StorageYearOrder: Hashable, Sendable {
    case mostRecent, largestFirst

    /// The model supplies newest first with undated items last. Swift's stable
    /// sort preserves this ordering for equal sizes, including unavailable ones.
    func apply(to years: [StorageBreakdownBucket]) -> [StorageBreakdownBucket] {
        switch self {
        case .mostRecent: years
        case .largestFirst: years.sorted { $0.bytes > $1.bytes }
        }
    }
}

struct DeviceStorageInfo: Sendable {
    var totalCapacity: Int64 = 0
    var availableCapacity: Int64 = 0
    /// Use a consistent pair from one read. A missing available value
    /// cannot be interpreted as a full disk.
    static func measured(total: Int?, available: Int64?) -> Self {
        guard let total, total > 0, let available, available >= 0 else { return Self() }
        return Self(totalCapacity: Int64(total), availableCapacity: min(Int64(total), available))
    }

    // Clamped: available-for-important-usage can momentarily exceed total due to
    // purgeable-space accounting, which would otherwise render a negative "used".
    var usedCapacity: Int64 { max(0, totalCapacity - availableCapacity) }
}

@Observable
@MainActor
final class StorageDashboardViewModel {
    var categories: [StorageCategory] = []
    var cameraFormats: [CameraFormatInsight] = []
    var deviceStorage = DeviceStorageInfo()
    var snapshots: [StorageSnapshot] = []
    var isLoading = true
    var iCloudOnlyCount: Int = 0
    var iCloudOnlySize: Int64 = 0
    var localCount: Int = 0
    var hasUnmeasuredLocalMedia = false

    /// Reclaimable wins — disjoint buckets sorted largest-first.
    var wins: [ReclaimWin] = []

    /// Lifetime cleanup savings, mirrored from the ledger for the "Your
    /// Savings" entry card (reconciled on every load).
    var lifetimeFreedBytes: Int64 = 0
    var lifetimeItemCount: Int = 0

    /// Breakdowns for the "Where Your Storage Goes" card.
    var byYear: [StorageBreakdownBucket] = []
    var bySource: [StorageBreakdownBucket] = []

    private let photoService = PhotoLibraryService.shared

    private var hasLoaded = false
    private var syncedGeneration = Int.min
    /// Tail of a task chain. Every enumeration enqueues behind the previous
    /// one, so concurrent callers (pull-to-refresh + generation sync) can never
    /// enumerate the library simultaneously (A4). Finished handles are left in
    /// place deliberately — awaiting a completed task returns immediately.
    private var syncTask: Task<Void, Never>?

    /// Runs `work` after every previously-enqueued work item completes.
    private func enqueue(_ work: @escaping @MainActor () async -> Void) async {
        let previous = syncTask
        let task = Task {
            await previous?.value
            await work()
        }
        syncTask = task
        await task.value
    }

    var totalLibrarySize: Int64 {
        categories.reduce(0) { $0 + $1.bytes }
    }

    var totalItemCount: Int {
        categories.reduce(0) { $0 + $1.count }
    }

    /// Total estimated reclaimable bytes across all wins.
    var totalReclaimable: Int64 {
        wins.reduce(0) { $0 + $1.bytes }
    }

    /// Locally-resident media footprint (excludes iCloud-only assets, which occupy ~no local disk).
    var onDeviceMediaSize: Int64 { max(0, totalLibrarySize - iCloudOnlySize) }

    /// Estimated device storage TidyByte cannot itemize: apps, the OS, caches, mail, messages, etc.
    /// Clamped to ≥ 0 — purgeable-space accounting can briefly make media exceed measured "used".
    var appsAndOtherSize: Int64 { max(0, deviceStorage.usedCapacity - onDeviceMediaSize) }

    /// Hidden photos under limited access cannot be attributed to apps.
    func canEstimateOtherStorage(hasFullAccess: Bool) -> Bool {
        hasFullAccess && !hasUnmeasuredLocalMedia && deviceStorage.totalCapacity > 0 && appsAndOtherSize > 0
            && (localCount == 0 || onDeviceMediaSize > 0)
    }

    /// Generation-aware entry point driven by `.task(id: monitor.generation)`:
    /// loads on first call, refreshes when the library generation advances, and
    /// no-ops otherwise. Work runs in an unstructured Task so it survives
    /// `.task` cancellation when the user switches tabs mid-fetch.
    func sync(to generation: Int, modelContext: ModelContext) async {
        guard !(hasLoaded && generation == syncedGeneration) else { return }
        syncedGeneration = generation
        // Decided when the work runs, not when it is queued: a generation that
        // arrives during the first load must reload behind it, not queue a
        // second first load that puts the skeleton back.
        await enqueue {
            if self.hasLoaded {
                await self.reload(modelContext: modelContext)
            } else {
                await self.load(modelContext: modelContext)
                self.hasLoaded = true
            }
        }
    }

    func load(modelContext: ModelContext) async {
        isLoading = true
        await reload(modelContext: modelContext)
        isLoading = false
    }

    /// Re-fetches all dashboard data WITHOUT flipping `isLoading`, so existing content
    /// stays visible under the pull-to-refresh spinner instead of swapping to skeletons.
    /// APP-16/A4: serialized through the same task chain as `sync(to:)` so a
    /// pull-to-refresh can never enumerate the library concurrently with a
    /// generation-driven reload.
    func refresh(modelContext: ModelContext) async {
        await photoService.refreshCachedResources()
        await enqueue { await self.reload(modelContext: modelContext) }
    }

    /// Shared data-loading body for both `load` and `refresh`.
    private func reload(modelContext: ModelContext) async {
        // A single library enumeration feeds the category breakdown, iCloud status,
        // reclaimable wins, and by‑year / by‑source breakdowns.
        let assets = await photoService.fetchAssets(filter: .allMedia)
        let threshold = AppPreferences.largeFileThresholdBytes()
        // The passes walk every asset. On a large library they held the main
        // thread at each library change, so they run off it (as APP-09 does).
        let totals = await Task.detached(priority: Task.currentPriority) {
            StorageLibraryTotals(assets: assets, largeFileThresholdBytes: threshold)
        }.value
        cameraFormats = totals.cameraFormats
        categories = Self.makeCategories(from: totals.stats)
        iCloudOnlyCount = totals.iCloudOnlyCount
        iCloudOnlySize = totals.iCloudOnlySize
        localCount = assets.count - totals.iCloudOnlyCount
        hasUnmeasuredLocalMedia = totals.hasUnmeasuredLocalMedia
        wins = Self.makeWins(buckets: totals.buckets)
        byYear = totals.byYear
        bySource = totals.bySource

        fetchDeviceStorage()
        fetchSnapshots(modelContext: modelContext)
        fetchLifetimeSavings(modelContext: modelContext)
    }

    /// Reads the lifetime cleanup totals for the "Your Savings" card, and
    /// reconciles the cached copy on the way through (this screen is the entry
    /// point to Activity, so the two must agree the moment it loads).
    private func fetchLifetimeSavings(modelContext: ModelContext) {
        let summary = CleanupLedger.shared.refreshCache(modelContext: modelContext)
        lifetimeFreedBytes = summary.lifetimeFreedBytes
        lifetimeItemCount = summary.lifetimeItemCount
    }

    /// Pure mapping from shared stats → dashboard categories (testable without
    /// PhotoKit; the widget/scan use the same `MediaLibraryStats` builder).
    nonisolated static func makeCategories(from stats: MediaLibraryStats) -> [StorageCategory] {
        [
            StorageCategory(id: "photos", name: L10n.key("Photos"), bytes: stats.photoBytes, count: stats.photoCount, color: .blue),
            StorageCategory(id: "videos", name: L10n.key("Videos"), bytes: stats.videoBytes, count: stats.videoCount, color: .purple),
            StorageCategory(id: "screenshots", name: L10n.key("Screenshots"), bytes: stats.screenshotBytes, count: stats.screenshotCount, color: .yellow),
            StorageCategory(id: "livePhotos", name: L10n.key("Live Photos"), bytes: stats.livePhotoBytes, count: stats.livePhotoCount, color: .teal),
            StorageCategory(id: "other", name: L10n.key("Other"), bytes: stats.otherBytes, count: stats.otherCount, color: .gray),
        ].filter { $0.count > 0 }
    }

    /// Pure mapping from disjoint reclaim buckets → wins (testable without
    /// PhotoKit). The buckets come from the SHARED disjoint priority bucketing
    /// (`ReclaimBucketer`) — the same buckets that drive the widget's
    /// reclaimable figure, so the two surfaces can never disagree (APP-04).
    /// Each asset contributes to at most one bucket, so the review rows and
    /// hero total are coherent. `compactMap` drops any key the switch doesn't recognize
    /// rather than crashing.
    nonisolated static func makeWins(buckets: [ReclaimBucketer.Bucket]) -> [ReclaimWin] {
        buckets.compactMap { bucket -> ReclaimWin? in
            let (color, action): (Color, StorageAction)
            switch bucket.key {
            case "screenshots":
                color = .yellow
                action = .cleanup(.screenshots)
            case "livePhotos":
                color = .green
                action = .cleanup(.livePhotos)
            case "largeVideos":
                color = .indigo
                action = .cleanup(.videoCompression)
            case "savedFromApps":
                color = .orange
                // The same deck as the Saved from Apps row of the breakdown.
                action = .reviewBucket(AssetOrigin.savedFromApp.rawValue, assetIds: bucket.ids)
            case "largeFiles":
                color = .purple
                action = .cleanup(.largeFiles)
            default:
                return nil  // unknown key — drop instead of crashing
            }
            return ReclaimWin(
                id: bucket.key,
                bytes: bucket.bytes,
                count: bucket.count,
                color: color,
                action: action
            )
        }
        .sorted { left, right in
            // ReclaimBucketer iterates a dictionary. Keep the primary action
            // stable across refreshes when multiple estimates are identical.
            left.bytes == right.bytes ? left.id < right.id : left.bytes > right.bytes
        }
    }

    /// Build by‑year and by‑source breakdowns for the "Where Your Storage Goes" card.
    ///
    /// Each bucket retains the asset IDs it contains so a row tap can deep-link into a
    /// Swipe session via `.swipe(.customAssetIds(...))`. Storing just the ID strings (not
    /// full `AssetSummary`s, and not re-fetching on tap) is the lean option: re-querying at
    /// tap time would re-introduce the per-action full-library enumeration that the
    /// single-pass `reload` deliberately collapsed. The cost is that the dashboard holds
    /// roughly one library's worth of ID strings across these two maps (plus the
    /// `savedFromApps` win); acceptable for a transient screen. `AppNavigation.showSwipeSession`
    /// logs the routed payload size so a stall on a very large bucket is diagnosable.
    nonisolated static func breakdowns(
        from assets: [AssetSummary]
    ) -> (byYear: [StorageBreakdownBucket], bySource: [StorageBreakdownBucket]) {
        var byYearMap: [Int: (bytes: Int64, count: Int, ids: [String])] = [:]
        var bySourceMap: [AssetOrigin: (bytes: Int64, count: Int, ids: [String])] = [:]
        let calendar = Calendar.current

        for asset in assets {
            // Group by year (missing dates → "Unknown")
            let year: Int
            if let date = asset.creationDate {
                year = calendar.component(.year, from: date)
            } else {
                year = 0  // 0 represents "Unknown"
            }

            var existing = byYearMap[year] ?? (bytes: 0, count: 0, ids: [])
            existing.bytes += asset.fileSize
            existing.count += 1
            existing.ids.append(asset.id)
            byYearMap[year] = existing

            var originExisting = bySourceMap[asset.assetOrigin] ?? (bytes: 0, count: 0, ids: [])
            originExisting.bytes += asset.fileSize
            originExisting.count += 1
            originExisting.ids.append(asset.id)
            bySourceMap[asset.assetOrigin] = originExisting
        }

        // Convert by‑year to buckets, sorted most recent first (descending year),
        // with "Unknown" (year 0) last. Sort on the Int key directly rather than
        // round-tripping through the label string, so there's no parse + `?? 0` fallback.
        let byYear = byYearMap.sorted { lhs, rhs in
            if lhs.key == 0 { return false }  // "Unknown" sorts after everything
            if rhs.key == 0 { return true }
            return lhs.key > rhs.key
        }.map { year, value in
            let label = year == 0 ? L10n.key("Unknown") : "\(year)"
            return StorageBreakdownBucket(
                // Stable across languages (the label is not), and distinct from
                // the source buckets' ids: it also names the bucket's swipe deck.
                id: "year.\(year)",
                label: label,
                bytes: value.bytes,
                count: value.count,
                assetIds: value.ids
            )
        }

        let bySource = bySourceMap.map { origin, value in
            let label: String
            switch origin {
            case .camera:
                label = L10n.key("Camera")
            case .savedFromApp:
                label = L10n.key("Saved from Apps")
            case .screenshot:
                label = L10n.key("Screenshots")
            case .unknown:
                label = L10n.key("Unknown")
            }
            return StorageBreakdownBucket(
                id: origin.rawValue,
                label: label,
                bytes: value.bytes,
                count: value.count,
                assetIds: value.ids
            )
        }.sorted { $0.bytes > $1.bytes }
        return (byYear, bySource)
    }

    private func fetchDeviceStorage() {
        let url = URL(fileURLWithPath: NSHomeDirectory())
        do {
            let values = try url.resourceValues(forKeys: [
                .volumeTotalCapacityKey,
                .volumeAvailableCapacityForImportantUsageKey
            ])
            deviceStorage = .measured(total: values.volumeTotalCapacity,
                                      available: values.volumeAvailableCapacityForImportantUsage)
        } catch {
            deviceStorage = DeviceStorageInfo()
            AppLog.app.error("Failed to read device storage: \(error.localizedDescription, privacy: .public)")
        }
    }

    private func fetchSnapshots(modelContext: ModelContext) {
        let descriptor = FetchDescriptor<StorageSnapshot>()
        let thirtyDaysAgo = Calendar.current.date(byAdding: .day, value: -30, to: .now) ?? .now
        snapshots = ((try? modelContext.fetch(descriptor)) ?? [])
            .filter { $0.capturedAt >= thirtyDaysAgo }
            .sorted { $0.capturedAt < $1.capturedAt }
    }
}

/// The whole-library passes behind one dashboard load, computed off the main
/// actor. Only the small mapping to UI rows stays on it.
struct StorageLibraryTotals: Sendable {
    let cameraFormats: [CameraFormatInsight]
    let stats: MediaLibraryStats
    let hasUnmeasuredLocalMedia: Bool
    let iCloudOnlyCount: Int
    let iCloudOnlySize: Int64
    let buckets: [ReclaimBucketer.Bucket]
    let byYear: [StorageBreakdownBucket]
    let bySource: [StorageBreakdownBucket]

    init(assets: [AssetSummary], largeFileThresholdBytes: Int64) {
        cameraFormats = CameraFormatInsight.build(from: assets)
        stats = MediaLibraryStats.build(from: assets, largeFileThresholdBytes: largeFileThresholdBytes)
        // One pass over the fetched summaries, with no additional Photos reads.
        var cloudCount = 0
        var cloudBytes: Int64 = 0
        var missingLocalSize = false
        for asset in assets {
            if !asset.isLocallyAvailable {
                cloudCount += 1
                cloudBytes += asset.fileSize
            } else if asset.fileSize == 0 {
                missingLocalSize = true
            }
        }
        iCloudOnlyCount = cloudCount
        iCloudOnlySize = cloudBytes
        hasUnmeasuredLocalMedia = missingLocalSize
        buckets = ReclaimBucketer.buckets(from: assets, largeFileThresholdBytes: largeFileThresholdBytes)
        (byYear, bySource) = StorageDashboardViewModel.breakdowns(from: assets)
    }
}

struct CameraFormatInsight: Identifiable, Sendable {
    let id: String
    let assets: [AssetSummary]
    var count: Int { assets.count }

    static func build(from assets: [AssetSummary]) -> [CameraFormatInsight] {
        [CameraFormatInsight(id: "Cinematic", assets: assets.filter(\.isCinematic)),
         CameraFormatInsight(id: "Spatial", assets: assets.filter(\.isSpatial))]
    }
}
