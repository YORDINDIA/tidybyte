import Photos
import SwiftUI
import SwiftData

struct SwipeHomeView: View {
    @Environment(\.modelContext) private var modelContext
    @Environment(AppNavigation.self) private var appNavigation
    @State private var selectedRoute: SwipeSessionRoute?
    @State private var showSwipeGuide = false
    // A navigation push can be lost between the sheet binding clearing and
    // UIKit finishing dismissal. Only consume queued filters after onDismiss.
    @State private var guideVisible = false
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var showAlbumSelection = false
    @State private var pendingAlbumFilter: SwipeFilter?
    @State private var showDateSelection = false
    @State private var pendingDateFilter: SwipeFilter?
    @State private var libraryTotalCount: Int = 0
    @State private var swipedRecordCount: Int = 0
    /// Photos marked for deletion and kept for later, per saved deck.
    @State private var markedCounts: [String: Int] = [:]

    @AppStorage(AppPreferences.Key.defaultSwipeFilter) private var defaultFilterRaw: String = DefaultSwipeFilterPreference.notSwipedYet.rawValue

    // The service is the app-wide singleton — every surface shares one image
    // cache, so identity survives body re-evals without @State (APP-10/A11).
    private let photoService = PhotoLibraryService.shared

    private var defaultFilterPreference: DefaultSwipeFilterPreference {
        DefaultSwipeFilterPreference(rawValue: defaultFilterRaw) ?? .notSwipedYet
    }

    var body: some View {
        mainContent
        .localizedNavigationTitle("Swipe")
        .sheet(isPresented: $showSwipeGuide, onDismiss: {
            guideVisible = false
            consumePendingFilter()
        }) {
            SwipeGuideView().onAppear { guideVisible = true }
        }
        .navigationDestination(item: $selectedRoute) { route in
            SwipeSessionHostView(
                route: route,
                photoService: photoService,
                modelContext: modelContext
            )
        }
        .onChange(of: appNavigation.swipeDismissRequestID) { _, _ in
            showSwipeGuide = false
            // APP-07: a live session with uncommitted deletions must run its
            // review instead of being torn down here. Nil-ing the route removes
            // the navigationDestination that hosts the session (and anything it
            // pushed), so the review could not survive.
            if let session = appNavigation.activeSwipeSession, session.needsDeletionDecision {
                session.requestDeletionReview()
                return
            }
            selectedRoute = nil
        }
        .onChange(of: appNavigation.pendingSwipeFilter) { _, _ in
            consumePendingFilter()
        }
        .modifier(SwipeHomeRefresh(selectedRoute: selectedRoute, consumePendingFilter: consumePendingFilter,
                                   refreshHomeCounts: refreshHomeCounts))
        .sheet(isPresented: $showAlbumSelection, onDismiss: {
            // Start the session only after the sheet has fully dismissed —
            // pushing a navigationDestination while a sheet is dismissing in the
            // same update drops the push.
            if let filter = pendingAlbumFilter {
                pendingAlbumFilter = nil
                startSwipeSession(with: filter)
            }
        }) {
            SwipeAlbumPickerSheet(photoService: photoService) { albumId in
                pendingAlbumFilter = .specificAlbum(id: albumId)
            }
        }
        .sheet(isPresented: $showDateSelection, onDismiss: {
            // Same dismiss-then-push pattern as the album sheet: starting the
            // session during sheet dismissal drops the navigation push.
            if let filter = pendingDateFilter {
                pendingDateFilter = nil
                startSwipeSession(with: filter)
            }
        }) {
            SwipeDateCutoffSheet { cutoff in
                pendingDateFilter = .allMediaBefore(date: cutoff, includingWholeDay: true)
            }
        }
    }

    private var mainContent: some View {
        ScrollView {
            VStack(spacing: Spacing.xxl) {
                // Limited access is the state that makes the whole app look
                // broken, so it is surfaced before anything else on the screen.
                LimitedLibraryBanner()
                    .padding(.horizontal, Spacing.lg)

                // Hero header
                heroHeader
                    .fadeSlideIn()

                // Filter cards
                VStack(spacing: Spacing.md) {
                    filterCard(
                        title: "Not Swiped Yet",
                        description: "Photos you haven't reviewed yet",
                        icon: "sparkles",
                        color: .blue,
                        filter: .notSwipedYet,
                        isDefault: defaultFilterPreference == .notSwipedYet,
                        marked: marked(.notSwipedYet)
                    )
                    .fadeSlideIn(delay: 0.05)

                    if #available(iOS 18, *) {
                        filterCard(
                            title: "Worst Shots",
                            description: "Review low-scoring photos, lowest first",
                            icon: "camera.metering.unknown",
                            color: .orange,
                            filter: .worstShots,
                            tag: "Scans library",
                            marked: marked(.worstShots)
                        )
                        .fadeSlideIn(delay: 0.08)
                    }

                    filterCard(
                        title: "Largest First",
                        description: "Biggest photos and videos first",
                        icon: "arrow.up.arrow.down",
                        color: .green,
                        filter: .largestFirst,
                        tag: "Scans library",
                        marked: marked(.largestFirst)
                    )
                    .fadeSlideIn(delay: 0.09)

                    filterCard(
                        title: "All Media",
                        description: "Every photo and video, including ones you skipped",
                        icon: "photo.on.rectangle.angled",
                        color: .purple,
                        filter: .allMedia,
                        isDefault: defaultFilterPreference == .allMedia,
                        count: libraryTotalCount > 0 ? libraryTotalCount : nil,
                        marked: marked(.allMedia)
                    )
                    .fadeSlideIn(delay: 0.1)

                    filterCard(
                        title: "Photos Before a Date",
                        description: "Review photos and videos taken on or before a date",
                        icon: "calendar",
                        color: .indigo,
                        filter: nil,
                        marked: marked(keyPrefix: "allMediaBefore."),
                        onCustomAction: { showDateSelection = true }
                    )
                    .fadeSlideIn(delay: 0.12)

                    filterCard(
                        title: "Not in Any User Album",
                        description: "Photos not organized into your albums",
                        icon: "folder.badge.questionmark",
                        color: .cyan,
                        filter: .notInAnyAlbum,
                        isDefault: defaultFilterPreference == .notInAnyAlbum,
                        marked: marked(.notInAnyAlbum)
                    )
                    .fadeSlideIn(delay: 0.15)

                    filterCard(
                        title: "Specific Album",
                        description: "Review photos from a specific album",
                        icon: "rectangle.stack",
                        color: .teal,
                        filter: nil,
                        marked: marked(keyPrefix: "album.")
                    )
                    .fadeSlideIn(delay: 0.2)
                }
                .padding(.horizontal, Spacing.lg)
            }
            .padding(.bottom, Spacing.xxl)
            // Cards stop stretching across a landscape iPad.
            .readableWidth()
        }
    }

    // MARK: - Hero Header

    private var heroHeader: some View {
        let markedCount = marked(defaultFilterPreference.swipeFilter)
        return VStack(alignment: .leading, spacing: Spacing.md) {
            if libraryTotalCount > 0, swipedRecordCount > 0 {
                ProgressView(value: Double(swipedRecordCount), total: Double(libraryTotalCount)) {
                    Text("\(swipedRecordCount) of \(libraryTotalCount) reviewed")
                        .font(.subheadline.weight(.semibold).monospacedDigit())
                }
                .tint(Color.actionText)
            }

            Button {
                HapticHelper.impact(.light)
                startSwipeSession(with: defaultFilterPreference.swipeFilter)
            } label: {
                if markedCount > 0 {
                    VStack(spacing: Spacing.xs) {
                        Text(defaultFilterPreference.title).font(.headline)
                        Label(L10n.format("%lld item marked for deletion", fallback: "%lld items marked for deletion", markedCount),
                              systemImage: "trash")
                            .font(.subheadline)
                        PrimaryActionLabel(title: "Resume Session", icon: "play.fill")
                            .padding(.top, Spacing.sm)
                    }
                    .glassCard()
                } else {
                    Label("Start with \(defaultFilterPreference.title)", systemImage: "play.fill")
                        .font(.headline)
                        .frame(maxWidth: .infinity)
                        .padding(.horizontal, Spacing.lg)
                        .padding(.vertical, Spacing.md + 2)
                        .frame(minHeight: 48)
                        .foregroundStyle(.white)
                        .background(Color.actionFill, in: RoundedRectangle(cornerRadius: CornerRadius.medium))
                }
            }
            .scaleOnPress()
            .multilineTextAlignment(.center)

            Button {
                showSwipeGuide = true
            } label: {
                Label("Swipe Guide", systemImage: "questionmark.circle")
                    .font(.subheadline.weight(.semibold))
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .foregroundStyle(Color.actionText)

            Text("Choose a filter to start reviewing your photos")
                .font(.subheadline)
                .foregroundStyle(Color.footnoteText)
                .accessibilityAddTraits(.isHeader)
        }
        .padding(.horizontal, Spacing.lg)
    }

    // MARK: - Filter Card

    // `LocalizedStringKey`, not `String`: every call site passes a literal, and
    // a `String` parameter would render it raw instead of resolving it against
    // the environment locale the app injects at the root.
    private func filterCard(
        title: LocalizedStringKey,
        description: LocalizedStringKey,
        icon: String,
        color: Color,
        filter: SwipeFilter?,
        isDefault: Bool = false,
        count: Int? = nil,
        tag: LocalizedStringKey? = nil,
        marked: Int = 0,
        onCustomAction: (() -> Void)? = nil
    ) -> some View {
        Button {
            HapticHelper.impact(.light)
            if let onCustomAction {
                onCustomAction()
            } else if let filter {
                startSwipeSession(with: filter)
            } else {
                // The picker sheet loads its own album list on appear.
                showAlbumSelection = true
            }
        } label: {
            HStack(spacing: Spacing.md) {
                // At accessibility sizes give the full leading edge to the
                // title and description instead of reserving a 60pt icon slot.
                if !dynamicTypeSize.isAccessibilitySize {
                    Image(systemName: icon)
                        .font(.title2)
                        .foregroundStyle(color)
                        .scaledSquare(36)
                        .accessibilityHidden(true)
                }

                VStack(alignment: .leading, spacing: Spacing.xs) {
                    filterHeading(title, isDefault: isDefault, tag: tag, count: count)
                    Text(description)
                        .font(.subheadline)
                        .foregroundStyle(Color.footnoteText)
                    if marked > 0 {
                        // Kept for later: nothing is deleted until the user confirms.
                        Label(
                            L10n.format("%lld item marked for deletion", fallback: "%lld items marked for deletion", marked),
                            systemImage: "trash"
                        )
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.primary)
                    }
                }
                .multilineTextAlignment(.leading)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)

                Image(systemName: "chevron.forward")
                    .font(.caption.bold())
                    .foregroundStyle(.tertiary)
                    .accessibilityHidden(true)
            }
            .glassCard()
        }
        .scaleOnPress()
        // Reads as one control: the icon, the "Default" pill, the title, and the
        // description would otherwise become four separate VoiceOver stops.
        .accessibilityElement(children: .combine)
    }

    @ViewBuilder
    private func filterHeading(
        _ title: LocalizedStringKey, isDefault: Bool, tag: LocalizedStringKey?, count: Int?
    ) -> some View {
        let name = Text(title).font(.headline).foregroundStyle(.primary)
        // Try inline metadata only when the entire translated line fits.
        // The fallback lets even a long default title and count wrap freely.
        ViewThatFits(in: .horizontal) {
            HStack(spacing: Spacing.sm) {
                name
                filterMetadata(isDefault: isDefault, tag: tag, count: count)
            }
            VStack(alignment: .leading, spacing: Spacing.xs) {
                name
                filterMetadata(isDefault: isDefault, tag: tag, count: count)
            }
        }
    }

    @ViewBuilder
    private func filterMetadata(isDefault: Bool, tag: LocalizedStringKey?, count: Int?) -> some View {
        if isDefault {
            Text("Default")
                .font(.caption2.bold())
                .foregroundStyle(Color.actionText)
                .padding(.horizontal, Spacing.sm)
                .padding(.vertical, 2)
                .background(Color.actionText.opacity(0.12), in: RoundedRectangle(cornerRadius: CornerRadius.small))
        }
        if let tag {
            Text(tag)
                .font(.caption.bold())
                .foregroundStyle(Color.footnoteText)
        }
        if let count {
            Text(verbatim: L10n.format("%lld items", count))
                .font(.caption.monospacedDigit())
                .foregroundStyle(Color.footnoteText)
        }
    }

    private func marked(_ filter: SwipeFilter) -> Int {
        filter.deckKey.flatMap { markedCounts[$0] } ?? 0
    }

    /// Decks picked from a sheet (a date, an album) share one card.
    private func marked(keyPrefix: String) -> Int {
        markedCounts.filter { $0.key.hasPrefix(keyPrefix) }.values.reduce(0, +)
    }

    private func refreshHomeCounts() async {
        // Count only marked photos still in the library. With the whole library
        // readable, a missing one was deleted elsewhere: drop it from every deck.
        let counts = await Self.liveMarkedCounts(context: modelContext) { ids in
            await photoService.existingIds(ids)
        }
        guard !Task.isCancelled else { return }
        markedCounts = counts
        let total = await photoService.totalAssetCount()
        guard !Task.isCancelled else { return }
        // Off the main actor: a long swipe history is tens of thousands of rows,
        // and this runs after every library change while the tab is open.
        let identifiers = await SwipeHistoryReader.load(container: modelContext.container)
        guard !Task.isCancelled else { return }
        let reviewed = await Self.reviewedCount(identifiers: identifiers, total: total) { ids in
            await photoService.existingIds(ids)
        }
        guard !Task.isCancelled else { return }
        libraryTotalCount = total
        swipedRecordCount = reviewed
    }

    static func liveMarkedCounts(
        context: ModelContext, existingIds: @MainActor ([String]) async -> Set<String>
    ) async -> [String: Int] {
        let marked = SwipeDeckStore.markedByDeck(context: context)
        let requested = Set(marked.values.joined())
        guard !requested.isEmpty else { return [:] }
        let hadFullAccess = SavedScanStore.canTrustLibrary()
        let live = await existingIds(Array(requested))
        guard !Task.isCancelled else { return [:] }
        SwipeDeckStore.pruneMissingMarks(requested: requested, found: live, hadFullAccess: hadFullAccess, context: context)
        return marked.mapValues { $0.intersection(live).count }.filter { $0.value > 0 }
    }

    static func reviewedCount(
        identifiers: [String], total: Int, existingIds: @MainActor ([String]) async -> Set<String>
    ) async -> Int {
        guard !identifiers.isEmpty else { return 0 }
        let live = await existingIds(identifiers)
        return min(total, live.count)
    }

    private func startSwipeSession(with filter: SwipeFilter, deckKey: String? = nil) {
        selectedRoute = SwipeSessionRoute(filter: filter, deckKey: deckKey)
    }

    /// Consumes a pending filter set by another tab (e.g., Storage → Swipe deep-link).
    ///
    /// A1 (review-pass fix): the gate must live HERE, not only in
    /// AppNavigation.showSwipeSession. Setting `pendingSwipeFilter` alone made
    /// this observer drain the queue instantly — tearing down a mounted session
    /// with uncommitted deletions even though showSwipeSession had "gated" it.
    /// Now a gated session keeps the filter parked until its review resolves;
    /// SwipeHomeView.onAppear picks it up once the route is gone.
    private func consumePendingFilter() {
        guard appNavigation.pendingSwipeFilter != nil else { return }
        if showSwipeGuide || guideVisible {
            showSwipeGuide = false
            return
        }
        if let session = appNavigation.activeSwipeSession, session.needsDeletionDecision {
            session.requestDeletionReview()
            return
        }
        let deckKey = appNavigation.pendingSwipeDeckKey
        guard let filter = appNavigation.consumePendingSwipeFilter() else { return }
        // If a previous swipe session is still mounted (no pending deletions),
        // clear it first so the next route builds a fresh view model.
        selectedRoute = nil
        Task { @MainActor in
            await Task.yield()
            startSwipeSession(with: filter, deckKey: deckKey)
        }
    }
}

/// Date picker for the "Photos Before a Date" swipe filter. The session
/// starts on sheet dismissal (same pattern as the album picker) so the
/// navigation push isn't dropped while the sheet is still up.
///
/// Co-located with SwipeHomeView instead of its own file so the XcodeGen
/// project doesn't need regenerating to pick up a new source file.
struct SwipeDateCutoffSheet: View {
    /// Called with the chosen cutoff date. The session starts on dismissal.
    let onStart: (Date) -> Void

    @State private var cutoff: Date = Calendar.current.date(byAdding: .year, value: -1, to: .now) ?? .now
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            // Scrolls, so the note under the calendar is never clipped on a
            // small phone or at large text sizes.
            ScrollView {
            VStack(spacing: Spacing.lg) {
                HStack(spacing: Spacing.sm) {
                    presetButton(title: "6 Months", months: -6)
                    presetButton(title: "1 Year", months: -12)
                    presetButton(title: "3 Years", months: -36)
                }

                DatePicker(
                    "Date",
                    selection: $cutoff,
                    in: ...Date.now,
                    displayedComponents: [.date]
                )
                .datePickerStyle(.graphical)

                Text("The session includes every photo and video taken on or before this date.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }
            .padding()
            }
            .localizedNavigationTitle("Photos Before a Date")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Start") {
                        onStart(cutoff)
                        dismiss()
                    }
                    .font(.headline)
                }
            }
        }
        .presentationDetents([.large])
    }

    private func presetButton(title: LocalizedStringKey, months: Int) -> some View {
        let target = Calendar.current.date(byAdding: .month, value: months, to: .now) ?? .now
        let isSelected = Calendar.current.isDate(cutoff, inSameDayAs: target)
        return Button {
            HapticHelper.selection()
            cutoff = target
        } label: {
            Text(title)
                .font(.caption.weight(.semibold))
                .padding(.horizontal, Spacing.md)
                .padding(.vertical, Spacing.sm)
                .frame(maxWidth: .infinity)
                .background(isSelected ? Color.actionFill : Color.cardSurface, in: Capsule())
                .foregroundStyle(isSelected ? .white : .primary)
        }
        .buttonStyle(.plain)
    }
}

/// Reads the swipe history for the home counts without touching the main
/// actor. It uses its own `ModelContext` on the shared container, so it never
/// shares model objects with the main context; only plain strings come back.
/// `SwipeSessionViewModel` saves after every record, so every decision is in
/// the store by the time a library change refreshes the home screen.
enum SwipeHistoryReader {
    /// Held while rows are read. Reading a row that another context has deleted
    /// can trap, and `try?` does not catch that.
    private static let rowsInUse = NSLock()

    /// Runs a delete and its save while no background read holds rows.
    static func whileIdle<T>(_ change: () throws -> T) rethrows -> T {
        try rowsInUse.withLock(change)
    }

    /// The distinct asset identifiers with a swipe record, in store order.
    /// A legacy duplicate record costs nothing extra downstream.
    /// `whileReading` runs with the rows in hand, for tests.
    static func identifiers(container: ModelContainer, whileReading: () -> Void = {}) -> [String] {
        let stored = whileIdle { () -> [String] in
            let context = ModelContext(container)
            let records = (try? context.fetch(FetchDescriptor<SwipeRecord>())) ?? []
            whileReading()
            return records.map(\.assetLocalIdentifier)
        }
        return distinct(stored)
    }

    /// Runs `identifiers(container:)` on a background thread.
    static func load(container: ModelContainer, whileReading: @escaping @Sendable () -> Void = {}) async -> [String] {
        await Task.detached(priority: .userInitiated) {
            SwipeHistoryReader.identifiers(container: container, whileReading: whileReading)
        }.value
    }

    /// The first occurrence of each identifier, order kept.
    static func distinct(_ identifiers: [String]) -> [String] {
        var seen = Set<String>()
        seen.reserveCapacity(identifiers.count)
        return identifiers.filter { seen.insert($0).inserted }
    }
}

struct SwipeHomeRefresh: ViewModifier {
    @Environment(LibraryChangeMonitor.self) private var libraryMonitor
    let selectedRoute: SwipeSessionRoute?
    let consumePendingFilter: () -> Void
    let refreshHomeCounts: @MainActor () async -> Void

    func body(content: Content) -> some View {
        content
            .onAppear {
                consumePendingFilter()
            }
            .onChange(of: selectedRoute) { oldRoute, newRoute in
                if oldRoute != nil, newRoute == nil {
                    Task { await refreshHomeCounts() }
                }
            }
            .task(id: libraryMonitor.generation) {
                await refreshHomeCounts()
            }
    }
}
