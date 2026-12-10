import SwiftUI
import XCTest
@testable import Tidybyte

@MainActor
final class ActivityChartSelectionTests: XCTestCase {
    func testAdjustingChartSelectsAndAnnouncesTheDayAtEveryStep() throws {
        let calendar = Calendar.current
        let initial = calendar.startOfDay(for: Date(timeIntervalSince1970: 1_735_689_600))
        let buckets = try (0..<4).map { index in
            CleanupActivitySummary.DayBucket(day: try XCTUnwrap(calendar.date(byAdding: .day, value: index, to: initial)),
                                             bytes: Int64(index) * 1_000_000, itemCount: index)
        }
        // Include a touch selection partway through a day, and selections outside the active window.
        let starts: [Date?] = [nil, initial.addingTimeInterval(-86_400)] + buckets.map { $0.day.addingTimeInterval(3600) }
        for mask in 0..<16 {
            var summary = CleanupActivitySummary()
            summary.daily = buckets.enumerated().compactMap { mask & (1 << $0.offset) == 0 ? nil : $0.element }
            summary.last30DaysFreedBytes = summary.daily.reduce(0) { $0 + $1.bytes }
            for start in starts {
                for steps in 0..<8 {
                    var selected = start
                    var index = start.flatMap { t in summary.daily.firstIndex { calendar.isDate($0.day, inSameDayAs: t) } }
                    for step in 0...3 {
                        let expected: String
                        if let index {
                            let bucket = summary.daily[index]
                            let amount = bucket.bytes > 0 ? bucket.bytes.formattedFileSize : "—"
                            expected = "\(Formatters.mediumDate(bucket.day)) · \(amount)"
                        } else if summary.daily.isEmpty {
                            expected = L10n.string("No activity")
                        } else {
                            let total = summary.last30DaysFreedBytes
                            expected = L10n.format("%@ cleaned up in the last 30 days", total > 0 ? total.formattedFileSize : "—")
                        }
                        XCTAssertEqual(ActivityView.chartAccessibilityValue(for: selected, in: summary), expected)
                        if step == 3 { break }
                        let increment = steps & (1 << step) != 0
                        selected = ActivityView.chartDay(after: increment ? .increment : .decrement, from: selected, in: summary.daily)
                        if !summary.daily.isEmpty {
                            let last = summary.daily.count - 1
                            index = increment ? min(last, (index ?? -1) + 1) : max(0, (index ?? (last + 1)) - 1)
                        }
                        XCTAssertEqual(selected, index.map { summary.daily[$0].day } ?? start)
                    }
                }
            }
        }
    }
}
