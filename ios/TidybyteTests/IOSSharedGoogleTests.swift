import XCTest
@testable import Tidybyte

// MARK: - Keychain write failure (fake backend)

@MainActor
final class GoogleKeychainTests: XCTestCase {

    /// In-memory stand-in for the Keychain. `refuseAdds` makes `SecItemAdd` fail, and
    /// `updateStatus` makes `SecItemUpdate` fail, the way a locked or full Keychain does.
    private final class FakeKeychain: @unchecked Sendable {
        private let lock = NSLock()
        private var stored: Data?
        private let refuseAdds: Bool
        var updateStatus: OSStatus?
        private(set) var addCount = 0

        init(refuseAdds: Bool, updateStatus: OSStatus? = nil) {
            self.refuseAdds = refuseAdds
            self.updateStatus = updateStatus
        }

        var backend: GoogleKeychainBackend {
            GoogleKeychainBackend(
                add: { [self] query in
                    lock.withLock {
                        addCount += 1
                        if refuseAdds { return errSecInteractionNotAllowed }
                        stored = (query as NSDictionary)[kSecValueData] as? Data
                        return errSecSuccess
                    }
                },
                delete: { [self] _ in
                    lock.withLock {
                        stored = nil
                        return errSecSuccess
                    }
                },
                copyMatching: { [self] _ in
                    lock.withLock { stored }
                },
                update: { [self] _, attributes in
                    lock.withLock {
                        if let updateStatus { return updateStatus }
                        guard stored != nil else { return errSecItemNotFound }
                        stored = (attributes as NSDictionary)[kSecValueData] as? Data
                        return errSecSuccess
                    }
                }
            )
        }
    }

    override func tearDown() {
        GoogleKeychain.backend = .system
        super.tearDown()
    }

    private func sampleTokens() -> GoogleAuthService.Tokens {
        GoogleAuthService.Tokens(
            accessToken: "access", refreshToken: "refresh",
            expiresAt: Date(timeIntervalSince1970: 2_000_000_000)
        )
    }

    private func sampleResponse() throws -> GoogleAuthService.TokenResponse {
        try JSONDecoder().decode(
            GoogleAuthService.TokenResponse.self,
            from: Data(#"{"access_token":"access","expires_in":3600,"refresh_token":"refresh"}"#.utf8)
        )
    }

    func testSaveReportsFailureWhenTheKeychainRefusesTheWrite() {
        let fake = FakeKeychain(refuseAdds: true)
        GoogleKeychain.backend = fake.backend
        XCTAssertFalse(GoogleKeychain.save(sampleTokens()))
        XCTAssertEqual(fake.addCount, 1)
    }

    func testSaveRoundTripsThroughTheKeychain() {
        let fake = FakeKeychain(refuseAdds: false)
        GoogleKeychain.backend = fake.backend
        XCTAssertTrue(GoogleKeychain.save(sampleTokens()))
        XCTAssertEqual(GoogleKeychain.load(), sampleTokens())
    }

    /// The user must not be left looking signed in when the write failed: the
    /// error is thrown, and the app holds no tokens.
    func testStoreThrowsAndHoldsNoTokensWhenTheKeychainRefuses() throws {
        let fake = FakeKeychain(refuseAdds: true)
        GoogleKeychain.backend = fake.backend
        let auth = GoogleAuthService()
        XCTAssertNil(auth.tokens)

        XCTAssertThrowsError(try auth.store(try sampleResponse(), keepingRefreshToken: nil)) { error in
            XCTAssertEqual(error as? GoogleAuthError, .keychainWriteFailed)
        }
        XCTAssertNil(auth.tokens)
        XCTAssertFalse(auth.isSignedIn)
    }

    /// A failed in-place update must leave the previous token in place. The old
    /// code deleted it first, so a failed add lost the last usable credential.
    func testFailedUpdateKeepsThePreviousToken() {
        let outcomes: [OSStatus?] = [nil, errSecIO, errSecInteractionNotAllowed]
        for first in outcomes {
            for second in outcomes {
                let fake = FakeKeychain(refuseAdds: false)
                GoogleKeychain.backend = fake.backend
                var expected = sampleTokens()
                XCTAssertTrue(GoogleKeychain.save(expected))
                for (index, status) in [first, second].enumerated() {
                    var next = sampleTokens()
                    next.accessToken = "replacement-\(index)"
                    fake.updateStatus = status
                    XCTAssertEqual(GoogleKeychain.save(next), status == nil)
                    if status == nil { expected = next }
                    XCTAssertEqual(GoogleKeychain.load(), expected)
                    XCTAssertEqual(fake.addCount, 1)
                }
            }
        }
    }

    func testSignInRevokesOnlyAsOftenAsNeededAfterStorageFails() async throws {
        for refuses in [false, true] {
            for first in [200, 400, 503] {
                for second in [200, 400, 503] {
                    let fake = FakeKeychain(refuseAdds: refuses)
                    GoogleKeychain.backend = fake.backend
                    let auth = GoogleAuthService()
                    var statuses = [first, second]
                    auth.dataForRequest = { request in
                        let url = try XCTUnwrap(request.url)
                        XCTAssertEqual(url.path, "/revoke")
                        XCTAssertEqual(request.httpBody, Data("token=access".utf8))
                        let status = try XCTUnwrap(statuses.first)
                        statuses.removeFirst()
                        return (Data(), try XCTUnwrap(HTTPURLResponse(url: url, statusCode: status,
                                                                      httpVersion: nil, headerFields: nil)))
                    }
                    do {
                        try await auth.completeSignIn(with: sampleResponse())
                        XCTAssertFalse(refuses)
                    } catch {
                        XCTAssertTrue(refuses)
                        let expected: GoogleAuthError = first == 503 && second == 503 ? .grantNotRevoked : .keychainWriteFailed
                        XCTAssertEqual(error as? GoogleAuthError, expected)
                    }
                    XCTAssertEqual(auth.isSignedIn, !refuses)
                    XCTAssertEqual(statuses.count, refuses ? (first == 503 ? 0 : 1) : 2)
                }
            }
        }
    }

    func testDelayedOAuthResponsesRespectTheActiveGrant() async throws {
        for revoke in [false, true] {
            for status in [200, 400, 401] {
                for replacesGrant in [false, true] {
                    let fake = FakeKeychain(refuseAdds: false)
                    GoogleKeychain.backend = fake.backend
                    let auth = GoogleAuthService(), gate = GoogleRequestGate()
                    let originalGrant = UUID().uuidString
                    try auth.store(.init(access_token: UUID().uuidString, expires_in: 0, refresh_token: originalGrant),
                                   keepingRefreshToken: nil)
                    auth.dataForRequest = { request in
                        await gate.wait()
                        let url = try XCTUnwrap(request.url)
                        XCTAssertEqual(url.path, revoke ? "/revoke" : "/token")
                        let response = try XCTUnwrap(HTTPURLResponse(url: url, statusCode: status, httpVersion: nil, headerFields: nil))
                        let data = Data(#"{"access_token":"stale","expires_in":3600}"#.utf8)
                        return (data, response)
                    }
                    let oldRequest = Task {
                        defer { gate.entered.continuation.finish() }
                        if revoke {
                            _ = await auth.signOut()
                        } else {
                            _ = try? await auth.accessToken()
                        }
                    }
                    let started = await gate.started()
                    XCTAssertTrue(started)
                    // A sign-in replaces the grant; another successful refresh keeps the same grant.
                    let refreshed = GoogleAuthService.TokenResponse(
                        access_token: UUID().uuidString, expires_in: 3600, refresh_token: replacesGrant ? UUID().uuidString : nil
                    )
                    try auth.store(refreshed, keepingRefreshToken: replacesGrant ? nil : originalGrant)
                    gate.released.continuation.finish()
                    await oldRequest.value
                    let shouldClear = revoke && !replacesGrant && (status == 200 || status == 400)
                    XCTAssertEqual(auth.tokens?.accessToken, shouldClear ? nil : refreshed.access_token)
                    XCTAssertEqual(GoogleKeychain.load(), auth.tokens)
                    XCTAssertEqual(auth.isSignedIn, !shouldClear)
                }
            }
        }
    }

    func testLateSiblingRefreshRespectsIdenticalOrRestoredCredentialValues() async throws {
        enum Intervening: CaseIterable { case sameValue, changedThenRestored, writeFailed }
        for intervening in Intervening.allCases {
            for lateStatus in [200, 400, 401] {
                let fake = FakeKeychain(refuseAdds: false)
                GoogleKeychain.backend = fake.backend
                let auth = GoogleAuthService(now: { Date(timeIntervalSince1970: 1_000) })
                let gate = GoogleRequestGate()
                let original = UUID().uuidString
                try auth.store(.init(access_token: original, expires_in: 30, refresh_token: UUID().uuidString),
                               keepingRefreshToken: nil)
                let before = try XCTUnwrap(auth.tokens)
                var requests = 0
                auth.dataForRequest = { request in
                    requests += 1
                    let number = requests
                    if number == 1 { await gate.wait() }
                    let httpStatus = number == 1 ? lateStatus : 200
                    let url = try XCTUnwrap(request.url)
                    let response = try XCTUnwrap(HTTPURLResponse(url: url, statusCode: httpStatus, httpVersion: nil, headerFields: nil))
                    let access = number == 1 ? "late" : (number == 2 && intervening == .changedThenRestored ? "temporary" : original)
                    return (Data(#"{"access_token":"\#(access)","expires_in":30}"#.utf8), response)
                }
                let late = Task {
                    defer { gate.entered.continuation.finish() }
                    return try? await auth.accessToken()
                }
                let started = await gate.started()
                XCTAssertTrue(started)
                if intervening == .changedThenRestored {
                    let temporary = try await auth.accessToken()
                    XCTAssertEqual(temporary, "temporary")
                }
                if intervening == .writeFailed { fake.updateStatus = errSecIO }
                let winner = try? await auth.accessToken()
                XCTAssertEqual(winner, intervening == .writeFailed ? nil : original)
                fake.updateStatus = nil
                XCTAssertEqual(auth.tokens, before, "the late operation sees precisely the tuple it captured")
                gate.released.continuation.finish()
                let returned = await late.value
                let expected = intervening == .writeFailed ? (lateStatus == 200 ? "late" : nil) : original
                XCTAssertEqual(returned, expected)
                XCTAssertEqual(auth.tokens?.accessToken, expected)
                XCTAssertEqual(GoogleKeychain.load(), auth.tokens)
            }
        }
    }

    func testStoreKeepsTokensWhenTheKeychainAccepts() throws {
        let fake = FakeKeychain(refuseAdds: false)
        GoogleKeychain.backend = fake.backend
        let auth = GoogleAuthService()

        try auth.store(try sampleResponse(), keepingRefreshToken: nil)
        XCTAssertEqual(auth.tokens?.accessToken, "access")
        XCTAssertEqual(auth.tokens?.refreshToken, "refresh")
        XCTAssertTrue(auth.isSignedIn)
        XCTAssertEqual(GoogleKeychain.load()?.accessToken, "access")
    }
}

// MARK: - Google pagination

final class GooglePhotosPaginationTests: XCTestCase {

    func testEveryTokenPrefixSeparatesCompletionContinuationAndCycles() throws {
        let tokens = ["first", "p/2", "α=3"]
        func check(_ prefix: [String]) throws {
            var seen = Set<String>()
            for token in prefix {
                XCTAssertEqual(try GooglePhotosAPI.pageStep(returned: token, seen: &seen), token)
            }
            for returned in [nil, ""] + tokens.map(Optional.some) {
                var next = seen
                if let token = returned, prefix.contains(token) {
                    XCTAssertThrowsError(try GooglePhotosAPI.pageStep(returned: returned, seen: &next)) { error in
                        guard case GoogleAuthError.failed = error else { return XCTFail("Unexpected error: \(error)") }
                    }
                    XCTAssertEqual(next, seen)
                } else {
                    let step = try GooglePhotosAPI.pageStep(returned: returned, seen: &next)
                    if let token = returned, !token.isEmpty {
                        XCTAssertEqual(step, token)
                        XCTAssertEqual(next, seen.union([token]))
                    } else {
                        XCTAssertNil(step)
                        XCTAssertEqual(next, seen)
                    }
                }
            }
            for token in tokens where !seen.contains(token) { try check(prefix + [token]) }
        }
        try check([])
    }
}

// MARK: - Google auth error text

@MainActor
final class GoogleAuthErrorTextTests: XCTestCase {

    /// An empty failure message left the sign-in banner blank.
    func testFailedAndKeychainErrorsAlwaysHaveText() {
        XCTAssertFalse((GoogleAuthError.failed("").errorDescription ?? "").isEmpty)
        XCTAssertFalse((GoogleAuthError.keychainWriteFailed.errorDescription ?? "").isEmpty)
        XCTAssertEqual(GoogleAuthError.failed("Boom").errorDescription, "Boom")
    }

    /// Storage failed and the revoke also failed: the user is told Google still
    /// holds the access. Storage failed and the revoke worked: the storage error.
    func testStorageFailureReportsWhetherGoogleStillHoldsTheAccess() {
        let storage = GoogleAuthError.keychainWriteFailed
        XCTAssertEqual(
            GoogleAuthService.signInStorageFailure(storage, revoked: true) as? GoogleAuthError,
            .keychainWriteFailed
        )
        XCTAssertEqual(
            GoogleAuthService.signInStorageFailure(storage, revoked: false) as? GoogleAuthError,
            .grantNotRevoked
        )
        XCTAssertFalse((GoogleAuthError.grantNotRevoked.errorDescription ?? "").isEmpty)
    }
}
