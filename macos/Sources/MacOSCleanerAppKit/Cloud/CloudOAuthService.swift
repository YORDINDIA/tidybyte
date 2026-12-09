import AuthenticationServices
import CryptoKit
import Foundation
import MacOSCleanerCore

enum CloudOAuthError: Error, LocalizedError, Sendable {
    case missingClientID(CloudProvider)
    case authorizationFailed
    case invalidCallback
    case provider(String)
    case invalidResponse

    var errorDescription: String? {
        switch self {
        case .missingClientID(let provider):
            String(localized: "Add a client ID for \(provider.title) before connecting.", comment: "Cloud OAuth missing client ID")
        case .authorizationFailed:
            String(localized: "The cloud provider authorization did not complete.")
        case .invalidCallback:
            String(localized: "The cloud provider returned an invalid callback.")
        case .provider(let message): message
        case .invalidResponse:
            String(localized: "The cloud provider returned an invalid response.")
        }
    }
}

@MainActor
final class CloudOAuthService: NSObject, ASWebAuthenticationPresentationContextProviding {
    private let keychain: KeychainStore
    private var session: ASWebAuthenticationSession?

    init(keychain: KeychainStore = KeychainStore()) {
        self.keychain = keychain
    }

    func connect(provider: CloudProvider, clientID: String) async throws -> CloudAccount {
        let trimmedClientID = clientID.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedClientID.isEmpty else { throw CloudOAuthError.missingClientID(provider) }
        let verifier = Self.randomString(length: 64)
        let state = UUID().uuidString
        let callback = AppIdentity.urlScheme + "://oauth/callback"
        guard let authorizationURL = Self.authorizationURL(
            provider: provider,
            clientID: trimmedClientID,
            redirectURI: callback,
            state: state,
            verifier: verifier
        ) else {
            throw CloudOAuthError.authorizationFailed
        }
        let callbackURL = try await authenticate(authorizationURL)
        guard callbackURL.host == "oauth", callbackURL.path == "/callback" else {
            throw CloudOAuthError.invalidCallback
        }
        let query = URLComponents(url: callbackURL, resolvingAgainstBaseURL: false)?.queryItems ?? []
        if let message = query.first(where: { $0.name == "error_description" })?.value {
            throw CloudOAuthError.provider(message)
        }
        guard query.first(where: { $0.name == "state" })?.value == state,
              let code = query.first(where: { $0.name == "code" })?.value else {
            throw CloudOAuthError.invalidCallback
        }
        let token = try await exchange(
            provider: provider,
            clientID: trimmedClientID,
            code: code,
            redirectURI: callback,
            verifier: verifier
        )
        let account = try await fetchAccount(provider: provider, token: token)
        try await save(token: token, account: account)
        return account
    }

    func account(for provider: CloudProvider, clientID: String) async throws -> CloudAccount? {
        guard let token = try await loadToken(for: provider) else { return nil }
        let currentToken: CloudOAuthToken
        if token.needsRefresh, let refreshToken = token.refreshToken {
            currentToken = try await refresh(
                provider: provider,
                clientID: clientID,
                refreshToken: refreshToken,
                existing: token
            )
        } else {
            currentToken = token
        }
        let account = try await fetchAccount(provider: provider, token: currentToken)
        try await save(token: currentToken, account: account)
        return account
    }

    func disconnect(_ provider: CloudProvider) async throws {
        try await keychain.deleteSecret(account: provider.tokenKeychainAccount)
        try await keychain.deleteSecret(account: provider.accountKeychainAccount)
    }

    func cachedAccount(for provider: CloudProvider) async -> CloudAccount? {
        guard (try? await loadToken(for: provider)) != nil,
              let data = try? await keychain.loadSecret(account: provider.accountKeychainAccount),
              let encoded = Data(base64Encoded: data),
              let account = try? JSONDecoder().decode(CloudAccount.self, from: encoded),
              account.provider == provider else {
            return nil
        }
        return account
    }

    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        NSApp.keyWindow ?? NSApp.mainWindow ?? NSWindow()
    }
}

private extension CloudOAuthService {
    private func authenticate(_ url: URL) async throws -> URL {
        try await withCheckedThrowingContinuation { continuation in
            let session = ASWebAuthenticationSession(url: url, callbackURLScheme: AppIdentity.urlScheme) { [weak self] callback, error in
                self?.session = nil
                if let callback {
                    continuation.resume(returning: callback)
                } else if let error {
                    continuation.resume(throwing: error)
                } else {
                    continuation.resume(throwing: CloudOAuthError.authorizationFailed)
                }
            }
            session.presentationContextProvider = self
            session.prefersEphemeralWebBrowserSession = false
            self.session = session
            guard session.start() else {
                self.session = nil
                continuation.resume(throwing: CloudOAuthError.authorizationFailed)
                return
            }
        }
    }

    private func exchange(
        provider: CloudProvider,
        clientID: String,
        code: String,
        redirectURI: String,
        verifier: String
    ) async throws -> CloudOAuthToken {
        let payload = try await postForm(
            provider.tokenEndpoint,
            values: [
                "grant_type": "authorization_code",
                "client_id": clientID,
                "code": code,
                "redirect_uri": redirectURI,
                "code_verifier": verifier
            ]
        )
        return try token(from: payload)
    }

    private func refresh(
        provider: CloudProvider,
        clientID: String,
        refreshToken: String,
        existing: CloudOAuthToken
    ) async throws -> CloudOAuthToken {
        let payload = try await postForm(
            provider.tokenEndpoint,
            values: [
                "grant_type": "refresh_token",
                "client_id": clientID,
                "refresh_token": refreshToken
            ]
        )
        let refreshed = try token(from: payload)
        return CloudOAuthToken(
            accessToken: refreshed.accessToken,
            refreshToken: refreshed.refreshToken ?? existing.refreshToken,
            tokenType: refreshed.tokenType,
            expiresAt: refreshed.expiresAt,
            scope: refreshed.scope ?? existing.scope
        )
    }

    private func fetchAccount(provider: CloudProvider, token: CloudOAuthToken) async throws -> CloudAccount {
        switch provider {
        case .dropbox:
            try await fetchDropboxAccount(token: token)
        case .googleDrive:
            try await fetchGoogleDriveAccount(token: token)
        case .oneDrive:
            try await fetchOneDriveAccount(token: token)
        case .box:
            try await fetchBoxAccount(token: token)
        }
    }

    private func fetchDropboxAccount(token: CloudOAuthToken) async throws -> CloudAccount {
        let account = try await requestJSON(
            Self.url("https://api.dropboxapi.com/2/users/get_current_account"),
            token: token,
            method: "POST"
        )
        let usage = try? await requestJSON(
            Self.url("https://api.dropboxapi.com/2/users/get_space_usage"),
            token: token,
            method: "POST"
        )
        return CloudAccount(
            provider: .dropbox,
            displayName: nestedString(account, keys: ["name", "display_name"]) ?? CloudProvider.dropbox.title,
            email: account["email"] as? String,
            usedBytes: usage.flatMap { number($0, keys: ["used"]) },
            totalBytes: usage.flatMap { number($0, keys: ["allocation", "allocated"]) }
        )
    }

    private func fetchGoogleDriveAccount(token: CloudOAuthToken) async throws -> CloudAccount {
        let account = try await requestJSON(
            Self.url("https://www.googleapis.com/drive/v3/about?fields=user,storageQuota"),
            token: token
        )
        return CloudAccount(
            provider: .googleDrive,
            displayName: nestedString(account, keys: ["user", "displayName"]) ?? CloudProvider.googleDrive.title,
            email: nestedString(account, keys: ["user", "emailAddress"]),
            usedBytes: number(account, keys: ["storageQuota", "usage"]),
            totalBytes: number(account, keys: ["storageQuota", "limit"])
        )
    }

    private func fetchOneDriveAccount(token: CloudOAuthToken) async throws -> CloudAccount {
        let account = try await requestJSON(
            Self.url("https://graph.microsoft.com/v1.0/me/drive"),
            token: token
        )
        return CloudAccount(
            provider: .oneDrive,
            displayName: nestedString(account, keys: ["owner", "user", "displayName"]) ?? CloudProvider.oneDrive.title,
            email: nestedString(account, keys: ["owner", "user", "email"]),
            usedBytes: number(account, keys: ["quota", "used"]),
            totalBytes: number(account, keys: ["quota", "total"])
        )
    }

    private func fetchBoxAccount(token: CloudOAuthToken) async throws -> CloudAccount {
        let account = try await requestJSON(
            Self.url("https://api.box.com/2.0/users/me?fields=name,login,space_used,space_amount"),
            token: token
        )
        return CloudAccount(
            provider: .box,
            displayName: account["name"] as? String ?? CloudProvider.box.title,
            email: account["login"] as? String,
            usedBytes: number(account, keys: ["space_used"]),
            totalBytes: number(account, keys: ["space_amount"])
        )
    }

    private func save(token: CloudOAuthToken, account: CloudAccount) async throws {
        let tokenData = try JSONEncoder().encode(token)
        let accountData = try JSONEncoder().encode(account)
        try await keychain.saveSecret(tokenData.base64EncodedString(), account: account.provider.tokenKeychainAccount)
        try await keychain.saveSecret(accountData.base64EncodedString(), account: account.provider.accountKeychainAccount)
    }

    private func loadToken(for provider: CloudProvider) async throws -> CloudOAuthToken? {
        guard let value = try await keychain.loadSecret(account: provider.tokenKeychainAccount),
              let data = Data(base64Encoded: value) else { return nil }
        return try JSONDecoder().decode(CloudOAuthToken.self, from: data)
    }

    private func token(from payload: [String: Any]) throws -> CloudOAuthToken {
        guard let accessToken = payload["access_token"] as? String else {
            let message = payload["error_description"] as? String
                ?? String(localized: "The provider did not issue an access token.")
            throw CloudOAuthError.provider(message)
        }
        let expiresAt = (payload["expires_in"] as? NSNumber).map { Date().addingTimeInterval($0.doubleValue) }
        return CloudOAuthToken(
            accessToken: accessToken,
            refreshToken: payload["refresh_token"] as? String,
            tokenType: payload["token_type"] as? String ?? "Bearer",
            expiresAt: expiresAt,
            scope: payload["scope"] as? String
        )
    }

    private func postForm(_ url: URL, values: [String: String]) async throws -> [String: Any] {
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = 15
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        var components = URLComponents()
        components.queryItems = values.map { URLQueryItem(name: $0.key, value: $0.value) }
        request.httpBody = components.percentEncodedQuery?.data(using: .utf8)
        return try await send(request)
    }

    private func requestJSON(_ url: URL, token: CloudOAuthToken, method: String = "GET") async throws -> [String: Any] {
        var request = URLRequest(url: url)
        request.httpMethod = method
        request.timeoutInterval = 15
        request.setValue("\(token.tokenType) \(token.accessToken)", forHTTPHeaderField: "Authorization")
        if method == "POST" {
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = Data("{}".utf8)
        }
        return try await send(request)
    }

    private func send(_ request: URLRequest) async throws -> [String: Any] {
        let (data, response) = try await URLSession.shared.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else {
            let message = (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["error_description"] as? String
                ?? String(data: data, encoding: .utf8)
                ?? String(localized: "The cloud provider request failed.")
            throw CloudOAuthError.provider(message)
        }
        guard let object = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw CloudOAuthError.invalidResponse
        }
        return object
    }

    private static func authorizationURL(
        provider: CloudProvider,
        clientID: String,
        redirectURI: String,
        state: String,
        verifier: String
    ) -> URL? {
        var components = URLComponents(url: provider.authorizationEndpoint, resolvingAgainstBaseURL: false)
        var query = [
            URLQueryItem(name: "client_id", value: clientID),
            URLQueryItem(name: "response_type", value: "code"),
            URLQueryItem(name: "redirect_uri", value: redirectURI),
            URLQueryItem(name: "state", value: state),
            URLQueryItem(name: "code_challenge", value: challenge(for: verifier)),
            URLQueryItem(name: "code_challenge_method", value: "S256")
        ]
        switch provider {
        case .dropbox, .googleDrive, .oneDrive, .box:
            query.append(URLQueryItem(name: "scope", value: provider.scopes))
        }
        if provider == .googleDrive {
            query.append(URLQueryItem(name: "access_type", value: "offline"))
            query.append(URLQueryItem(name: "prompt", value: "consent"))
        }
        components?.queryItems = query
        return components?.url
    }

    private static func url(_ string: String) -> URL {
        URL(string: string) ?? URL(fileURLWithPath: "/")
    }

    private static func randomString(length: Int) -> String {
        let bytes = (0..<length).map { _ in UInt8.random(in: 0...255) }
        return Data(bytes).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    private static func challenge(for verifier: String) -> String {
        let digest = SHA256.hash(data: Data(verifier.utf8))
        return Data(digest).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    private func nestedString(_ object: [String: Any], keys: [String]) -> String? {
        var current: Any = object
        for key in keys {
            guard let dictionary = current as? [String: Any], let value = dictionary[key] else { return nil }
            current = value
        }
        return current as? String
    }

    private func number(_ object: [String: Any], keys: [String]) -> Int64? {
        var current: Any = object
        for key in keys {
            guard let dictionary = current as? [String: Any], let value = dictionary[key] else { return nil }
            current = value
        }
        return (current as? NSNumber)?.int64Value ?? Int64(current as? String ?? "")
    }
}
