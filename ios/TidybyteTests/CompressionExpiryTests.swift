import XCTest
@testable import Tidybyte

@MainActor
final class CompressionExpiryTests: XCTestCase {
    func testBackgroundExpiryCancelsOnlyItsStillReadAcrossRequestRegistration() async throws {
        enum Boundary: CaseIterable { case beforeRegistration, withinStart, inFlight, afterCompletion }
        let wasActive = CompressionSession.isAppActive
        CompressionSession.isAppActive = { true }
        defer { CompressionSession.isAppActive = wasActive }
        for id: Int32 in [7, 901] {
            for boundary in Boundary.allCases {
                let session = CompressionSession.begin(title: "Still conversion", total: 1)
                let other = CompressionSession.begin(title: "Independent batch", total: 1)
                defer { other.end(); session.end() }
                let independent = other.beginResourceRead()
                defer { other.finishResourceRead(independent) }
                if boundary == .beforeRegistration { session.backgroundTimeEnded() }
                let calls = LockedValue<[Int32]>([])
                let registered = AsyncStream<Void>.makeStream()
                var starts = 0
                var lateCompletion: (@Sendable (Error?) -> Void)?
                let task = Task {
                    try await LivePhotosConverterViewModel.readStillData(in: session, start: { chunk, finish in
                        starts += 1
                        lateCompletion = finish
                        chunk(Data([8]))
                        if boundary == .withinStart { session.backgroundTimeEnded() }
                        if boundary != .inFlight { finish(nil) }
                        registered.continuation.yield(())
                        return id
                    }, cancel: { request in calls.withValue { $0.append(request) } })
                }
                if boundary == .inFlight {
                    var iterator = registered.stream.makeAsyncIterator()
                    _ = await iterator.next()
                    session.backgroundTimeEnded()
                    session.backgroundTimeEnded()
                    XCTAssertEqual(calls.withValue { $0 }, [id], "expiry must reach PhotoKit before completion")
                    lateCompletion?(nil)
                }
                switch await task.result {
                case .success(let bytes):
                    XCTAssertEqual(boundary, .afterCompletion)
                    XCTAssertEqual(bytes, Data([8]))
                    session.backgroundTimeEnded()
                case .failure(let error):
                    XCTAssertNotEqual(boundary, .afterCompletion)
                    XCTAssertTrue(error is CancellationError)
                    XCTAssertEqual(session.afterFailure(userStopped: false, error: error), .retry)
                    XCTAssertEqual(session.afterFailure(userStopped: true, error: error), .stop)
                }
                lateCompletion?(CocoaError(.fileReadUnknown))
                session.backgroundTimeEnded()
                XCTAssertEqual(starts, boundary == .beforeRegistration ? 0 : 1)
                XCTAssertEqual(calls.withValue { $0 }, boundary == .beforeRegistration ? [] : [id])
                XCTAssertFalse(independent.isCancelled)
                XCTAssertEqual(other.afterFailure(userStopped: false, error: CocoaError(.fileReadUnknown)), .fail)
            }
        }
    }

    func testResumedStillReadPreservesEarlierFailuresWithoutCountingThePause() async {
        let wasActive = CompressionSession.isAppActive
        CompressionSession.isAppActive = { true }
        defer { CompressionSession.isAppActive = wasActive }
        for priorFailures in 0...2 {
            for retryFails in [false, true] {
                let previous = (0..<priorFailures).map { "failed-\($0)" }
                let session = CompressionSession.begin(title: "Resume", total: previous.count + 1)
                defer { session.end() }
                var failed = 0, completed = 0, readAttempts = 0
                var settled: [Int] = []
                await session.processItems(previous + ["still"], isCancelled: { false }, setPhase: { phase in
                    if case .savingCopies(let done, _) = phase { settled.append(done) }
                }) { id, _ in
                    if id != "still" {
                        XCTAssertEqual(session.afterFailure(userStopped: false, error: CocoaError(.fileReadUnknown)), .fail)
                        failed += 1
                        return .done
                    }
                    readAttempts += 1
                    do {
                        _ = try await LivePhotosConverterViewModel.readStillData(in: session, start: { chunk, finish in
                            if readAttempts == 1 {
                                session.backgroundTimeEnded()
                                finish(nil) // late completion from the expired read
                            } else if retryFails {
                                finish(CocoaError(.fileReadUnknown))
                            } else {
                                chunk(Data([1])); finish(nil)
                            }
                            return Int32(10 + readAttempts)
                        }, cancel: { _ in })
                        completed += 1
                    } catch {
                        switch session.afterFailure(userStopped: false, error: error) {
                        case .retry: return .waitAndRetry
                        case .fail: failed += 1
                        default: XCTFail("Unexpected outcome after expiry")
                        }
                    }
                    return .done
                }
                XCTAssertEqual(readAttempts, 2)
                XCTAssertEqual(settled, Array(0...(previous.count + 1)))
                XCTAssertEqual(completed, retryFails ? 0 : 1)
                let expectedFailures = priorFailures + (retryFails ? 1 : 0)
                XCTAssertEqual(failed, expectedFailures)
                let expected = expectedFailures == 0 ? nil : L10n.format("Compressed %lld of %lld. %lld failed.",
                                                                         retryFails ? 0 : 1, priorFailures + 1, expectedFailures)
                XCTAssertEqual(CompressionBatchRunner.failureSummary(completed: completed, failed: failed), expected)
            }
        }
    }
}
