import Photos
import XCTest
@testable import Tidybyte

/// The fallback after a failed one-change batch delete. One asset PhotoKit
/// cannot delete fails the whole change, so the fallback bisects to save the
/// rest, but with a fixed cap on changes: each change is a system prompt, and
/// the old per-asset fallback raised one for every asset of a large batch.
@MainActor
final class PhotoDeletionRetryTests: XCTestCase {

    // MARK: - A stand-in for PhotoKit's atomic deleteAssets change

    private struct Library: Sendable {
        var present: Set<String>
        let bad: Set<String>
        var chunks: [[String]] = []
    }

    /// A change that holds an asset in `bad` fails as a whole and deletes
    /// nothing, as PhotoKit's does. Ids outside `present` are already gone.
    private final class Changes: @unchecked Sendable {
        private let state: LockedValue<Library>

        init(present: Set<String>, bad: Set<String> = []) {
            state = LockedValue(Library(present: present, bad: bad))
        }

        var chunks: [[String]] { state.withValue { $0.chunks } }
        var remaining: Set<String> { state.withValue { $0.present } }

        func change(_ ids: [String]) throws -> Set<String> {
            let deleted: Set<String>? = state.withValue { library in
                library.chunks.append(ids)
                let live = Set(ids).intersection(library.present)
                if !live.isDisjoint(with: library.bad) { return nil }
                library.present.subtract(live)
                return live
            }
            guard let deleted else { throw CocoaError(.fileWriteUnknown) }
            return deleted
        }
    }

    private func retry(
        _ present: Set<String>, absent: Set<String> = [],
        maxChanges: Int = PhotoLibraryService.maxRetryChanges,
        deleteChunk: @escaping @Sendable ([String]) async throws -> Set<String>
    ) async -> Result<PhotoDeletionOutcome, Error> {
        do {
            return .success(try await PhotoLibraryService.retryDeletions(
                present: present, alreadyAbsent: absent, maxChanges: maxChanges, deleteChunk: deleteChunk))
        } catch {
            return .failure(error)
        }
    }

    private func partial(
        _ result: Result<PhotoDeletionOutcome, Error>, file: StaticString = #filePath, line: UInt = #line
    ) -> (succeeded: Set<String>, failed: Int, absent: Set<String>)? {
        guard case .failure(let error) = result,
              case .partialDeletion(let succeeded, let failed, let absent)? = error as? PhotoServiceError else {
            XCTFail("expected a partial deletion, got \(result)", file: file, line: line)
            return nil
        }
        return (succeeded, failed, absent)
    }

    private func ids(_ count: Int) -> [String] { (0..<count).map { String(format: "id%05d", $0) } }

    // MARK: - Splitting

    func testHalvesSplitInOrderAndLoseNothing() {
        XCTAssertEqual(PhotoLibraryService.halves(of: [Int]()), [])
        XCTAssertEqual(PhotoLibraryService.halves(of: [1]), [[1]])
        XCTAssertEqual(PhotoLibraryService.halves(of: [1, 2]), [[1], [2]])
        XCTAssertEqual(PhotoLibraryService.halves(of: [1, 2, 3]), [[1], [2, 3]])
        for count in 2...40 {
            let list = Array(0..<count)
            let parts = PhotoLibraryService.halves(of: list)
            XCTAssertEqual(parts.count, 2)
            XCTAssertEqual(parts.flatMap { $0 }, list)
            XCTAssertTrue(parts.allSatisfy { !$0.isEmpty && $0.count < count })
        }
    }

    // MARK: - The change budget

    func testAHealthyBatchIsDeletedInTwoChanges() async {
        let all = ids(10)
        let changes = Changes(present: Set(all))
        let result = await retry(Set(all)) { try changes.change($0) }
        guard case .success(let outcome) = result else { return XCTFail("\(result)") }
        XCTAssertEqual(outcome.deletedIds, Set(all))
        XCTAssertEqual(outcome.alreadyAbsentIds, [])
        XCTAssertEqual(changes.chunks.count, 2)
        XCTAssertEqual(changes.remaining, [])
    }

    func testOneBadAssetCostsAtMostTheBudgetAndSavesTheRest() async {
        for position in [0, 17, 63] {
            let all = ids(64)
            let bad = all[position]
            let changes = Changes(present: Set(all), bad: [bad])
            let result = await retry(Set(all)) { try changes.change($0) }
            XCTAssertEqual(changes.chunks.count, PhotoLibraryService.maxRetryChanges, "bad at \(position)")
            guard let outcome = partial(result) else { continue }
            // 32 + 16 + 8 deleted; the last failing chunk of 8 stays unresolved.
            XCTAssertEqual(outcome.succeeded.count, 56, "bad at \(position)")
            XCTAssertEqual(outcome.failed, 8, "bad at \(position)")
            XCTAssertFalse(outcome.succeeded.contains(bad))
            XCTAssertEqual(outcome.succeeded, Set(all).subtracting(changes.remaining))
            XCTAssertTrue(changes.remaining.contains(bad))
            XCTAssertEqual(outcome.succeeded.count + outcome.failed, 64)
        }
    }

    func testAHugeBatchStaysWithinTheSameNumberOfChanges() async {
        let all = ids(5_000)
        let changes = Changes(present: Set(all), bad: [all[3_333]])
        let result = await retry(Set(all)) { try changes.change($0) }
        XCTAssertLessThanOrEqual(changes.chunks.count, PhotoLibraryService.maxRetryChanges)
        guard let outcome = partial(result) else { return }
        XCTAssertEqual(outcome.succeeded.count, 4_375)
        XCTAssertEqual(outcome.failed, 625)
        // Every chunk was tried once, in sorted halves.
        XCTAssertEqual(changes.chunks[0], Array(all[..<2_500]))
        XCTAssertEqual(changes.chunks[1], Array(all[2_500...]))
    }

    func testEveryAssetBadStopsAtTheBudgetAndReportsAllFailed() async {
        let all = ids(100)
        let changes = Changes(present: Set(all), bad: Set(all))
        let result = await retry(Set(all)) { try changes.change($0) }
        XCTAssertEqual(changes.chunks.count, PhotoLibraryService.maxRetryChanges)
        guard let outcome = partial(result) else { return }
        XCTAssertEqual(outcome.succeeded, [])
        XCTAssertEqual(outcome.failed, 100)
    }

    func testSmallBatchIsolatesTheBadAssetsExactly() async {
        // 4 assets, one bad: [a b] ok, [c d] fails, [c] ok, [d] fails.
        let changes = Changes(present: ["a", "b", "c", "d"], bad: ["d"])
        let result = await retry(["a", "b", "c", "d"]) { try changes.change($0) }
        XCTAssertEqual(changes.chunks, [["a", "b"], ["c", "d"], ["c"], ["d"]])
        guard let outcome = partial(result) else { return }
        XCTAssertEqual(outcome.succeeded, ["a", "b", "c"])
        XCTAssertEqual(outcome.failed, 1)
    }

    func testALoneAssetIsTriedOnceAndNotSplit() async {
        let bad = Changes(present: ["a"], bad: ["a"])
        let failed = await retry(["a"]) { try bad.change($0) }
        XCTAssertEqual(bad.chunks, [["a"]])
        XCTAssertEqual(partial(failed)?.failed, 1)

        let good = Changes(present: ["a"])
        let result = await retry(["a"]) { try good.change($0) }
        guard case .success(let outcome) = result else { return XCTFail("\(result)") }
        XCTAssertEqual(outcome.deletedIds, ["a"])
        XCTAssertEqual(good.chunks, [["a"]])
    }

    func testNoBudgetMakesNoChangesAndReportsEverythingFailed() async {
        let changes = Changes(present: ["a", "b"])
        let result = await retry(["a", "b"], maxChanges: 0) { try changes.change($0) }
        XCTAssertEqual(changes.chunks.count, 0)
        XCTAssertEqual(partial(result)?.failed, 2)
    }

    // MARK: - Already gone

    func testAssetsGoneByTheRetryAreReportedAbsentNotFailed() async {
        // "b" and "d" vanished since the batch was fetched: no change holds them.
        let changes = Changes(present: ["a", "c"])
        let result = await retry(["a", "b", "c", "d"], absent: ["old"]) { try changes.change($0) }
        guard case .success(let outcome) = result else { return XCTFail("\(result)") }
        XCTAssertEqual(outcome.deletedIds, ["a", "c"])
        XCTAssertEqual(outcome.alreadyAbsentIds, ["old", "b", "d"])
        XCTAssertEqual(outcome.removedIds, ["a", "b", "c", "d", "old"])
    }

    func testIdsAChunkReturnsOutsideItAreIgnored() async {
        let result = await retry(["a", "b"]) { chunk in Set(chunk).union(["stranger"]) }
        guard case .success(let outcome) = result else { return XCTFail("\(result)") }
        XCTAssertEqual(outcome.deletedIds, ["a", "b"])
    }

    // MARK: - Decline and cancel

    func testDeclineOnTheFirstChunkStopsAtOnceWithNothingDeleted() async {
        let calls = LockedValue(0)
        let result = await retry(["a", "b", "c", "d"], absent: ["old"]) { _ in
            calls.withValue { $0 += 1 }
            throw PhotoServiceError.userDeclined()
        }
        XCTAssertEqual(calls.withValue { $0 }, 1)
        guard case .failure(let error) = result,
              case .userDeclined(let absent)? = error as? PhotoServiceError else { return XCTFail("\(result)") }
        XCTAssertEqual(absent, ["old"])
    }

    func testDeclineAfterASuccessKeepsWhatWasDeletedAndMakesNoMoreChanges() async {
        let calls = LockedValue(0)
        let result = await retry(["a", "b", "c", "d"]) { chunk in
            let call = calls.withValue { value -> Int in value += 1; return value }
            if call == 1 { return Set(chunk) }
            throw NSError(domain: PHPhotosErrorDomain, code: PHPhotosError.Code.userCancelled.rawValue)
        }
        XCTAssertEqual(calls.withValue { $0 }, 2)
        guard let outcome = partial(result) else { return }
        XCTAssertEqual(outcome.succeeded, ["a", "b"])
        XCTAssertEqual(outcome.failed, 2)
    }

    func testAPhotoKitUserCancelErrorCountsAsADecline() async {
        let calls = LockedValue(0)
        let result = await retry(["a", "b", "c"]) { _ in
            calls.withValue { $0 += 1 }
            throw NSError(domain: PHPhotosErrorDomain, code: PHPhotosError.Code.userCancelled.rawValue)
        }
        XCTAssertEqual(calls.withValue { $0 }, 1)
        guard case .failure(let error) = result, case .userDeclined? = error as? PhotoServiceError else {
            return XCTFail("\(result)")
        }
    }

    func testCancellationBeforeTheFirstChangeMakesNoChange() async {
        let changes = Changes(present: ["a", "b"])
        let result = await Task {
            withUnsafeCurrentTask { $0?.cancel() }
            return await self.retry(["a", "b"]) { try changes.change($0) }
        }.value
        XCTAssertEqual(changes.chunks.count, 0)
        guard case .failure(let error) = result, error is CancellationError else { return XCTFail("\(result)") }
    }

    func testCancellationAfterAChangeReportsOnlyWhatWasDeleted() async {
        let changes = Changes(present: ["a", "b", "c", "d"])
        let result = await Task {
            await self.retry(["a", "b", "c", "d"]) { chunk in
                let done = try changes.change(chunk)
                withUnsafeCurrentTask { $0?.cancel() }
                return done
            }
        }.value
        XCTAssertEqual(changes.chunks, [["a", "b"]])
        guard let outcome = partial(result) else { return }
        XCTAssertEqual(outcome.succeeded, ["a", "b"])
        XCTAssertEqual(outcome.failed, 2)
    }

    func testCancelledRetryThroughTheSharedPipelineReportsOnlyCompletedChanges() async {
        let all = ["a", "b", "c", "d"]
        CleanupLedger.shared.detach()
        defer { CleanupLedger.shared.detach() }
        for cancelBeforeStart in [true, false] {
            let changes = Changes(present: Set(all))
            var applied: [Set<String>] = [], counts: [Int] = []
            let outcome = await CleanupDeletion.delete(
                requestedIds: Set(all).union(["already-gone"]), kind: .largeFiles, sizeById: [:],
                performDelete: { _ in
                    try await Task {
                        if cancelBeforeStart { withUnsafeCurrentTask { $0?.cancel() } }
                        return try await PhotoLibraryService.retryDeletions(
                            present: Set(all), alreadyAbsent: ["already-gone"]
                        ) { chunk in
                            let done = try changes.change(chunk)
                            withUnsafeCurrentTask { $0?.cancel() }
                            return done
                        }
                    }.value
                }, apply: { applied.append($0) }, recordDeleted: { counts.append($0) })
            if cancelBeforeStart {
                XCTAssertEqual(changes.chunks.count, 0)
                XCTAssertEqual(outcome.deleted, [])
                XCTAssertNil(outcome.errorMessage)
                XCTAssertEqual(applied, [])
                XCTAssertEqual(counts, [0])
            } else {
                XCTAssertEqual(changes.chunks, [["a", "b"]])
                XCTAssertEqual(outcome.deleted, ["a", "b"])
                XCTAssertEqual(outcome.removed, ["a", "b", "already-gone"])
                XCTAssertEqual(applied, [["a", "b", "already-gone"]])
                XCTAssertEqual(counts, [2])
                let expected = PhotoServiceError.partialDeletion(
                    succeededIds: ["a", "b"], failedCount: 2, alreadyAbsentIds: ["already-gone"])
                XCTAssertEqual(outcome.errorMessage, expected.localizedDescription)
            }
        }
    }
}
