import os
import SwiftUI
import XCTest
@testable import Tidybyte

final class MediaGridBadgeTests: XCTestCase {
    func testMonthYearIsStableWithinEachMonthAndDistinguishesAdjacentMonthsAndYears() throws {
        let locales: [(AppLanguage, Locale.Region)] = [
            (.english, "US"), (.german, "DE"), (.french, "FR"), (.japanese, "JP"), (.arabic, "EG"), (.hindi, "IN")
        ]
        let anchor = Date(timeIntervalSince1970: 1_704_196_800)
        for (language, region) in locales {
            let calendar = Formatters.locale(for: language, region: region).calendar
            func badge(_ date: Date) -> String { Formatters.monthYear(date, language: language, region: region) }
            for offset in 0..<12 {
                let date = try XCTUnwrap(calendar.date(byAdding: .month, value: offset, to: anchor))
                let interval = try XCTUnwrap(calendar.dateInterval(of: .month, for: date))
                let first = interval.start.addingTimeInterval(12 * 3600)
                let text = badge(first)
                XCTAssertFalse(text.isEmpty)
                for day in [7, 17, 26] {
                    XCTAssertEqual(text, badge(try XCTUnwrap(calendar.date(byAdding: .day, value: day, to: first))))
                }
                XCTAssertNotEqual(text, badge(interval.end.addingTimeInterval(12 * 3600)))
                XCTAssertNotEqual(text, badge(try XCTUnwrap(calendar.date(byAdding: .year, value: 1, to: first))))
            }
        }
    }

    @available(iOS 18.0, *)
    private struct LayoutProbe: TextRenderer {
        let result = OSAllocatedUnfairLock(initialState: (lines: 0, truncated: true))

        func draw(layout: Text.Layout, in context: inout GraphicsContext) {
            result.withLock { $0 = (layout.count, layout.isTruncated) }
            for line in layout { context.draw(line) }
        }
    }

    @MainActor
    func testMediaGridBadgeFitsCompleteDateAndVideoLabelsOnOneLineAtAccessibilitySizes() throws {
        guard #available(iOS 18.0, *) else { throw XCTSkip("Inspecting SwiftUI's text layout requires iOS 18.") }
        let date = Date(timeIntervalSince1970: 1_725_278_400)
        let texts = [Formatters.monthYear(date, language: .german, region: "DE"),
                     Formatters.monthYear(date, language: .french, region: "FR"), "1:23:45 · 987.6 MB"]
        for size: DynamicTypeSize in [.accessibility1, .accessibility3, .accessibility5] {
            func ideal(_ text: String) throws -> CGFloat {
                let badge = MediaGridBadge(text: text).environment(\.dynamicTypeSize, size)
                return try XCTUnwrap(ImageRenderer(content: badge).uiImage).size.width
            }
            let padding = try ideal("")
            for text in texts {
                let natural = try ideal(text)
                for fraction: CGFloat in [1, 0.55] {
                    let width = ceil(padding + (natural - padding) * fraction)
                    let probe = LayoutProbe()
                    let view = MediaGridBadge(text: text).textRenderer(probe).frame(width: width)
                        .environment(\.dynamicTypeSize, size)
                    _ = try XCTUnwrap(ImageRenderer(content: view).uiImage)
                    let sample = probe.result.withLock { $0 }
                    XCTAssertEqual(sample.lines, 1, "\(size) / \(text) / \(width)")
                    XCTAssertFalse(sample.truncated, "\(size) / \(text) / \(width)")
                }
            }
        }
    }
}
