import SwiftUI

/// Groups cleanup tools by what the user is trying to achieve.
///
/// Grouping is by intent, not by which tools happen to free space: Live Photos
/// sits with compression (it converts rather than deletes) and Screenshots sits
/// with organizing (it is a review-and-decide tool), even though both end up
/// reclaiming room.
enum CleanupToolCategory: String, CaseIterable, Identifiable, Sendable {
    case freeUpSpace
    case organize
    case shrink

    var id: String { rawValue }

    /// Localized through `L10n`, keyed on the English text.
    ///
    /// English-as-key is deliberate: Xcode's String Catalog extractor already
    /// keys every `Text("...")` literal on its English text, so using the same
    /// convention here means one catalog, one key namespace, and no parallel
    /// table of symbolic keys to keep in sync.
    var title: String {
        switch self {
        case .freeUpSpace: L10n.string("Free Up Space")
        case .organize: L10n.string("Review & Organize")
        case .shrink: L10n.string("Reclaim Without Deleting")
        }
    }

    var subtitle: String {
        switch self {
        case .freeUpSpace: L10n.string("Delete what you don't need")
        case .organize: L10n.string("Decide what's worth keeping")
        case .shrink: L10n.string("Keep everything, use less room")
        }
    }

    /// Tools in this group, in `CleanupTool.allCases` order.
    var tools: [CleanupTool] {
        CleanupTool.allCases.filter { $0.category == self }
    }
}

enum CleanupTool: String, CaseIterable, Identifiable, Hashable, Sendable {
    case duplicates
    case similar
    case screenshots
    case textPhotos
    case screenRecordings
    case chatMedia
    case blurry
    case smartCategories
    case largeFiles
    case bursts
    case livePhotos
    case videoCompression
    case photoCompression
    case organizeAlbums

    var id: String { rawValue }

    var category: CleanupToolCategory {
        switch self {
        case .duplicates, .similar, .blurry, .largeFiles, .bursts, .screenRecordings:
            .freeUpSpace
        case .screenshots, .textPhotos, .smartCategories, .chatMedia, .organizeAlbums:
            .organize
        case .livePhotos, .videoCompression, .photoCompression:
            .shrink
        }
    }

    /// The catalog key behind `name`, which is the English text.
    ///
    /// Separate from `name` because a navigation title has to be re-resolved on
    /// a language change rather than handed a value that was computed once; see
    /// `localizedNavigationTitle`.
    var nameKey: String {
        switch self {
        case .duplicates: L10n.key("Duplicates")
        case .similar: L10n.key("Similar Photos")
        case .screenshots: L10n.key("Screenshots")
        case .textPhotos: L10n.key("Text Photos")
        case .screenRecordings: L10n.key("Screen Recordings")
        case .chatMedia: L10n.key("Chat Media")
        case .blurry: L10n.key("Blurry Photos")
        case .smartCategories: L10n.key("Smart Categories")
        case .largeFiles: L10n.key("Large Files")
        case .bursts: L10n.key("Burst Photos")
        case .livePhotos: L10n.key("Live Photos")
        case .videoCompression: L10n.key("Video Compression")
        case .photoCompression: L10n.key("Photo Compression")
        case .organizeAlbums: L10n.key("Organize into Albums")
        }
    }

    var name: String { L10n.string(nameKey) }

    var description: String {
        switch self {
        case .duplicates: L10n.string("Find exact & visual duplicates")
        case .similar: L10n.string("Photos taken close together")
        case .screenshots: L10n.string("Review & clean up screenshots")
        case .textPhotos: L10n.string("Old notes, tickets and receipts")
        case .screenRecordings: L10n.string("Review recorded videos")
        case .chatMedia: L10n.string("Review media in chat albums")
        case .blurry: L10n.string("Out-of-focus & poorly lit")
        case .smartCategories: L10n.string("Sort photos by content type")
        case .largeFiles: L10n.string("Biggest files in your library")
        case .bursts: L10n.string("Clean up burst sequences")
        case .livePhotos: L10n.string("Convert to stills & save space")
        case .videoCompression: L10n.string("Compress videos to save space")
        case .photoCompression: L10n.string("Re-encode photos to save space")
        case .organizeAlbums: L10n.string("Group photos into albums by place, event and subject")
        }
    }

    var icon: String {
        switch self {
        case .duplicates: "doc.on.doc"
        case .similar: "square.on.square"
        case .screenshots: "camera.viewfinder"
        case .textPhotos: "text.viewfinder"
        case .screenRecordings: "record.circle"
        case .chatMedia: "bubble.left.and.bubble.right"
        case .blurry: "camera.metering.unknown"
        case .smartCategories: "sparkles.rectangle.stack"
        case .largeFiles: "externaldrive"
        case .bursts: "square.stack.3d.up"
        case .livePhotos: "livephoto"
        case .videoCompression: "video.badge.waveform"
        case .photoCompression: "photo.badge.arrow.down"
        case .organizeAlbums: "rectangle.stack.badge.plus"
        }
    }

    var color: Color {
        switch self {
        case .duplicates: .red
        case .similar: .orange
        case .screenshots: .screenshotTint
        case .textPhotos: .brown
        case .screenRecordings: .indigo
        case .chatMedia: .green
        case .blurry: .purple
        case .smartCategories: .pink
        case .largeFiles: .blue
        case .bursts: .teal
        case .livePhotos: .green
        case .videoCompression: .indigo
        case .photoCompression: .mint
        case .organizeAlbums: .cyan
        }
    }
}

@MainActor
@ViewBuilder
func cleanupDestinationView(for tool: CleanupTool) -> some View {
    switch tool {
    case .duplicates:
        DuplicateFinderView()
    case .similar:
        SimilarPhotosView()
    case .screenshots:
        ScreenshotCleanerView()
    case .textPhotos:
        TextPhotosView()
    case .screenRecordings, .chatMedia:
        MediaCleanerView(tool: tool)
    case .blurry:
        BlurryPhotosView()
    case .smartCategories:
        SmartCategoriesView()
    case .largeFiles:
        LargeFilesView()
    case .bursts:
        BurstCleanerView()
    case .livePhotos:
        LivePhotosConverterView()
    case .videoCompression:
        VideoCompressionView()
    case .photoCompression:
        PhotoCompressionView()
    case .organizeAlbums:
        OrganizeAlbumsView()
    }
}

/// Hosts a cleanup destination while allowing an in-flight scan to outlive a
/// popped navigation destination. A new host shows the continuation controls
/// until the runner finishes, then the existing tool view restores its result.
struct CleanupDestinationHost: View {
    let tool: CleanupTool

    @Environment(ScanSessionCoordinator.self) private var scanCoordinator
    @State private var showingTool = false

    var body: some View {
        Group {
            if showingTool || !scanCoordinator.isRunning(tool) {
                cleanupDestinationView(for: tool)
            } else if let session = scanCoordinator.session(for: tool) {
                ScanSessionContinuationView(tool: tool, session: session)
            }
        }
        .onAppear {
            guard !showingTool else { return }
            if scanCoordinator.isRunning(tool) {
                // Keep the detached scan on its continuation screen. The
                // existing view model cannot display an in-flight run created
                // by an earlier destination instance.
                return
            }
            scanCoordinator.attach(tool)
            showingTool = true
        }
        .onChange(of: scanCoordinator.isRunning(tool)) { _, isRunning in
            if !isRunning {
                scanCoordinator.attach(tool)
                showingTool = true
            }
        }
        .onDisappear {
            scanCoordinator.detach(tool)
        }
    }
}

/// The last scan result per scan-only tool, kept for this app run, so the
/// Cleanup home shows "12 found" instead of "Not scanned" after a scan.
@MainActor
enum ScanResults {
    struct ScanStart {
        let epoch: Int
        fileprivate let tool: CleanupTool
        fileprivate let listRevision: Int
    }

    private struct Badge {
        let count: Int
        let listRevision: Int
        let fromLiveList: Bool
    }

    private static var badges: [CleanupTool: Badge] = [:]
    static var counts: [CleanupTool: Int] { badges.mapValues(\.count) }
    private(set) static var epoch = 0
    private static var lastHandledGeneration = 0

    /// Capture before the scan's first await. A live list can change before
    /// PhotoKit delivers its coalesced library notification.
    static func captureStart(for tool: CleanupTool) -> ScanStart {
        ScanStart(epoch: epoch, tool: tool, listRevision: badges[tool]?.listRevision ?? 0)
    }

    /// Deletion, pruning or filtering published the current list for this tool.
    static func record(_ tool: CleanupTool, count: Int) {
        let revision = (badges[tool]?.listRevision ?? 0) + 1
        badges[tool] = Badge(count: count, listRevision: revision, fromLiveList: true)
    }

    /// Accept a newer scan even when the previous badge came from a deletion.
    /// Preserve the list revision so an older in-flight result cannot follow it.
    static func record(count: Int, from start: ScanStart) {
        guard start.epoch == epoch,
              start.listRevision == (badges[start.tool]?.listRevision ?? 0) else { return }
        badges[start.tool] = Badge(count: count, listRevision: start.listRevision, fromLiveList: false)
    }

    static func libraryChanged(to generation: Int) {
        guard generation != lastHandledGeneration else { return }
        lastHandledGeneration = generation
        invalidate()
    }

    /// PhotoKit does not identify the mutation that produced this notification.
    /// Keep the current list's count through a tool's own deletion callback.
    static func invalidate() {
        epoch += 1
        badges = badges.filter { $0.value.fromLiveList }
    }

    static func permissionChanged() {
        epoch += 1
        badges.removeAll()
    }

    static func resetForTesting() {
        badges.removeAll()
        epoch = 0
        lastHandledGeneration = 0
    }
}
