import Observation
import StoreKit

/// The "Buy Me a Coffee" tip jar: three consumable in-app purchases.
///
/// App Store guideline 3.1.1 rules out an external tip link, so tips go
/// through StoreKit. A tip unlocks nothing; the app finishes each transaction
/// as soon as it verifies, so the same tip can be bought again.
@MainActor
@Observable
final class TipJarStore {
    enum State: Equatable {
        case loading
        case ready
        case unavailable
        case purchasing(String)
        case pending
        case thanked
        case failed
    }

    nonisolated static let productIDs = ["tip.small", "tip.medium", "tip.large"]
    static let shared = TipJarStore()

    private(set) var state: State = .loading
    private(set) var products: [Product] = []

    @ObservationIgnored private let productIDs: [String]

    init(productIDs: [String] = TipJarStore.productIDs) {
        self.productIDs = productIDs
    }

    func load() async {
        if case .purchasing = state { return }
        do {
            let loaded = try await Product.products(for: productIDs)
            products = loaded.sorted { $0.price < $1.price }
        } catch {
            AppLog.app.error("Tip products failed to load: \(error.localizedDescription, privacy: .public)")
            products = []
        }
        state = products.isEmpty ? .unavailable : .ready
    }

    func purchase(_ product: Product) async {
        if case .purchasing = state { return }
        state = .purchasing(product.id)
        do {
            await apply(try await product.purchase())
        } catch {
            AppLog.app.error("Tip purchase failed: \(error.localizedDescription, privacy: .public)")
            state = .failed
        }
    }

    func apply(_ result: Product.PurchaseResult) async {
        switch result {
        case .success(.verified(let transaction)):
            await transaction.finish()
            state = .thanked
        case .success(.unverified(_, let error)):
            AppLog.app.error("Tip transaction failed verification: \(error.localizedDescription, privacy: .public)")
            state = .failed
        case .pending:
            state = .pending
        case .userCancelled:
            state = .ready
        @unknown default:
            state = .ready
        }
    }

    /// Finishes tips that complete outside `purchase`: Ask to Buy approvals,
    /// and purchases interrupted when the app quit. Start once at launch.
    func listenForTransactions() -> Task<Void, Never> {
        Task { [weak self] in
            for await update in Transaction.updates {
                guard case .verified(let transaction) = update,
                      TipJarStore.productIDs.contains(transaction.productID) else { continue }
                await transaction.finish()
                if self?.state == .pending { self?.state = .thanked }
            }
        }
    }
}
