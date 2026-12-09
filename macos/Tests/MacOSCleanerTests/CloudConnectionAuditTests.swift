import Foundation
@testable import MacOSCleanerAppKit
@testable import MacOSCleanerCore
import XCTest

@MainActor
final class CloudConnectionAuditTests: XCTestCase {
    func testCachedAccountRequiresItsToken() async throws {
        let keychain = KeychainStore(inMemory: true)
        let service = CloudOAuthService(keychain: keychain)
        let provider = CloudProvider.dropbox
        let account = CloudAccount(provider: provider, displayName: "Fixture")
        let data = try JSONEncoder().encode(account)
        try await keychain.saveSecret(data.base64EncodedString(), account: provider.accountKeychainAccount)

        let disconnected = await service.cachedAccount(for: provider)
        XCTAssertNil(disconnected)

        let token = Data(#"{"accessToken":"fixture","tokenType":"Bearer"}"#.utf8)
        try await keychain.saveSecret(token.base64EncodedString(), account: provider.tokenKeychainAccount)

        let connected = await service.cachedAccount(for: provider)
        XCTAssertEqual(connected, account)
    }
}
