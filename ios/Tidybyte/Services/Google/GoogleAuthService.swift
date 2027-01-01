import AuthenticationServices
import CryptoKit
import Foundation
import Security
import UIKit

/// Sign in with Google for the optional Google Photos source.
///
/// OAuth 2.0 authorization code flow with PKCE for an installed (iOS) app.
/// No Google SDK: `ASWebAuthenticationSession` shows Google's own sign-in page,
/// and tokens live only in this device's Keychain. There is no TidyByte server.
/// Setup for the maintainer: `ios/docs/google-photos-oauth-setup.md`.
@MainActor
final class GoogleAuthService: NSObject {
    static let shared = GoogleAuthService()

    /// Read-only access to items the user picks, plus the account storage quota.
    static let scopes = [
        "https://www.googleapis.com/auth/photospicker.mediaitems.readonly",
        "https://www.googleapis.com/auth/drive.file"
    ]

    /// `GoogleClientID` in Info.plist, set from the `GOOGLE_IOS_CLIENT_ID`
    /// build setting. Empty means the Google source is not configured.
    nonisolated static var clientID: String {
        validClientID(Bundle.main.object(forInfoDictionaryKey: "GoogleClientID") as? String)
    }

    /// The trimmed ID if it is a Google iOS client ID, otherwise "".
    /// An unexpanded `$(GOOGLE_IOS_CLIENT_ID)` or a placeholder counts as unset.
    nonisolated static func validClientID(_ raw: String?) -> String {
        let value = (raw ?? "").trimmingCharacters(in: .whitespaces)
        let suffix = ".apps.googleusercontent.com"
        return value.hasSuffix(suffix) && value.count > suffix.count ? value : ""
    }

    nonisolated static var isConfigured: Bool { !clientID.isEmpty }

    /// "123-abc.apps.googleusercontent.com" → "com.googleusercontent.apps.123-abc".
    nonisolated static func redirectScheme(for clientID: String) -> String {
        let id = clientID.replacingOccurrences(of: ".apps.googleusercontent.com", with: "")
        return "com.googleusercontent.apps.\(id)"
    }

    struct Tokens: Codable, Equatable {
        var accessToken: String
        var refreshToken: String?
        var expiresAt: Date
    }

    private(set) var tokens: Tokens? = GoogleKeychain.load()
    private let now: () -> Date
    init(now: @escaping () -> Date = Date.init) {
        self.now = now
    }

    var isSignedIn: Bool { tokens?.refreshToken != nil || (tokens.map { $0.expiresAt > now() } ?? false) }

    var dataForRequest: @MainActor (URLRequest) async throws -> (Data, URLResponse) = {
        try await URLSession.shared.data(for: $0)
    }

    /// A completed sign-in or sign-out supersedes older refresh and revoke operations.
    private var grantGeneration = 0
    /// Counts successful refresh writes even when Google returns identical credentials.
    private var credentialRevision = 0
    private var session: ASWebAuthenticationSession?

    // MARK: - Sign in

    func signIn() async throws {
        guard Self.isConfigured else { throw GoogleAuthError.notConfigured }
        let clientID = Self.clientID
        let scheme = Self.redirectScheme(for: clientID)
        let redirectURI = "\(scheme):/oauth2redirect"
        let verifier = PKCE.makeVerifier()
        let state = PKCE.makeVerifier()

        var components = URLComponents(string: "https://accounts.google.com/o/oauth2/v2/auth")!
        components.queryItems = [
            URLQueryItem(name: "client_id", value: clientID),
            URLQueryItem(name: "redirect_uri", value: redirectURI),
            URLQueryItem(name: "response_type", value: "code"),
            URLQueryItem(name: "scope", value: Self.scopes.joined(separator: " ")),
            URLQueryItem(name: "code_challenge", value: PKCE.challenge(for: verifier)),
            URLQueryItem(name: "code_challenge_method", value: "S256"),
            URLQueryItem(name: "state", value: state),
            // Without offline access Google issues no refresh token, so the session
            // lapses after about an hour. Consent re-prompts so a refresh token is
            // issued even when the account approved the app before.
            URLQueryItem(name: "access_type", value: "offline"),
            URLQueryItem(name: "prompt", value: "consent")
        ]

        let callback: URL = try await withCheckedThrowingContinuation { continuation in
            // A failed start may also call the completion handler. Only the first resume counts.
            let resumer = ThrowingContinuationResumer<URL>(continuation)
            let session = ASWebAuthenticationSession(url: components.url!, callbackURLScheme: scheme) { url, error in
                if let url { resumer.resume(returning: url) } else {
                    let cancelled = (error as? ASWebAuthenticationSessionError)?.code == .canceledLogin
                    resumer.resume(throwing: cancelled ? GoogleAuthError.cancelled : GoogleAuthError.failed(error?.localizedDescription ?? ""))
                }
            }
            session.presentationContextProvider = self
            self.session = session
            if !session.start() { resumer.resume(throwing: GoogleAuthError.failed(L10n.string("Could not open the sign-in page."))) }
        }
        session = nil

        let items = URLComponents(url: callback, resolvingAgainstBaseURL: false)?.queryItems ?? []
        guard items.first(where: { $0.name == "state" })?.value == state,
              let code = items.first(where: { $0.name == "code" })?.value else {
            throw GoogleAuthError.failed(items.first(where: { $0.name == "error" })?.value ?? L10n.string("No authorization code."))
        }
        let response = try await tokenRequest([
            "code": code,
            "client_id": clientID,
            "redirect_uri": redirectURI,
            "grant_type": "authorization_code",
            "code_verifier": verifier
        ])
        try await completeSignIn(with: response)
    }

    func completeSignIn(with response: TokenResponse) async throws {
        do {
            try store(response, keepingRefreshToken: nil)
        } catch {
            // The grant is unusable without stored tokens. Try the revoke twice, and
            // say so when Google still holds the grant.
            var revoked = await revoke(response.access_token)
            if !revoked { revoked = await revoke(response.access_token) }
            throw Self.signInStorageFailure(error, revoked: revoked)
        }
    }

    /// The error a sign-in reports when the tokens could not be stored. The
    /// storage error alone when the grant was revoked; otherwise the user is told
    /// that Google still holds the access.
    static func signInStorageFailure(_ storageError: Error, revoked: Bool) -> Error {
        revoked ? storageError : GoogleAuthError.grantNotRevoked
    }

    /// A valid access token, refreshed when it is about to expire.
    func accessToken() async throws -> String {
        guard let tokens else { throw GoogleAuthError.signedOut }
        if tokens.expiresAt > now().addingTimeInterval(60) { return tokens.accessToken }
        guard let refresh = tokens.refreshToken else { throw GoogleAuthError.signedOut }
        let generation = grantGeneration
        let revision = credentialRevision
        let response: TokenResponse?
        do {
            response = try await tokenRequest([
                "refresh_token": refresh,
                "client_id": Self.clientID,
                "grant_type": "refresh_token"
            ])
        } catch GoogleAuthError.http(400), GoogleAuthError.http(401) {
            response = nil
        }
        guard generation == grantGeneration else { throw CancellationError() }
        if let current = self.tokens, revision != credentialRevision {
            // Another refresh of this same grant already supplied a token.
            return current.accessToken
        }
        guard let response else {
            clearTokens()
            throw GoogleAuthError.signedOut
        }
        try store(response, keepingRefreshToken: refresh)
        return response.access_token
    }

    /// Revokes the grant at Google, then deletes the tokens on this device.
    /// Tokens stay when revocation fails, so the user can retry. Google answers
    /// 400 for a grant it already dropped, and that still counts as signed out.
    @discardableResult
    func signOut() async -> Bool {
        guard let token = tokens?.refreshToken ?? tokens?.accessToken else {
            clearTokens()
            return true
        }
        let generation = grantGeneration
        guard await revoke(token) else { return false }
        if generation == grantGeneration { clearTokens() }
        return true
    }

    /// Asks Google to drop the grant behind `token`. True when Google accepted it,
    /// or already had dropped it (400).
    private func revoke(_ token: String) async -> Bool {
        var request = URLRequest(url: URL(string: "https://oauth2.googleapis.com/revoke")!)
        request.httpMethod = "POST"
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.httpBody = Self.formBody(["token": token])
        guard let (_, response) = try? await dataForRequest(request) else { return false }
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        return status == 200 || status == 400
    }

    // MARK: - Helpers

    /// Internal, not private, so tests can decode a fixture and call `store`.
    struct TokenResponse: Decodable {
        let access_token: String
        let expires_in: Double
        let refresh_token: String?
    }

    private func tokenRequest(_ fields: [String: String]) async throws -> TokenResponse {
        var request = URLRequest(url: URL(string: "https://oauth2.googleapis.com/token")!)
        request.httpMethod = "POST"
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.httpBody = Self.formBody(fields)
        let (data, response) = try await dataForRequest(request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard status == 200 else { throw GoogleAuthError.http(status) }
        return try JSONDecoder().decode(TokenResponse.self, from: data)
    }

    /// Keeps the tokens only once they reached the Keychain. Until then the app
    /// does not hold them, so a failed write is never reported as signed in.
    func store(_ response: TokenResponse, keepingRefreshToken previous: String?) throws {
        let tokens = Tokens(
            accessToken: response.access_token,
            refreshToken: response.refresh_token ?? previous,
            expiresAt: now().addingTimeInterval(response.expires_in)
        )
        guard GoogleKeychain.save(tokens) else { throw GoogleAuthError.keychainWriteFailed }
        if previous == nil { grantGeneration += 1 } else { credentialRevision += 1 }
        self.tokens = tokens
    }

    private func clearTokens() {
        grantGeneration += 1
        tokens = nil
        GoogleKeychain.delete()
    }

    nonisolated static func formBody(_ fields: [String: String]) -> Data {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        return fields
            .sorted { $0.key < $1.key }
            .map { "\($0.key)=\($0.value.addingPercentEncoding(withAllowedCharacters: allowed) ?? "")" }
            .joined(separator: "&")
            .data(using: .utf8) ?? Data()
    }
}

extension GoogleAuthService: ASWebAuthenticationPresentationContextProviding {
    nonisolated func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        MainActor.assumeIsolated {
            UIApplication.shared.connectedScenes
                .compactMap { ($0 as? UIWindowScene)?.keyWindow }
                .first ?? ASPresentationAnchor()
        }
    }
}

enum GoogleAuthError: LocalizedError, Equatable {
    case notConfigured
    case cancelled
    case signedOut
    case http(Int)
    case failed(String)
    /// The sign-in worked, but the Keychain would not keep it. Shown to the user.
    case keychainWriteFailed
    /// Storage failed and Google still holds the grant after two revokes.
    case grantNotRevoked

    var errorDescription: String? {
        switch self {
        case .notConfigured: L10n.string("Google Photos is not set up in this build.")
        case .cancelled: L10n.string("Sign-in cancelled.")
        case .signedOut: L10n.string("Your Google session ended. Sign in again.")
        case .http(let code): L10n.format("Google returned an error (%lld).", code)
        // An empty message would leave the error banner blank.
        case .failed(let message): message.isEmpty ? L10n.string("Sign-in failed.") : message
        case .keychainWriteFailed: L10n.string("Couldn't save your Google sign-in on this device. Try again.")
        case .grantNotRevoked: L10n.string("Couldn't save your Google sign-in on this device, and Google still holds the access. Remove TidyByte in your Google Account's third-party access settings.")
        }
    }
}

/// RFC 7636 helpers.
enum PKCE {
    static func makeVerifier() -> String {
        var bytes = [UInt8](repeating: 0, count: 32)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        return base64URL(Data(bytes))
    }

    static func challenge(for verifier: String) -> String {
        base64URL(Data(SHA256.hash(data: Data(verifier.utf8))))
    }

    static func base64URL(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}

/// The Keychain calls `GoogleKeychain` makes. Production uses `.system`.
/// Tests replace `GoogleKeychain.backend` with a fake, so a failed write can be
/// simulated: the simulator cannot be made to refuse `SecItemAdd` on demand.
struct GoogleKeychainBackend: Sendable {
    var add: @Sendable (CFDictionary) -> OSStatus
    var delete: @Sendable (CFDictionary) -> OSStatus
    var copyMatching: @Sendable (CFDictionary) -> Data?
    var update: @Sendable (CFDictionary, CFDictionary) -> OSStatus

    static let system = GoogleKeychainBackend(
        add: { SecItemAdd($0, nil) },
        delete: { SecItemDelete($0) },
        copyMatching: { query in
            var result: CFTypeRef?
            guard SecItemCopyMatching(query, &result) == errSecSuccess else { return nil }
            return result as? Data
        },
        update: { SecItemUpdate($0, $1) }
    )
}

/// One generic-password item holding the token JSON. This-device-only, so
/// tokens never sync to iCloud Keychain or move to a restored device.
@MainActor
enum GoogleKeychain {
    /// Swapped only by tests. Every caller is on the main actor.
    static var backend = GoogleKeychainBackend.system

    private static let query: [CFString: Any] = [
        kSecClass: kSecClassGenericPassword,
        kSecAttrService: "com.sakshammittal.tidybyte.google",
        kSecAttrAccount: "oauth"
    ]

    /// Returns false when the tokens were not written. A sign-in that is not stored
    /// is gone at relaunch, so callers must not report it as durable.
    @discardableResult
    static func save(_ tokens: GoogleAuthService.Tokens) -> Bool {
        guard let data = try? JSONEncoder().encode(tokens) else { return false }
        // Update in place, and add only when there is no item yet. The old token
        // stays until a write succeeds, so a failed write cannot remove the last
        // usable credential.
        var status = backend.update(query as CFDictionary, [kSecValueData: data] as CFDictionary)
        if status == errSecItemNotFound {
            var item = query
            item[kSecValueData] = data
            item[kSecAttrAccessible] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            status = backend.add(item as CFDictionary)
        }
        // Logged with the status only: no token text reaches the log.
        guard status == errSecSuccess else {
            AppLog.app.error("Failed to store Google sign-in: OSStatus \(status, privacy: .public)")
            return false
        }
        return true
    }

    static func load() -> GoogleAuthService.Tokens? {
        var lookup = query
        lookup[kSecReturnData] = true
        lookup[kSecMatchLimit] = kSecMatchLimitOne
        guard let data = backend.copyMatching(lookup as CFDictionary) else { return nil }
        return try? JSONDecoder().decode(GoogleAuthService.Tokens.self, from: data)
    }

    static func delete() {
        _ = backend.delete(query as CFDictionary)
    }
}
