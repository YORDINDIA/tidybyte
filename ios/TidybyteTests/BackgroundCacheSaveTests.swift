import os
import SwiftUI
import UIKit
import XCTest
@testable import Tidybyte

@MainActor
final class BackgroundCacheSaveTests: XCTestCase {
    private enum Expiry: CaseIterable { case duringBegin, afterBegin, duringFlush, afterCompletion }
    private enum Event: Equatable { case begin, save, flush, drained, end }

    func testScenePhaseSavesOffMainAndEndsEachGrantedAssertionOnce() async throws {
        let phases: [ScenePhase] = [.active, .inactive, .background]
        for phase in phases {
            for expiry in Expiry.allCases {
                for granted in [false, true] {
                    let events = OSAllocatedUnfairLock(initialState: [Event]())
                    let token = granted ? UIBackgroundTaskIdentifier(rawValue: 42) : .invalid
                    var expire: (@MainActor @Sendable () -> Void)?
                    let startedFlush = XCTestExpectation(description: "cache file saved, waiting for scan writes")
                    let releaseFlush = AsyncStream<Void>.makeStream()
                    let work = RootView.saveCachedLibraryReads(on: phase, begin: { callback in
                        events.withLock { $0.append(.begin) }
                        expire = callback
                        if expiry == .duringBegin { callback() }
                        return token
                    }, end: { id in
                        XCTAssertEqual(id, token)
                        events.withLock { $0.append(.end) }
                    }, save: {
                        XCTAssertFalse(Thread.isMainThread)
                        events.withLock { $0.append(.save) }
                    }, flush: {
                        events.withLock { $0.append(.flush) }
                        startedFlush.fulfill()
                        for await _ in releaseFlush.stream { break }
                        events.withLock { $0.append(.drained) }
                    })
                    guard phase == .background else {
                        XCTAssertNil(work)
                        XCTAssertEqual(events.withLock { $0 }, [])
                        releaseFlush.continuation.finish()
                        continue
                    }
                    let pending = try XCTUnwrap(work)
                    let notifyExpiry = try XCTUnwrap(expire)
                    if expiry == .afterBegin { notifyExpiry() }
                    if expiry == .duringBegin || expiry == .afterBegin {
                        XCTAssertEqual(events.withLock { $0.filter { $0 == .end }.count }, granted ? 1 : 0)
                    }
                    let wait = await XCTWaiter.fulfillment(of: [startedFlush], timeout: 5)
                    XCTAssertEqual(wait, .completed)
                    if expiry == .duringFlush {
                        notifyExpiry()
                        XCTAssertEqual(events.withLock { $0.filter { $0 == .end }.count }, granted ? 1 : 0)
                    }
                    if expiry == .afterCompletion { XCTAssertFalse(events.withLock { $0.contains(.end) }) }
                    releaseFlush.continuation.finish()
                    await pending.value
                    // UIKit may invoke the retained expiration callback after the work closed its assertion.
                    notifyExpiry()
                    notifyExpiry()
                    let trace = events.withLock { $0 }
                    XCTAssertEqual(trace.filter { $0 != .end }, [.begin, .save, .flush, .drained])
                    XCTAssertEqual(trace.filter { $0 == .end }.count, granted ? 1 : 0)
                    if granted && expiry == .afterCompletion { XCTAssertEqual(trace.last, .end) }
                }
            }
        }
    }
}
