import os
import XCTest
@testable import Tidybyte

/// An exact scan resumes after the library changed. A hash is kept for every
/// photo that was not modified since it was hashed, whatever else moved: photos
/// added, removed, edited or reordered cost only their own hashing, and a hash
/// is never used for a photo that was edited since.
final class DuplicateTolerantResumeTests: XCTestCase {
    // MARK: - Helpers

    private func photo(
        _ id: String,
        modified: TimeInterval = 1_000,
        primarySize: Int64 = 0,
        local: Bool = true
    ) -> AssetSummary {
        var asset = AssetSummary(
            id: id,
            mediaType: .photo,
            creationDate: Date(timeIntervalSinceReferenceDate: 500),
            modificationDate: Date(timeIntervalSinceReferenceDate: modified),
            pixelWidth: 100,
            pixelHeight: 100,
            duration: 0,
            fileSize: 1_000,
            filename: "\(id).jpg",
            isFavorite: false,
            isBurst: false,
            burstIdentifier: nil,
            isLivePhoto: false,
            isScreenshot: false,
            isLocallyAvailable: local
        )
        asset.primaryResourceSize = primarySize
        return asset
    }

    private func photos(_ ids: [String]) -> [AssetSummary] {
        ids.map { photo($0) }
    }

    /// One exact scan. `digests` is what hashing each photo returns (nil: the
    /// hash fails); `offDevice` lists the photos whose failed hash is an iCloud
    /// original. `hashed` is every photo the scan asked to hash, in order.
    private func scan(
        _ assets: [AssetSummary],
        resume: ExactDuplicateCheckpoint? = nil,
        digests: [String: String] = [:],
        offDevice: Set<String> = []
    ) async -> (result: ExactDuplicateResult, hashed: [String]) {
        let service = DuplicateDetectionService(photoService: .shared, visionService: VisionAnalysisService())
        let hashed = OSAllocatedUnfairLock(initialState: [String]())
        let result = await service.scanExact(
            assets: assets,
            resume: resume,
            resolve: { requested in Dictionary(uniqueKeysWithValues: requested.map { ($0, $0) }) },
            hash: { id in
                hashed.withLock { $0.append(id) }
                return digests[id]
            },
            isOnDevice: { id in !offDevice.contains(id) },
            progress: { _ in },
            checkpoint: { _, _ in }
        )
        return (result, hashed.withLock { $0 })
    }

    private func ids(_ groups: [DuplicateGroup]) -> [[String]] {
        groups.map { $0.assets.map(\.id) }
    }

    // MARK: - An unchanged library

    func testAnUnchangedLibraryHashesNothingAgainAndKeepsEveryHash() async throws {
        let assets = photos(["a", "b", "c"])
        let first = await scan(assets, digests: ["a": "X", "b": "X", "c": "Y"])
        XCTAssertEqual(first.hashed, ["a", "b", "c"])
        XCTAssertEqual(ids(first.result.groups), [["a", "b"]])
        let saved = try XCTUnwrap(first.result.checkpoint)
        // The photo that formed no group stays: a photo added later can match it.
        XCTAssertEqual(saved.hashGroups, ["X": ["a", "b"], "Y": ["c"]])
        XCTAssertEqual(saved.cursor, 3)

        let second = await scan(assets, resume: saved)
        XCTAssertEqual(second.hashed, [])
        XCTAssertEqual(ids(second.result.groups), [["a", "b"]])
        XCTAssertEqual(second.result.checkpoint, saved)
    }

    // MARK: - Photos added and removed

    func testPhotosAddedAndRemovedCostOnlyTheNewPhotos() async throws {
        let first = await scan(photos(["a", "b", "c"]), digests: ["a": "X", "b": "X", "c": "Y"])
        let saved = try XCTUnwrap(first.result.checkpoint)

        // a is gone; d and e are new. d matches b, and e matches c, which formed
        // no group last time and is still matched by its saved hash.
        let second = await scan(photos(["b", "c", "d", "e"]), resume: saved, digests: ["d": "X", "e": "Y"])
        XCTAssertEqual(second.hashed, ["d", "e"])
        XCTAssertEqual(ids(second.result.groups), [["b", "d"], ["c", "e"]])
        let next = try XCTUnwrap(second.result.checkpoint)
        XCTAssertEqual(next.hashGroups, ["X": ["b", "d"], "Y": ["c", "e"]])
        XCTAssertEqual(Set(next.modified?.keys.map { $0 } ?? []), ["b", "c", "d", "e"])
    }

    func testGroupsListPhotosInScanOrderWhicheverRunHashedThem() async throws {
        let first = await scan(photos(["a", "c"]), digests: ["a": "X", "c": "X"])
        let saved = try XCTUnwrap(first.result.checkpoint)
        let second = await scan(photos(["a", "b", "c"]), resume: saved, digests: ["b": "X"])
        XCTAssertEqual(second.hashed, ["b"])
        XCTAssertEqual(ids(second.result.groups), [["a", "b", "c"]])
    }

    func testAPhotoThatNoLongerSharesASizeIsNotHashedAndLeavesTheCheckpoint() async throws {
        let first = await scan(
            [photo("a", primarySize: 100), photo("b", primarySize: 100)], digests: ["a": "X", "b": "X"]
        )
        let saved = try XCTUnwrap(first.result.checkpoint)
        // b was edited and now has another size, so nothing is left to compare
        // it with: it is not hashed, and its old hash leaves the checkpoint.
        let second = await scan(
            [photo("a", primarySize: 100), photo("b", modified: 2_000, primarySize: 200)], resume: saved
        )
        XCTAssertEqual(second.hashed, [])
        XCTAssertTrue(second.result.groups.isEmpty)
        XCTAssertEqual(second.result.checkpoint?.hashGroups, [:])
    }

    // MARK: - A photo edited since it was hashed

    func testAHashIsNeverReusedForAPhotoThatWasEditedSinceItWasHashed() async throws {
        let first = await scan(photos(["a", "b"]), digests: ["a": "X", "b": "X"])
        let saved = try XCTUnwrap(first.result.checkpoint)
        XCTAssertEqual(ids(first.result.groups), [["a", "b"]])

        // Same id, new modification date: the saved hash describes the old
        // file, so b is hashed again and no longer matches a.
        let edited = [photo("a"), photo("b", modified: 2_000)]
        let second = await scan(edited, resume: saved, digests: ["b": "Z"])
        XCTAssertEqual(second.hashed, ["b"])
        XCTAssertTrue(second.result.groups.isEmpty)
        XCTAssertEqual(second.result.checkpoint?.hashGroups, ["X": ["a"], "Z": ["b"]])
        XCTAssertEqual(second.result.checkpoint?.modified?["b"], 2_000)
    }

    func testAnEditedPhotoWhoseNewHashMatchesFormsItsGroupFromTheNewHash() async throws {
        let first = await scan(photos(["a", "b", "c"]), digests: ["a": "X", "b": "X", "c": "Y"])
        let saved = try XCTUnwrap(first.result.checkpoint)
        let edited = [photo("a"), photo("b"), photo("c", modified: 3_000)]
        let second = await scan(edited, resume: saved, digests: ["c": "X"])
        XCTAssertEqual(second.hashed, ["c"])
        XCTAssertEqual(ids(second.result.groups), [["a", "b", "c"]])
    }

    func testAPhotoWithoutADateIsReusedOnlyWhileItStillHasNone() async throws {
        let undated = AssetSummary(
            id: "a", mediaType: .photo, creationDate: nil, modificationDate: nil, pixelWidth: 100, pixelHeight: 100,
            duration: 0, fileSize: 1_000, filename: nil, isFavorite: false, isBurst: false, burstIdentifier: nil,
            isLivePhoto: false, isScreenshot: false, isLocallyAvailable: true
        )
        let first = await scan([undated, photo("b")], digests: ["a": "X", "b": "X"])
        let saved = try XCTUnwrap(first.result.checkpoint)
        XCTAssertNil(saved.modified?["a"])

        let same = await scan([undated, photo("b")], resume: saved)
        XCTAssertEqual(same.hashed, [])
        XCTAssertEqual(ids(same.result.groups), [["a", "b"]])

        let dated = await scan([photo("a"), photo("b")], resume: saved, digests: ["a": "X"])
        XCTAssertEqual(dated.hashed, ["a"])
    }

    // MARK: - Checkpoints written before the dates were recorded

    func testACheckpointWithoutDatesIsDecodedButNothingOfItIsReused() async throws {
        let legacy = try JSONDecoder().decode(
            ExactDuplicateCheckpoint.self,
            from: Data(#"{"cursor":2,"hashGroups":{"X":["a","b"]},"skippedCount":5}"#.utf8)
        )
        XCTAssertNil(legacy.modified)
        XCTAssertEqual(legacy.reusableHashes(for: photos(["a", "b"])), [:])

        let run = await scan(photos(["a", "b"]), resume: legacy, digests: ["a": "X", "b": "Y"])
        XCTAssertEqual(run.hashed, ["a", "b"])
        XCTAssertTrue(run.result.groups.isEmpty)
        // The legacy skip count is not carried over either.
        XCTAssertEqual(run.result.skippedCount, 0)
    }

    func testTheCheckpointWithDatesRoundTrips() throws {
        let checkpoint = ExactDuplicateCheckpoint(
            cursor: 4, hashGroups: ["hash": ["a", "b"]], skippedCount: 2, modified: ["a": 1_000.5, "b": 2_000]
        )
        let restored = try JSONDecoder().decode(ExactDuplicateCheckpoint.self, from: JSONEncoder().encode(checkpoint))
        XCTAssertEqual(restored, checkpoint)
        XCTAssertEqual(restored.reusableHashes(for: [photo("a", modified: 1_000.5), photo("b", modified: 2_000)]),
                       ["a": "hash", "b": "hash"])
        XCTAssertEqual(restored.reusableHashes(for: [photo("a", modified: 1_001)]), [:])
    }

    // MARK: - Photos whose hash failed

    func testPhotosWhoseHashFailedAreTriedAgainAndTheSkippedCountDoesNotGrow() async throws {
        let assets = photos(["a", "b", "c"]) + [photo("cloud", local: false)]
        let first = await scan(assets, digests: ["a": "X", "b": "X"], offDevice: ["c"])
        // One skipped before hashing (not on this device), one after its hash failed.
        XCTAssertEqual(first.result.skippedCount, 2)
        let saved = try XCTUnwrap(first.result.checkpoint)

        let second = await scan(assets, resume: saved, offDevice: ["c"])
        XCTAssertEqual(second.hashed, ["c"])
        XCTAssertEqual(second.result.skippedCount, 2)
        XCTAssertEqual(ids(second.result.groups), [["a", "b"]])
    }

    // MARK: - Cancelling a resumed scan

    func testACancelledResumedScanKeepsEveryEarlierHashInItsCheckpoint() async throws {
        let first = await scan(photos(["a", "b"]), digests: ["a": "X", "b": "X"])
        let saved = try XCTUnwrap(first.result.checkpoint)

        let service = DuplicateDetectionService(photoService: .shared, visionService: VisionAnalysisService())
        let last = OSAllocatedUnfairLock(initialState: ExactDuplicateCheckpoint?.none)
        let assets = photos(["a", "b", "c", "d"])
        let partial = await Task {
            await service.scanExact(
                assets: assets,
                resume: saved,
                resolve: { requested in Dictionary(uniqueKeysWithValues: requested.map { ($0, $0) }) },
                hash: { _ in
                    // The user cancels while the first new photo is being read.
                    withUnsafeCurrentTask { $0?.cancel() }
                    return nil
                },
                isOnDevice: { _ in true },
                progress: { _ in },
                checkpoint: { state, _ in last.withLock { $0 = state } }
            )
        }.value
        let state = try XCTUnwrap(last.withLock { $0 })
        // a and b came from the checkpoint and were never reached by the loop:
        // the next run still has them.
        XCTAssertEqual(state.hashGroups, ["X": ["a", "b"]])
        XCTAssertEqual(Set(state.modified?.keys.map { $0 } ?? []), ["a", "b"])
        XCTAssertEqual(state.cursor, 2)
        XCTAssertEqual(partial.checkpoint, state)
    }
}
