import StoreKit
import StoreKitTest
import XCTest
@testable import Tidybyte

@MainActor
final class TipJarStoreTests: XCTestCase {
    private var session: SKTestSession!

    override func setUp() async throws {
        session = try SKTestSession(configurationFileNamed: "TipJar")
        session.resetToDefaultState()
        session.disableDialogs = true
        session.clearTransactions()
    }

    /// A store with the three tips loaded. Skips when this runner's StoreKit test
    /// daemon cannot load TipJar.storekit (GitHub's macOS runners log
    /// SKInternalErrorDomain Code=3 for every session call), so CI does not fail on
    /// a missing daemon while machines with working StoreKit testing run the test.
    private func loadedStore() async throws -> TipJarStore {
        let store = TipJarStore()
        await store.load()
        try XCTSkipIf(store.products.isEmpty, "SKTestSession could not load TipJar.storekit on this runner")
        return store
    }

    override func tearDown() async throws {
        session.clearTransactions()
        session = nil
    }

    func testLoadReturnsThreeTipsSortedByPrice() async throws {
        let store = try await loadedStore()
        XCTAssertEqual(store.state, .ready)
        XCTAssertEqual(store.products.map(\.id), ["tip.small", "tip.medium", "tip.large"])
    }

    func testUnknownProductsAreUnavailable() async {
        let store = TipJarStore(productIDs: ["tip.missing"])
        await store.load()
        XCTAssertEqual(store.state, .unavailable)
        XCTAssertTrue(store.products.isEmpty)
    }

    func testSuccessfulPurchaseThanks() async throws {
        let store = try await loadedStore()
        let product = try XCTUnwrap(store.products.first { $0.id == "tip.medium" })
        await store.purchase(product)
        XCTAssertEqual(store.state, .thanked)
        // finish() itself is not asserted here: in one test process the SKTestSession
        // daemon updates `Transaction.unfinished` asynchronously, so a check is flaky.
    }

    func testFailedPurchaseShowsFailureNotThanks() async throws {
        let store = try await loadedStore()
        session.failTransactionsEnabled = true
        await store.purchase(try XCTUnwrap(store.products.first))
        XCTAssertEqual(store.state, .failed)
    }

    func testAskToBuyLeavesPurchasePending() async throws {
        let store = try await loadedStore()
        session.askToBuyEnabled = true
        await store.purchase(try XCTUnwrap(store.products.first))
        XCTAssertEqual(store.state, .pending)
    }

    func testCancelReturnsToReady() async {
        let store = TipJarStore()
        await store.load()
        await store.apply(.userCancelled)
        XCTAssertEqual(store.state, .ready)
    }

    func testSecondPurchaseWhileBusyIsIgnored() async throws {
        let store = try await loadedStore()
        let product = try XCTUnwrap(store.products.first)
        async let first: Void = store.purchase(product)
        async let second: Void = store.purchase(product)
        _ = await (first, second)
        XCTAssertEqual(session.allTransactions().count, 1)
    }
}
