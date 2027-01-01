import SwiftData
import XCTest
@testable import Tidybyte

/// The Swipe home counts read the swipe history on a background thread. The
/// result must match what the main context holds, and a legacy duplicate row
/// must not make the PhotoKit lookup bigger.
final class SwipeHistoryReaderTests: XCTestCase {
    func testDistinctKeepsTheFirstOccurrenceInOrder() {
        XCTAssertEqual(SwipeHistoryReader.distinct([]), [])
        XCTAssertEqual(SwipeHistoryReader.distinct(["a", "b", "a", "c", "b", "a"]), ["a", "b", "c"])
        XCTAssertEqual(SwipeHistoryReader.distinct(["a", "b", "c"]), ["a", "b", "c"])
        XCTAssertEqual(SwipeHistoryReader.distinct(["", "", "x"]), ["", "x"])
    }

    @MainActor
    private func makeContainer() throws -> ModelContainer {
        let schema = Schema([SwipeRecord.self, SwipeDeckEntry.self])
        return try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
    }

    @MainActor
    func testBackgroundReadSeesEverySavedRecordOnce() async throws {
        let container = try makeContainer()
        let context = container.mainContext
        for id in ["a", "b", "c"] {
            context.insert(SwipeRecord(assetLocalIdentifier: id, decision: .kept))
        }
        // Legacy duplicate rows exist in real stores.
        context.insert(SwipeRecord(assetLocalIdentifier: "a", decision: .skipped))
        try context.save()

        let loaded = await SwipeHistoryReader.load(container: container)
        XCTAssertEqual(loaded.count, 3)
        XCTAssertEqual(Set(loaded), ["a", "b", "c"])
        XCTAssertEqual(SwipeHistoryReader.identifiers(container: container).sorted(), ["a", "b", "c"])
    }

    @MainActor
    func testBackgroundReadOfAnEmptyStoreIsEmptyAndFollowsLaterSaves() async throws {
        let container = try makeContainer()
        let empty = await SwipeHistoryReader.load(container: container)
        XCTAssertEqual(empty, [])

        container.mainContext.insert(SwipeRecord(assetLocalIdentifier: "z", decision: .addedToAlbum, albumLocalIdentifier: "album"))
        try container.mainContext.save()
        let afterSave = await SwipeHistoryReader.load(container: container)
        XCTAssertEqual(afterSave, ["z"])

        try container.mainContext.delete(model: SwipeRecord.self)
        try container.mainContext.save()
        let afterReset = await SwipeHistoryReader.load(container: container)
        XCTAssertEqual(afterReset, [])
    }

    /// Reset and undo delete rows on the main context while a read can run.
    @MainActor
    func testRowsDeletedDuringBackgroundReadsNeverTrap() async throws {
        let container = try makeContainer()
        let context = container.mainContext
        for _ in 0..<3 {
            for id in 0..<300 {
                context.insert(SwipeRecord(assetLocalIdentifier: "\(id)", decision: .kept))
            }
            try context.save()
            // The read holds its rows until the delete is done, or for as long
            // as the lock keeps the delete out.
            let (reading, signal) = AsyncStream.makeStream(of: Void.self)
            let deleted = DispatchSemaphore(value: 0)
            async let read = SwipeHistoryReader.load(container: container) {
                signal.yield()
                XCTAssertEqual(deleted.wait(timeout: .now() + 0.2), .timedOut, "deleted under a running read")
            }
            for await _ in reading { break }
            try SwipeHistoryReader.whileIdle {
                try context.delete(model: SwipeRecord.self)
                try context.save()
                deleted.signal()
            }
            let count = await read.count
            XCTAssertEqual(count, 300)
        }
    }
}

/// `AssetSummary.isHEIC` must answer exactly as the Foundation search it
/// replaced did, for every input that search accepted.
final class HEICExtensionEquivalenceTests: XCTestCase {
    /// The previous implementation, kept here as the reference.
    private func reference(_ filename: String?) -> Bool {
        guard let filename else { return false }
        return [".heic", ".heif"].contains {
            filename.range(of: $0, options: [.caseInsensitive, .backwards, .anchored]) != nil
        }
    }

    func testMatchesTheFoundationSearchForATableOfNames() {
        let names: [String?] = [
            nil, "", ".", ".h", ".he", ".hei", ".heic", ".heif", ".HEIC", ".HEIF", ".HeIc", ".hEiF",
            "IMG_0001.HEIC", "IMG_0001.heic", "IMG_0001.Heic", "IMG_0001.heif", "IMG_0001.HEIF",
            "IMG_0001.jpg", "IMG_0001.JPG", "IMG_0001.png", "IMG_0001.mov", "IMG_0001.dng",
            "IMG_0001.heic.jpg", "IMG_0001.HEIC.JPG", "IMG_0001.heif.png",
            "heic", "HEIC", "heif", "HEIC.jpg", "heic.heic", "my.heic.heic", "my.heif.HEIC",
            "IMG_1.HEICS", "IMG_1.heics", "IMG_1.heicx", "IMG_1.hei", "IMG_1.heic ", " IMG_1.heic",
            "IMG_1 heic", "IMG_1_heic", "IMG_1-heic", "IMG_1,heic", "IMG1heic", "IMG1.heicc",
            "IMG_1.heic\n", "IMG_1.he\u{0069}c", "IMG_1.hei\u{0063}", "résumé.heic", "写真.HEIC",
            "写真.heif", "写真.jpg", "😀.heic", "😀.heif", "😀.jpeg", "é.heic", "e\u{0301}.heic",
            "IMG_1.heiç", "IMG_1.hei\u{00E7}", "İMG.HEIC", "ıMG.heic",
            "IMG_1.ſheic", "K.heic", "\u{212A}.heif", "a.heic.", ".heic.", "..heic", "...heif",
            String(repeating: "x", count: 5_000) + ".heic",
            String(repeating: "x", count: 5_000) + ".heic.png",
            String(repeating: "é", count: 3) + ".HEIF"
        ]
        for name in names {
            XCTAssertEqual(AssetSummary.hasHEICExtension(name ?? ""), name == nil ? false : reference(name),
                           "mismatch for \(String(describing: name))")
            XCTAssertEqual(makeTestAsset(id: "a", filename: name).isHEIC, reference(name),
                           "isHEIC mismatch for \(String(describing: name))")
        }
    }

    func testEveryAsciiCaseCombinationOfBothExtensionsMatches() {
        for ext in ["heic", "heif"] {
            let letters = Array(ext)
            for mask in 0..<(1 << letters.count) {
                let cased = String(letters.enumerated().map { index, letter in
                    mask & (1 << index) != 0 ? Character(letter.uppercased()) : letter
                })
                let name = "IMG_9.\(cased)"
                XCTAssertTrue(reference(name), name)
                XCTAssertTrue(AssetSummary.hasHEICExtension(name), name)
                XCTAssertFalse(AssetSummary.hasHEICExtension(name + "x"), name)
                XCTAssertFalse(AssetSummary.hasHEICExtension("x" + cased), name)
            }
        }
    }
}
