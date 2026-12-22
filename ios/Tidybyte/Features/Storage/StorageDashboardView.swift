import SwiftUI
import SwiftData
import Charts
import UIKit

enum BreakdownMode: String, CaseIterable {
    case byYear = "By Year"
    case bySource = "By Source"

    /// Raw value stays English (stable identity); this is what the segmented
    /// control shows. Literals, not `rawValue`, so the extractor can see them.
    var displayName: String {
        switch self {
        case .byYear: L10n.string("By Year")
        case .bySource: L10n.string("By Source")
        }
    }
}

struct StorageDashboardView: View {
    @State private var viewModel = StorageDashboardViewModel()
    @Environment(\.modelContext) private var modelContext
    @Environment(\.openURL) private var openURL
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(AppNavigation.self) private var appNavigation
    @Environment(LibraryChangeMonitor.self) private var libraryMonitor
    @Environment(PhotoPermissionHandler.self) private var permissionHandler
    @Environment(\.locale) private var locale

    @State private var breakdownMode: BreakdownMode = .byYear
    @State private var yearOrder: StorageYearOrder = .mostRecent

    var body: some View {
        ScrollView {
            if viewModel.isLoading {
                dashboardSkeleton
            } else {
                VStack(spacing: Spacing.xl) {
                    LimitedLibraryBanner(note: "Library figures below cover only the photos you selected; device totals cover the whole device.")

                    deviceStorageSection
                    if !viewModel.wins.isEmpty {
                        reclaimHeroSection
                    }
                    savingsSection
                    storageBreakdownSection
                    whereStorageGoesSection
                    iCloudSection
                    appsAndOtherStorageSection
                    recentlyDeletedSection

                    if !viewModel.cameraFormats.isEmpty {
                        cameraFormatSection
                    }
                    trendSection
                }
                .padding(Spacing.lg)
                .readableWidth()
            }
        }
        .localizedNavigationTitle("Storage")
        .pullToRefresh {
            await viewModel.refresh(modelContext: modelContext)
        }
        .task(id: libraryMonitor.generation) {
            await viewModel.sync(to: libraryMonitor.generation, modelContext: modelContext)
        }
    }

    private var cameraFormatSection: some View {
        GlassCard {
            VStack(alignment: .leading, spacing: Spacing.md) {
                Text("Camera Formats").font(.headline)
                ForEach(viewModel.cameraFormats) { format in
                    VStack(alignment: .leading, spacing: Spacing.xs) {
                        Text("\(format.id): \(format.count) items").font(.subheadline)
                        Text(MediaCleanerViewModel.sizeLabel(format.assets))
                            .font(.caption).foregroundStyle(.secondary)
                    }
                }
                Text("These formats can overlap. Sizes describe your library, not space you will free.")
                    .font(.caption).foregroundStyle(.secondary)
                Text("ProRAW, ProRes, and RAW+JPEG totals are unavailable from the Photos subtype metadata used here.")
                    .font(.caption).foregroundStyle(.secondary)
                Text("For smaller future captures, open Settings → Camera → Formats and review High Efficiency, ProRAW, and ProRes where available. This does not change existing media.")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    // MARK: - Skeleton

    private var dashboardSkeleton: some View {
        VStack(spacing: Spacing.xl) {
            ProgressView("Analyzing your library")
                .padding(.vertical, Spacing.md)

            // A small loading state keeps the scan legible even on a cold
            // launch without building a second copy of the entire dashboard.
            GlassCard {
                VStack(alignment: .leading, spacing: Spacing.md) {
                    SkeletonBar(width: 130, height: 16)
                    SkeletonBar(height: 12)
                    SkeletonBar(width: 180, height: 12)
                }
            }
            .accessibilityHidden(true)

            GlassCard {
                VStack(alignment: .leading, spacing: Spacing.md) {
                    SkeletonBar(width: 140, height: 20)
                    SkeletonBar(height: 68)
                    ForEach(0..<3, id: \.self) { _ in SkeletonActionRow() }
                }
            }
            .accessibilityHidden(true)
        }
        .padding(Spacing.lg)
        .readableWidth()
    }

    // MARK: - Reclaimable Hero

    private var reclaimHeroSection: some View {
        GlassCard {
            VStack(alignment: .leading, spacing: Spacing.md) {
                if viewModel.totalReclaimable > 0 {
                    VStack(alignment: .leading, spacing: Spacing.xs) {
                        Text("You Could Free")
                            .font(.headline)
                            .accessibilityAddTraits(.isHeader)
                        Text("Up to \(viewModel.totalReclaimable.formattedFileSize)")
                            .font(.title.bold().monospacedDigit())
                        Text("On this iPhone. Live Photos and large videos count at about half their size.")
                            .font(.footnote)
                            .foregroundStyle(Color.footnoteText)
                    }
                } else {
                    Text("Review")
                        .font(.headline)
                        .accessibilityAddTraits(.isHeader)
                }

                // The destination, size estimate and action are one target.
                // Every alternative gets the same full-row hit area.
                ForEach(viewModel.wins) { win in
                    let primary = win.id == viewModel.wins.first?.id
                    Button {
                        handle(win.action)
                    } label: {
                        StorageReviewLabel(win: win, primary: primary)
                            .id(locale)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("storage.review.\(win.id)")
                }
            }
        }
    }

    // MARK: - Your Savings

    /// Entry point into Activity & Savings. Always rendered (unlike the reclaim
    /// hero, which needs data-backed wins) so the feature is discoverable before
    /// the user has cleaned anything.
    private var savingsSection: some View {
        GlassCard {
            Button {
                HapticHelper.impact(.light)
                handle(.activity)
            } label: {
                HStack(spacing: Spacing.md) {
                    Image(systemName: "chart.line.uptrend.xyaxis")
                        .font(.title3)
                        .foregroundStyle(.green)
                        .frame(width: 32)

                    VStack(alignment: .leading, spacing: Spacing.xs) {
                        Text("Your Savings")
                            .font(.subheadline.bold())
                            .foregroundStyle(.primary)
                        if viewModel.lifetimeItemCount > 0 {
                            // "Zero KB freed" would be misleading — the items
                            // really were cleaned, their sizes just weren't
                            // readable (iCloud-only assets report 0 bytes).
                            Text("\(savingsHeadline) · \(viewModel.lifetimeItemCount) items cleaned")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        } else {
                            Text("Track everything you clean up over time")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }

                    Spacer()

                    Image(systemName: "chevron.forward")
                        .font(.caption.bold())
                        .foregroundStyle(.tertiary)
                }
                .padding(.vertical, Spacing.xs)
            }
            .buttonStyle(.plain)
        }
    }

    /// "X cleaned up" when a size is known, otherwise an honest size-free label.
    ///
    /// Both branches resolve through `L10n`. The call site is
    /// `Text("\(savingsHeadline) · \(count) items cleaned")`, which localizes
    /// its own template but substitutes this value as a `%@` argument — so a
    /// raw `String` here stayed English inside an otherwise-translated
    /// sentence. `"Sizes unavailable"` reuses the existing key that
    /// `MediaCleanerViewModel` already resolves, so both screens say the same
    /// thing in every language.
    private var savingsHeadline: String {
        viewModel.lifetimeFreedBytes > 0
            ? L10n.format("%@ cleaned up", viewModel.lifetimeFreedBytes.formattedFileSize)
            : L10n.string("Sizes unavailable")
    }

    // MARK: - Recently Deleted

    /// Always-shown shortcut to empty the Photos trash. PhotoKit doesn't expose the
    /// "Recently Deleted" album (Apple hides it from third-party apps), so — unlike the
    /// reclaim wins — this can't be counted or sized; it's a static hand-off to Photos.
    /// Rendered outside `reclaimHeroSection` so it stays visible even when there are no
    /// data-backed reclaimable wins.
    ///
    /// The name below is display copy, never an identifier: nothing in the app compares
    /// it against `PHAssetCollection.localizedTitle`, so translating it cannot break a
    /// lookup. The system title is only ever read (the album lists), never matched.
    private var recentlyDeletedSection: some View {
        GlassCard {
            Button {
                if let url = URL(string: "photos-redirect://") { openURL(url) }
            } label: {
                opportunityRow(
                    icon: "trash",
                    color: .gray,
                    title: "Recently Deleted",
                    detail: "Open Photos, find Recently Deleted under Utilities, then unlock it and delete the items you no longer need."
                )
            }
            .buttonStyle(.plain)
        }
    }

    // MARK: - Library Breakdown (Donut)

    private var storageBreakdownSection: some View {
        GlassCard {
            VStack(spacing: Spacing.lg) {
                Text("Library Breakdown")
                    .font(.headline)
                    .frame(maxWidth: .infinity, alignment: .leading)

                if viewModel.categories.isEmpty {
                    if permissionHandler.permissionState == .limited {
                        Text("No Photos Shared Yet").font(.subheadline)
                    } else {
                        EmptyStateView(icon: "photo.on.rectangle", title: "No Media", message: "Your library is empty.", iconColor: .blue)
                    }
                } else if viewModel.totalLibrarySize == 0 || dynamicTypeSize.isAccessibilitySize {
                    // Large text and unknown totals need room outside a donut.
                    libraryTotal
                    libraryLegend
                } else {
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: Spacing.xl) {
                            libraryDonut
                            libraryLegend.frame(minWidth: 320)
                        }
                        VStack(spacing: Spacing.lg) {
                            libraryDonut
                            libraryLegend
                        }
                    }
                }
            }
        }
    }

    private var libraryTotal: some View {
        VStack(spacing: Spacing.xs) {
            Text(sizeDescription(viewModel.totalLibrarySize))
                .font(.title3.bold())
            Text(L10n.format("%lld item", fallback: "%lld items", viewModel.totalItemCount))
                .font(.caption)
                .foregroundStyle(Color.footnoteText)
        }
        .multilineTextAlignment(.center)
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .combine)
    }

    private var libraryDonut: some View {
        ZStack {
            Chart(viewModel.categories.filter { $0.bytes > 0 }) { category in
                SectorMark(
                    angle: .value("Size", category.bytes),
                    innerRadius: .ratio(0.72),
                    angularInset: 2
                )
                .foregroundStyle(category.color)
                .cornerRadius(CornerRadius.small)
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Library breakdown")
            .accessibilityValue(viewModel.categories
                .map { "\(L10n.string($0.name)) \(sizeDescription($0.bytes))" }
                .joined(separator: ", "))

            libraryTotal
                .lineLimit(1)
                .minimumScaleFactor(0.5)
                .frame(width: 118)
        }
        .frame(width: 192, height: 192)
    }

    private var libraryLegend: some View {
        VStack(spacing: Spacing.sm) {
            ForEach(viewModel.categories) { category in
                tappableLegendRow(category: category)
            }
        }
    }

    /// Used only for populated categories, where zero means no readable sizes.
    private func sizeDescription(_ bytes: Int64) -> String {
        bytes > 0 ? bytes.formattedFileSize : L10n.string("Sizes unavailable")
    }

    /// The tool a legend row opens, if any.
    private static func action(for categoryId: String) -> StorageAction? {
        switch categoryId {
        case "screenshots": .cleanup(.screenshots)
        case "videos": .cleanup(.videoCompression)
        case "livePhotos": .cleanup(.livePhotos)
        default: nil  // Photos and Other have no direct cleanup tool
        }
    }

    /// Legend row that navigates to the appropriate tool when tapped.
    @ViewBuilder
    private func tappableLegendRow(category: StorageCategory) -> some View {
        if let action = Self.action(for: category.id) {
            Button {
                handle(action)
            } label: {
                legendRowContent(category: category, isTappable: true)
            }
            .buttonStyle(.plain)
        } else {
            legendRowContent(category: category, isTappable: false)
        }
    }

    /// Chevron only on rows that open a tool, so a row that does nothing on
    /// tap does not look like one that does.
    private func legendRowContent(category: StorageCategory, isTappable: Bool) -> some View {
        // The slot is kept only when some row is tappable, so values
        // still line up; with no tappable row there is no gap.
        let showsSlot = isTappable || viewModel.categories.contains(where: { Self.action(for: $0.id) != nil })
        let chevron = Image(systemName: "chevron.forward")
            .font(.caption.bold())
            .foregroundStyle(.tertiary)
            .opacity(isTappable ? 1 : 0)
            .accessibilityHidden(true)
        return HStack(spacing: Spacing.sm) {
            Circle()
                .fill(category.color)
                .frame(width: 10, height: 10)
                .accessibilityHidden(true)
            adaptiveRow {
                VStack(alignment: .leading, spacing: Spacing.xs) {
                    Text(LocalizedStringKey(category.name))
                        .font(.subheadline.bold())
                    Text(L10n.format("%lld item", fallback: "%lld items", category.count))
                        .font(.caption)
                        .foregroundStyle(Color.footnoteText)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Text(sizeDescription(category.bytes))
                    .font(.subheadline.monospacedDigit().bold())
            }
            if showsSlot { chevron }
        }
        .frame(minHeight: 44)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
    }

    // MARK: - Device Storage

    /// Hidden when capacity could not be read, so it never shows
    /// "Zero KB used / Zero KB available".
    @ViewBuilder
    private var deviceStorageSection: some View {
        if viewModel.deviceStorage.totalCapacity > 0 {
            let storage = viewModel.deviceStorage
            let usedRatio = ratio(storage.usedCapacity, of: storage.totalCapacity)
            let isAlmostFull = usedRatio > 0.9
            GlassCard {
                VStack(alignment: .leading, spacing: Spacing.md) {
                    adaptiveRow {
                        Text("Device Storage")
                            .font(.headline)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .accessibilityAddTraits(.isHeader)
                        if isAlmostFull {
                            Label("Almost full", systemImage: "exclamationmark.triangle.fill")
                                .font(.footnote.bold())
                                .foregroundStyle(Color.destructiveText)
                        }
                    }
                    GeometryReader { geometry in
                        ZStack(alignment: .leading) {
                            Capsule().fill(Color.controlSurface)
                            Capsule()
                                .fill(isAlmostFull ? Color.destructive : Color.accentColor)
                                .frame(width: geometry.size.width * usedRatio)
                        }
                    }
                    .frame(height: 12)
                    .accessibilityHidden(true)

                    adaptiveRow {
                        Text("\(storage.usedCapacity.formattedFileSize) used")
                            .font(.subheadline)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .foregroundStyle(Color.footnoteText)
                        Text("\(storage.availableCapacity.formattedFileSize) available")
                            .font(.subheadline.bold())
                    }
                }
            }
        }
    }

    /// Give values their own line at accessibility text sizes.
    private var adaptiveRow: AnyLayout {
        dynamicTypeSize >= .xxLarge
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: Spacing.xs))
            : AnyLayout(HStackLayout(spacing: Spacing.sm))
    }

    // MARK: - Apps, System & Other

    private var appsAndOtherStorageSection: some View {
        GlassCard {
            VStack(spacing: Spacing.md) {
                Text("What Else Uses Storage")
                    .font(.headline)
                    .frame(maxWidth: .infinity, alignment: .leading)

                let total = viewModel.deviceStorage.totalCapacity
                // Hide the bar + legend when capacity couldn't be read or the estimate is empty,
                // so the card never renders misleading zeros — it still offers the Settings shortcut.
                if viewModel.canEstimateOtherStorage(hasFullAccess: permissionHandler.permissionState == .authorized) {
                    // Segmented bar splitting device capacity into media | apps-system-other | free.
                    GeometryReader { geometry in
                        let width = max(0, geometry.size.width - 4)
                        let mediaWidth = width * ratio(viewModel.onDeviceMediaSize, of: total)
                        let otherWidth = width * ratio(viewModel.appsAndOtherSize, of: total)

                        HStack(spacing: 2) {
                            RoundedRectangle(cornerRadius: CornerRadius.small)
                                .fill(Color.accentColor)
                                .frame(width: max(0, mediaWidth))
                            RoundedRectangle(cornerRadius: CornerRadius.small)
                                .fill(Color.otherCategory)
                                .frame(width: max(0, otherWidth))
                            // Flexible trailing segment fills the remainder = free space.
                            RoundedRectangle(cornerRadius: CornerRadius.small)
                                .fill(Color.cardSurface)
                        }
                    }
                    .frame(height: 16)

                    VStack(spacing: Spacing.sm) {
                        legendRow(style: Color.accentColor, title: L10n.string("Photos & Videos"), note: L10n.string("estimated"), bytes: viewModel.onDeviceMediaSize)
                        legendRow(style: Color.otherCategory, title: L10n.string("Apps, system & other"), note: L10n.string("estimated"), bytes: viewModel.appsAndOtherSize)
                    }

                    Text("Items in Recently Deleted still use space until Photos empties it, so \"Apps, system & other\" can grow right after a cleanup.")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }

                Text("TidyByte can't list single apps. iOS keeps that private. Manage it in Settings.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)

                // There is no public URL to deep-link the iPhone Storage screen.
                // `App-Prefs:root=General&path=STORAGE_MGMT` is a private/undocumented scheme that
                // risks App Store rejection, so it is deliberately NOT used. `openSettingsURLString`
                // (public) opens Settings at TidyByte's own page; the subtitle directs the user the
                // rest of the way. Do not "fix" this with the private scheme.
                Button {
                    if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                } label: {
                    opportunityRow(
                        icon: "gearshape",
                        color: .gray,
                        title: "Manage Apps & System Storage",
                        detail: "Open Settings ▸ General ▸ iPhone Storage"
                    )
                }
                .buttonStyle(.plain)
            }
        }
    }

    private func ratio(_ part: Int64, of total: Int64) -> CGFloat {
        total > 0 ? min(1, CGFloat(part) / CGFloat(total)) : 0
    }

    private func legendRow<S: ShapeStyle>(style: S, title: String, note: String, bytes: Int64) -> some View {
        HStack(spacing: Spacing.sm) {
            Circle()
                .fill(style)
                .frame(width: 10, height: 10)
            adaptiveRow {
                VStack(alignment: .leading, spacing: Spacing.xs) {
                    Text(title)
                        .font(.subheadline)
                    Text(note)
                        .font(.caption)
                        .foregroundStyle(Color.footnoteText)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Text(bytes.formattedFileSize)
                    .font(.subheadline.monospacedDigit().bold())
            }
        }
        .accessibilityElement(children: .combine)
    }

    // MARK: - Where Your Storage Goes

    private var whereStorageGoesSection: some View {
        GlassCard {
            VStack(spacing: Spacing.md) {
                Text("Where Your Storage Goes")
                    .font(.headline)
                    .frame(maxWidth: .infinity, alignment: .leading)

                let modePicker = Picker("Where Your Storage Goes", selection: $breakdownMode) {
                    ForEach(BreakdownMode.allCases, id: \.self) { mode in
                        Text(mode.displayName).tag(mode)
                    }
                }
                .labelsHidden()
                if dynamicTypeSize >= .xxLarge {
                    modePicker.pickerStyle(.menu).frame(minHeight: 44)
                } else {
                    modePicker.pickerStyle(.segmented)
                }

                let buckets = breakdownMode == .byYear ? yearOrder.apply(to: viewModel.byYear) : viewModel.bySource

                if buckets.isEmpty {
                    VStack(spacing: Spacing.sm) {
                        Image(systemName: "chart.bar.doc.horizontal")
                            .font(.title2)
                            .foregroundStyle(.secondary)
                        Text("No data available")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    .frame(minHeight: 80)
                    .frame(maxWidth: .infinity)
                } else {
                    adaptiveRow {
                        Label("Review with Swipe", systemImage: "hand.draw")
                            .font(.footnote.bold())
                            .foregroundStyle(Color.footnoteText)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        if breakdownMode == .byYear && buckets.count > 1 {
                            Picker("Sort", selection: $yearOrder) {
                                Text("Most recent").tag(StorageYearOrder.mostRecent)
                                Text("Largest First").tag(StorageYearOrder.largestFirst)
                            }
                            .pickerStyle(.menu)
                            .labelsHidden()
                            .font(.subheadline)
                            .tint(Color.actionText)
                            .frame(minHeight: 44)
                            .accessibilityIdentifier("storage.yearOrder")
                        }
                    }

                    VStack(spacing: 0) {
                        let maxBytes = max(1, buckets.map(\.bytes).max() ?? 1)
                        ForEach(Array(buckets.enumerated()), id: \.element.id) { index, bucket in
                            Button {
                                handle(bucket.swipeAction)
                            } label: {
                                breakdownRow(label: bucket.label, count: bucket.count, bytes: bucket.bytes, maxBytes: maxBytes)
                            }
                            .buttonStyle(.plain)
                            .accessibilityHint("Review with Swipe")
                            .accessibilityIdentifier("storage.bucket.\(bucket.id)")

                            if index < buckets.count - 1 {
                                Divider()
                            }
                        }
                    }
                }
            }
        }
    }

    private func breakdownRow(label: String, count: Int, bytes: Int64, maxBytes: Int64) -> some View {
        let ratio = min(1, max(0, CGFloat(bytes) / CGFloat(max(1, maxBytes))))
        return VStack(alignment: .leading, spacing: Spacing.xs) {
            HStack(spacing: Spacing.sm) {
                adaptiveRow {
                    VStack(alignment: .leading, spacing: Spacing.xs) {
                        Text(label)
                            .font(.subheadline.bold())
                        Text(L10n.format("%lld item", fallback: "%lld items", count))
                            .font(.caption)
                            .foregroundStyle(Color.footnoteText)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    Text(sizeDescription(bytes))
                        .font(.subheadline.monospacedDigit().bold())
                }
                Image(systemName: "chevron.forward")
                    .font(.caption.bold())
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)
            }

            GeometryReader { geo in
                ZStack(alignment: .leading) {
                    Capsule()
                        .fill(Color.cardSurface)
                    Capsule()
                        .fill(Color.accentColor.opacity(0.65))
                        .frame(width: bytes > 0 ? max(4, geo.size.width * ratio) : 0)
                }
            }
            .frame(height: 4)
        }
        .padding(.vertical, Spacing.sm)
        .contentShape(Rectangle())
    }

    // MARK: - iCloud

    private var iCloudSection: some View {
        GlassCard {
            VStack(spacing: Spacing.md) {
                HStack {
                    Image(systemName: "icloud")
                        .font(.title3)
                        .foregroundStyle(.blue)
                    Text("iCloud Status")
                        .font(.headline)
                    Spacer()
                }

                adaptiveRow {
                    cloudStat(L10n.string("Local"), count: viewModel.localCount, bytes: viewModel.onDeviceMediaSize)
                    if dynamicTypeSize >= .xxLarge {
                        Divider().padding(.vertical, Spacing.sm)
                    } else {
                        Divider().frame(height: 50)
                    }
                    cloudStat(L10n.string("iCloud Only"), count: viewModel.iCloudOnlyCount, bytes: viewModel.iCloudOnlySize)
                }
            }
        }
    }

    private func cloudStat(_ label: String, count: Int, bytes: Int64) -> some View {
        VStack(alignment: .leading, spacing: Spacing.xs) {
            Text(label)
                .font(.caption)
                .foregroundStyle(Color.footnoteText)
            Text("\(count)")
                .font(.title3.bold())
            Text(count == 0 ? "—" : sizeDescription(bytes))
                .font(.caption)
                .foregroundStyle(Color.footnoteText)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }

    // MARK: - Trend

    /// Days between the first and last snapshot, for honest wording: the
    /// chart can hold 2 snapshots taken 2 days apart.
    private var trendSpanLabel: String {
        guard let first = viewModel.snapshots.first?.capturedAt,
              let last = viewModel.snapshots.last?.capturedAt else { return "" }
        // Calendar days, not 24-hour spans: snapshots are taken once per day
        // at whatever time the app opens.
        let calendar = Calendar.current
        let days = calendar.dateComponents([.day], from: calendar.startOfDay(for: first), to: calendar.startOfDay(for: last)).day ?? 0
        return days < 1
            ? L10n.string("today")
            : L10n.format("in %lld day", fallback: "in %lld days", days)
    }

    /// Y range fitted to the data (with a margin), so a 1% change is visible
    /// instead of a flat line on a zero-based axis.
    private var trendDomain: ClosedRange<Int64> {
        let values = viewModel.snapshots.map(\.totalBytes)
        guard let low = values.min(), let high = values.max() else { return 0...1 }
        let margin = max((high - low) / 5, 50_000_000)
        return max(0, low - margin)...(high + margin)
    }

    private var trendSection: some View {
        GlassCard {
            VStack(spacing: Spacing.md) {
                Text("Library Size")
                    .font(.headline)
                    .frame(maxWidth: .infinity, alignment: .leading)

                if viewModel.snapshots.count < 2 {
                    VStack(spacing: Spacing.sm) {
                        Image(systemName: "chart.line.uptrend.xyaxis")
                            .font(.title)
                            .foregroundStyle(.secondary)
                        Text("Not enough data yet. TidyByte records the size once a day when you open the app.")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                    }
                    .frame(minHeight: 120)
                    .frame(maxWidth: .infinity)
                } else {
                    let first = viewModel.snapshots.first!
                    let last = viewModel.snapshots.last!
                    let delta = last.totalBytes - first.totalBytes
                    let summary = delta == 0
                        ? L10n.format("No change %@", trendSpanLabel)
                        : delta > 0
                        ? L10n.format("Library grew by %@ %@", delta.formattedFileSize, trendSpanLabel)
                        : L10n.format("Library shrank by %@ %@", abs(delta).formattedFileSize, trendSpanLabel)

                    Chart(viewModel.snapshots) { snapshot in
                        LineMark(
                            x: .value("Date", snapshot.capturedAt),
                            y: .value("Size", snapshot.totalBytes)
                        )
                        .foregroundStyle(Color.accentColor)
                        .interpolationMethod(.monotone)
                    }
                    .chartYScale(domain: trendDomain)
                    .frame(height: 150)
                    .chartYAxis {
                        AxisMarks { value in
                            AxisValueLabel {
                                if let bytes = value.as(Int64.self) {
                                    Text(bytes.formattedFileSize)
                                        .font(.caption2)
                                }
                            }
                        }
                    }
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("Library size chart")
                    .accessibilityValue("\(summary). Now \(last.totalBytes.formattedFileSize).")

                    HStack {
                        Image(systemName: delta == 0 ? "equal" : delta > 0 ? "arrow.up.right" : "arrow.down.right")
                        Text(summary)
                            .font(.caption)
                        Spacer()
                    }
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)

                    Text("This is library size, not free space on the iPhone.")
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
    }

    // MARK: - Cleanup Opportunities

    // `LocalizedStringKey`, not `String`: both call sites pass literals, and a
    // `String` parameter would render them raw.
    private func opportunityRow(
        icon: String,
        color: Color,
        title: LocalizedStringKey,
        detail: LocalizedStringKey
    ) -> some View {
        HStack(spacing: Spacing.md) {
            Image(systemName: icon)
                .foregroundStyle(color)
                .frame(width: 32)

            VStack(alignment: .leading, spacing: Spacing.xs) {
                Text(title)
                    .font(.subheadline.bold())
                    .foregroundStyle(.primary)
                Text(detail)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            Spacer()

            Image(systemName: "chevron.forward")
                .font(.caption.bold())
                .foregroundStyle(.tertiary)
        }
        .padding(.vertical, Spacing.xs)
    }

    // MARK: - Action Handling

    /// Central dispatcher for all Storage‑initiated actions.
    private func handle(_ action: StorageAction) {
        action.open(in: appNavigation)
    }
}

struct StorageReviewLabel: View {
    let win: ReclaimWin
    let primary: Bool
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        HStack(spacing: Spacing.md) {
            if !dynamicTypeSize.isAccessibilitySize {
                Image(systemName: win.symbol)
                    .font(.title3)
                    .frame(width: 36, height: 36)
                    .background(primary ? Color.white.opacity(0.16) : win.color.opacity(0.16),
                                in: RoundedRectangle(cornerRadius: CornerRadius.medium))
                    .accessibilityHidden(true)
            }
            VStack(alignment: .leading, spacing: Spacing.xs) {
                if primary {
                    Text("Review now")
                        .font(.caption.bold())
                }
                Text(win.title)
                    .font(.subheadline.bold())
                Text(win.detail)
                    .font(.footnote)
                    .foregroundStyle(primary ? Color.white : Color.footnoteText)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Image(systemName: "chevron.forward")
                .font(.caption.bold())
                .accessibilityHidden(true)
        }
        .multilineTextAlignment(.leading)
        .foregroundStyle(primary ? Color.white : Color.primary)
        .frame(minHeight: 48)
        .padding(primary ? Spacing.md : 0)
        .background(primary ? Color.actionFill : Color.clear,
                    in: RoundedRectangle(cornerRadius: CornerRadius.medium))
        .contentShape(Rectangle())
    }
}

private extension ReclaimWin {
    var symbol: String {
        switch id {
        case "screenshots": "rectangle.dashed"
        case "livePhotos": "livephoto"
        case "largeVideos": "video"
        case "savedFromApps": "square.and.arrow.down"
        default: "doc"
        }
    }
}
