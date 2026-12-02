import Foundation
import Security

public enum KeychainError: Error, LocalizedError, Sendable {
    case unexpectedStatus(OSStatus)
    case invalidData

    public var errorDescription: String? {
        switch self {
        case .unexpectedStatus(let status):
            String(localized: "Keychain operation failed with status \(status).", comment: "Keychain error with OSStatus code")
        case .invalidData:
            String(localized: "Keychain returned invalid data.", comment: "Keychain data decoding error")
        }
    }
}

public actor KeychainStore {
    private let service = AppIdentity.bundleIdentifier
    private let inMemory: Bool
    private var testValues: [String: String] = [:]

    /// Test seam: when set, every read throws it, so callers can show how a Keychain
    /// failure is handled. Nil in production.
    private let injectedLoadError: KeychainError?

    public init(inMemory: Bool = false, injectedLoadError: KeychainError? = nil) {
        self.inMemory = inMemory
        self.injectedLoadError = injectedLoadError
    }

    public func saveAPIKey(_ apiKey: String, account: String = "openai-compatible") throws {
        try saveSecret(apiKey, account: account)
    }

    public func saveSecret(_ value: String, account: String) throws {
        if inMemory { testValues[account] = value; return }
        let data = Data(value.utf8)
        let updateQuery: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account
        ]
        let updateAttributes: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        ]
        // Update-in-place first: delete-then-add could lose the key entirely if
        // the add failed after the delete succeeded.
        let updateStatus = SecItemUpdate(updateQuery as CFDictionary, updateAttributes as CFDictionary)
        if updateStatus == errSecItemNotFound {
            let addQuery: [String: Any] = [
                kSecClass as String: kSecClassGenericPassword,
                kSecAttrService as String: service,
                kSecAttrAccount as String: account,
                kSecValueData as String: data,
                kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            ]
            let addStatus = SecItemAdd(addQuery as CFDictionary, nil)
            guard addStatus == errSecSuccess else {
                throw KeychainError.unexpectedStatus(addStatus)
            }
            return
        }
        guard updateStatus == errSecSuccess else {
            throw KeychainError.unexpectedStatus(updateStatus)
        }
    }

    public func loadAPIKey(account: String = "openai-compatible") throws -> String? {
        try loadSecret(account: account)
    }

    public func loadSecret(account: String) throws -> String? {
        if let injectedLoadError { throw injectedLoadError }
        if inMemory { return testValues[account] }
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecItemNotFound {
            return nil
        }
        guard status == errSecSuccess else {
            throw KeychainError.unexpectedStatus(status)
        }
        guard let data = result as? Data, let apiKey = String(data: data, encoding: .utf8) else {
            throw KeychainError.invalidData
        }
        return apiKey
    }

    public func deleteAPIKey(account: String = "openai-compatible") throws {
        try deleteSecret(account: account)
    }

    public func deleteSecret(account: String) throws {
        if inMemory { testValues.removeValue(forKey: account); return }
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account
        ]
        let status = SecItemDelete(query as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else {
            throw KeychainError.unexpectedStatus(status)
        }
    }

    /// Removes every API key this app stored, across all provider accounts.
    /// Keys are saved under the provider name the user had configured at save
    /// time (case-sensitive), so a single-account delete can never clear them
    /// all; "Clear All Data" must not leave credentials behind.
    public func deleteAllAPIKeys() throws {
        if inMemory { testValues.removeAll(); return }
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service
        ]
        let status = SecItemDelete(query as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else {
            throw KeychainError.unexpectedStatus(status)
        }
    }
}
