import SwiftUI
import SwiftData

struct CompressionHistoryView: View {
    /// Without pending rows: they have no result yet, and reconcile can delete
    /// one while this screen is open.
    @Query(
        filter: #Predicate<CompressionRecord> { $0.outcome != "pending" },
        sort: \CompressionRecord.compressedAt,
        order: .reverse
    ) private var records: [CompressionRecord]

    private let displayPreset: @MainActor (String) -> String

    init(displayPreset: @escaping @MainActor (String) -> String = { CompressionHistoryView.presetLabel($0) }) {
        self.displayPreset = displayPreset
    }

    /// COMP-01: failed records carry `compressedSizeBytes == 0`; summing them
    /// would inflate the total with fake savings. Only completed rows count.
    var totalSaved: Int64 {
        Self.totals(of: records).saved
    }

    /// D15: "N compressions" means completed swaps — skipped (no savings) and
    /// failed attempts are not compressions.
    var completedCount: Int {
        Self.totals(of: records).completed
    }

    /// Both summary figures in one pass. Each pass reads every record, and the
    /// body used to make one per figure.
    static func totals(of records: [CompressionRecord]) -> (completed: Int, saved: Int64) {
        var completed = 0
        var saved: Int64 = 0
        for record in records {
            saved += record.savedBytes
            if record.succeeded { completed += 1 }
        }
        return (completed, saved)
    }

    static func icon(for mediaType: String) -> String {
        switch mediaType {
        case "photo": "photo"
        case "livePhoto": "livephoto"
        default: "video"
        }
    }

    /// Readable preset names instead of raw ids ("balanced", "still").
    ///
    /// The video and photo labels come from `CompressionPreset` / 
    /// `PhotoCompressionPreset`, which already resolve through `L10n`. The
    /// "still" id has no preset of its own — it is written by the Live Photos
    /// converter (`LivePhotosConverterViewModel`) — so its label is resolved
    /// here. That one literal was previously returned raw and reached the UI
    /// through `Text(presetLabel(...))`, which renders a `String` verbatim: the
    /// row read "Still image" in every language.
    static func presetLabel(_ id: String) -> String {
        if id == "still" { return L10n.string("Still image") }
        if let video = CompressionPreset.presets.first(where: { $0.id == id }) { return video.label }
        if let photo = PhotoCompressionPreset.presets.first(where: { $0.id == id }) { return photo.label }
        return id
    }

    /// Read here and passed to the date format below. The body re-runs on a
    /// language switch, and the `String` values in each row (such as
    /// `presetLabel`) only update that way.
    @Environment(\.formattingLocale) private var locale
    @State private var mediaFilter: HistoryFilter = .all
    /// Newest first is the query order, so it is the default.
    @State private var sortOrder: MediaSortOrder = .newest

    enum HistoryFilter: String, CaseIterable {
        case all
        case photo
        case video
        case livePhoto

        var title: LocalizedStringKey {
            switch self {
            case .all: "All"
            case .photo: "Photos"
            case .video: "Videos"
            case .livePhoto: "Live Photos"
            }
        }

        private static func category(of record: CompressionRecord) -> Self {
            switch record.mediaType {
            case "photo": .photo
            case "livePhoto": .livePhoto
            default: .video
            }
        }

        func presentation(for records: [CompressionRecord]) -> (options: [Self], selection: Self, rows: [CompressionRecord]) {
            // One pass, and it stops once every category is present.
            var present = Set<Self>()
            for record in records {
                present.insert(Self.category(of: record))
                if present.count == 3 { break }
            }
            let options = Self.allCases.filter { $0 == .all || present.contains($0) }
            // SwiftData can remove the last record for the selected category while the screen is open.
            let selection: Self = present.contains(self) ? self : .all
            let rows = selection == .all ? records : records.filter { Self.category(of: $0) == selection }
            return (options, selection, rows)
        }
    }

    static func sortedRecords(_ newestFirst: [CompressionRecord], by order: MediaSortOrder) -> [CompressionRecord] {
        switch order {
        case .oldest:
            return newestFirst.reversed()
        case .largest:
            // Each size is read once instead of twice per comparison, and the
            // index breaks ties, which keeps equal sizes in query order (a
            // stable sort). Reading a SwiftData property is not free.
            let sizes = newestFirst.map(\.originalSizeBytes)
            return newestFirst.indices
                .sorted { sizes[$0] != sizes[$1] ? sizes[$0] > sizes[$1] : $0 < $1 }
                .map { newestFirst[$0] }
        default:
            return newestFirst
        }
    }

    var body: some View {
        let rowLocale = locale
        let history = mediaFilter.presentation(for: records)
        let totals = Self.totals(of: records)
        // Named so the string extractor reads the count as an integer.
        let completedCount = totals.completed
        Group {
            if records.isEmpty {
                EmptyStateView(
                    icon: "clock.arrow.circlepath",
                    title: "No History",
                    message: "Compressed photos and videos will appear here.",
                    iconColor: .indigo
                )
            } else {
                List {
                    // Summary
                    Section {
                        CleanupSummaryCard(
                            icon: "arrow.down.circle.fill",
                            tint: Color.successText,
                            headline: Text("\(completedCount) compressions"),
                            subtitle: Text("Total saved: \(totals.saved.formattedFileSize)")
                        )
                        .listRowInsets(EdgeInsets(top: Spacing.sm, leading: Spacing.lg, bottom: Spacing.sm, trailing: Spacing.lg))
                        .listRowSeparator(.hidden)
                        .listRowBackground(Color.clear)
                    }

                    if history.options.count > 2 {
                        Section {
                            Picker("Filter", selection: Binding(get: { history.selection }, set: { mediaFilter = $0 })) {
                                ForEach(history.options, id: \.self) { filter in
                                    Text(filter.title).tag(filter)
                                }
                            }
                            .pickerStyle(.segmented)
                            .listRowInsets(EdgeInsets(top: 0, leading: Spacing.lg, bottom: Spacing.sm, trailing: Spacing.lg))
                            .listRowSeparator(.hidden)
                            .listRowBackground(Color.clear)
                        }
                    }

                    // Records
                    ForEach(Self.sortedRecords(history.rows, by: sortOrder)) { record in
                        HStack(spacing: Spacing.md) {
                            if let replacementId = record.replacementAssetLocalIdentifier {
                                AsyncThumbnailView(
                                    assetId: replacementId,
                                    photoService: .shared,
                                    targetSize: CGSize(width: 96, height: 96)
                                )
                                .frame(width: 44, height: 44)
                                .clipShape(RoundedRectangle(cornerRadius: CornerRadius.small))
                            } else {
                                Image(systemName: Self.icon(for: record.mediaType))
                                    .font(.body)
                                    .foregroundStyle(.secondary)
                                    .frame(width: 44, height: 44)
                                    .background(Color.cardSurface, in: RoundedRectangle(cornerRadius: CornerRadius.small))
                            }

                            VStack(alignment: .leading, spacing: Spacing.xs) {
                                Text(record.compressedAt, format: .dateTime.day().month(.abbreviated).year().hour().minute().locale(rowLocale))
                                    .font(.subheadline)

                                Text(displayPreset(record.exportPreset))
                                    .font(.caption)
                                    .foregroundStyle(.secondary)

                                if record.replacementAssetLocalIdentifier != nil {
                                    Text("Replacement saved to library")
                                        .font(.caption2)
                                        .foregroundStyle(.secondary)
                                }
                            }

                            Spacer()

                            VStack(alignment: .trailing, spacing: Spacing.xs) {
                                // The arrow only when a copy exists: a failed or
                                // skipped row showing "12 MB → Zero KB" read as
                                // a 100% saving.
                                if record.succeeded || record.replacementAssetLocalIdentifier != nil {
                                    HStack(spacing: Spacing.xs) {
                                        Text(record.originalSizeBytes.formattedFileSize)
                                            .foregroundStyle(.secondary)
                                        Image(systemName: "arrow.right")
                                            .font(.caption2)
                                            .foregroundStyle(.secondary)
                                            .accessibilityLabel(L10n.string("to"))
                                        Text(record.compressedSizeBytes.formattedFileSize)
                                            .foregroundStyle(.primary)
                                    }
                                    .font(.caption.monospacedDigit())
                                } else {
                                    Text(record.originalSizeBytes.formattedFileSize)
                                        .font(.caption.monospacedDigit())
                                        .foregroundStyle(.secondary)
                                }

                                // COMP-01: failed rows show a "Failed" badge with
                                // zero savings instead of a misleading green
                                // "-X" (compressedSizeBytes == 0 would compute
                                // savings equal to the whole original). Skipped
                                // records (no savings / kept original) are NOT
                                // failures — they render the neutral "No
                                // savings" label instead of a red badge.
                                if record.isFailed {
                                    Text("Failed")
                                        .font(.caption.bold())
                                        .foregroundStyle(.red)
                                } else if record.savedBytes > 0 {
                                    Text("-\(record.savedBytes.formattedFileSize)")
                                        .font(.caption.bold())
                                        .foregroundStyle(.green)
                                } else {
                                    Text("No savings")
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                            }
                        }
                    }
                }
                .listStyle(.plain)
                // No pull-to-refresh: `@Query` is live and auto-updates from
                // SwiftData, so a manual refresh gesture could only fake work.
            }
        }
        .localizedNavigationTitle("History")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if records.count > 1 {
                ToolbarItem(placement: .topBarTrailing) {
                    SortMenu(selection: $sortOrder, options: [.newest, .oldest, .largest], title: \.displayName)
                }
            }
        }
    }
}
