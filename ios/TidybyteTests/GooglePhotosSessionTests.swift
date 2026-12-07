import UIKit
import XCTest
@testable import Tidybyte

/// Waiting for either entry or task completion also makes a suppressed request observable.
struct GoogleRequestGate {
    let entered = AsyncStream<Void>.makeStream()
    let released = AsyncStream<Void>.makeStream()

    func wait() async {
        entered.continuation.yield(())
        var it = released.stream.makeAsyncIterator()
        _ = await it.next()
    }

    func started() async -> Bool {
        var it = entered.stream.makeAsyncIterator()
        return await it.next() != nil
    }
}

@MainActor
final class GooglePhotosSessionTests: XCTestCase {
    private enum Reply: CaseIterable {
        case image, invalidImage, revoked, unavailable
    }

    private enum Session: CaseIterable {
        case original, signedOut, replacement
    }

    @MainActor
    private final class Account: GooglePhotosAccount {
        var token: String? = "first"
        var isSignedIn: Bool { token != nil }
        var nextAccess: (() async throws -> String)?
        var requests: [URLRequest] = []
        var image = Data(base64Encoded: "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=")!
        var accessCount = 0
        var receivedQuotaRequest: (() -> Void)?

        func signIn() async throws { token = "second" }
        func signOut() async -> Bool { token = nil; return true }

        func accessToken() async throws -> String {
            accessCount += 1
            if let nextAccess {
                self.nextAccess = nil
                return try await nextAccess()
            }
            guard let token else { throw GoogleAuthError.signedOut }
            return token
        }

        func model() -> GooglePhotosViewModel {
            GooglePhotosViewModel(api: GooglePhotosAPI(auth: self, dataForRequest: { request in
                self.requests.append(request)
                let url = try XCTUnwrap(request.url)
                let response = try XCTUnwrap(HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil))
                if url.host == "photospicker.googleapis.com" {
                    switch (request.httpMethod, url.path) {
                    case ("POST", "/v1/sessions"):
                        return (Data(#"{"id":"session","pickerUri":"https://example.invalid/pick","pollingConfig":{"pollInterval":"1s"}}"#.utf8), response)
                    case ("GET", "/v1/sessions/session"):
                        return (Data(#"{"id":"session","mediaItemsSet":true}"#.utf8), response)
                    case ("GET", "/v1/mediaItems"):
                        return (Data(#"{"mediaItems":[]}"#.utf8), response)
                    default: return (Data(), response)
                    }
                }
                if url.path == "/drive/v3/about" {
                    self.receivedQuotaRequest?()
                    let used = request.value(forHTTPHeaderField: "Authorization") == "Bearer first" ? 10 : 20
                    return (Data("{\"storageQuota\":{\"usage\":\"\(used)\"}}".utf8), response)
                }
                return (self.image, response)
            }))
        }
    }

    private func item(_ kind: CloudMediaItem.Kind) -> CloudMediaItem {
        CloudMediaItem(id: "asset", kind: kind, createTime: nil, filename: "file", mimeType: "",
                      width: 4000, height: 3000, baseUrl: "https://example.invalid/picked", fileSize: nil)
    }

    func testPreviewUsesFullSizeAndOnlyChangesItsOriginatingAccount() async {
        for kind in [CloudMediaItem.Kind.photo, .video] {
            for reply in Reply.allCases {
                for session in Session.allCases {
                    let account = Account(), gate = GoogleRequestGate()
                    let model = account.model()
                    await model.loadQuota()
                    model.toggle("done")
                    model.markSelectedDone()
                    model.toggle("selected")
                    if reply == .invalidImage { account.image = Data([0]) }
                    account.nextAccess = {
                        await gate.wait()
                        switch reply {
                        case .revoked: throw GoogleAuthError.signedOut
                        case .unavailable: throw GoogleAuthError.http(503)
                        default: return "first"
                        }
                    }
                    let preview = Task {
                        defer { gate.entered.continuation.finish() }
                        return await model.loadPreviewImage(for: item(kind))
                    }
                    let started = await gate.started()
                    guard started else {
                        XCTFail("Opening the preview did not request an image")
                        continue
                    }
                    if session != .original { await model.signOut() }
                    if session == .replacement {
                        await model.signIn()
                        model.toggle("new")
                    }
                    gate.released.continuation.finish()
                    let image = await preview.value
                    XCTAssertEqual(image != nil, reply == .image && session == .original)
                    let requests = account.requests.filter { $0.url?.host == "example.invalid" }
                    let expected = reply == .image || reply == .invalidImage
                    XCTAssertEqual(requests.compactMap { $0.url?.absoluteString }, expected ? ["https://example.invalid/picked=w1600-h1600"] : [])
                    XCTAssertEqual(requests.compactMap { $0.value(forHTTPHeaderField: "Authorization") }, expected ? ["Bearer first"] : [])
                    let retainsFirst = session == .original && reply != .revoked
                    XCTAssertEqual(model.isSignedIn, retainsFirst || session == .replacement)
                    XCTAssertEqual(model.quota?.usage, retainsFirst ? 10 : (session == .replacement ? 20 : nil))
                    XCTAssertEqual(model.doneIds, retainsFirst ? ["done"] : [])
                    XCTAssertEqual(model.selectedIds, retainsFirst ? ["selected"] : (session == .replacement ? ["new"] : []))
                    XCTAssertEqual(model.errorMessage != nil, session == .original && reply == .revoked)
                }
            }
        }
    }

    func testOldQuotaCannotSuppressOrOverwriteAnAccountReplacement() async {
        for reply in [Reply.image, .revoked, .unavailable] {
            for oldFirst in [false, true] {
                let account = Account(), old = GoogleRequestGate(), current = GoogleRequestGate()
                let model = account.model()
                account.nextAccess = {
                    await old.wait()
                    switch reply {
                    case .revoked: throw GoogleAuthError.signedOut
                    case .unavailable: throw GoogleAuthError.http(503)
                    default: return "first"
                    }
                }
                let oldLoad = Task {
                    defer { old.entered.continuation.finish() }
                    await model.loadQuota()
                }
                let oldStarted = await old.started()
                XCTAssertTrue(oldStarted)
                await model.signOut()
                account.nextAccess = { await current.wait(); return "second" }
                let newLoad = Task {
                    defer { current.entered.continuation.finish() }
                    await model.signIn()
                }
                let currentStarted = await current.started()
                XCTAssertTrue(currentStarted, "The old request must not suppress the replacement account's load")
                model.toggle("new")
                if currentStarted {
                    await model.loadQuota()
                    XCTAssertEqual(account.accessCount, 2, "A concurrent current-account reload shares the pending request")
                }
                if oldFirst {
                    old.released.continuation.finish()
                    await oldLoad.value
                    XCTAssertNil(model.quota)
                    XCTAssertTrue(model.isLoadingQuota)
                }
                current.released.continuation.finish()
                await newLoad.value
                if !oldFirst {
                    old.released.continuation.finish()
                    await oldLoad.value
                }
                XCTAssertEqual(model.quota?.usage, 20)
                XCTAssertEqual(model.selectedIds, ["new"])
                XCTAssertTrue(model.isSignedIn)
                XCTAssertFalse(model.isLoadingQuota)
                XCTAssertNil(model.errorMessage)
            }
        }
    }

    func testPreviewRevocationClearsAnOpenPickerAndFinishedScan() async {
        for finishScan in [false, true] {
            let account = Account()
            let model = account.model()
            let ready = expectation(description: finishScan ? "scan stored" : "picker opened")
            account.receivedQuotaRequest = { if finishScan { ready.fulfill() } }
            model.pickAndScan { _ in if !finishScan { ready.fulfill() } }
            let waited = await XCTWaiter.fulfillment(of: [ready], timeout: 10)
            XCTAssertEqual(waited, .completed)
            if finishScan {
                XCTAssertNotNil(model.result)
            } else {
                XCTAssertEqual(model.phase, .waitingForPick)
            }

            account.nextAccess = { throw GoogleAuthError.signedOut }
            let image = await model.loadPreviewImage(for: item(.photo))
            XCTAssertNil(image)
            XCTAssertNil(model.result)
            XCTAssertNil(model.quota)
            XCTAssertEqual(model.phase, .idle)
            XCTAssertFalse(model.isSignedIn)
        }
    }

    func testPreviewRevocationRetiresEveryOutstandingAccountRead() async {
        for quotaFirst in [false, true] {
            let account = Account(), quotaGate = GoogleRequestGate(), imageGate = GoogleRequestGate()
            let model = account.model()
            await model.loadQuota()
            account.nextAccess = { await quotaGate.wait(); return "first" }
            let quota = Task {
                defer { quotaGate.entered.continuation.finish() }
                await model.loadQuota()
            }
            let quotaStarted = await quotaGate.started()
            XCTAssertTrue(quotaStarted)
            account.nextAccess = { await imageGate.wait(); return "first" }
            let preview = Task {
                defer { imageGate.entered.continuation.finish() }
                return await model.loadPreviewImage(for: item(.photo))
            }
            let imageStarted = await imageGate.started()
            XCTAssertTrue(imageStarted)
            account.nextAccess = { throw GoogleAuthError.signedOut }
            let revoked = await model.loadPreviewImage(for: item(.video))
            XCTAssertNil(revoked)
            XCTAssertFalse(model.isSignedIn)
            XCTAssertNil(model.quota)
            if quotaFirst {
                quotaGate.released.continuation.finish()
                await quota.value
            }
            imageGate.released.continuation.finish()
            let oldImage = await preview.value
            XCTAssertNil(oldImage)
            if !quotaFirst {
                quotaGate.released.continuation.finish()
                await quota.value
            }
            XCTAssertNil(model.quota)
            XCTAssertFalse(model.isLoadingQuota)
        }
    }
}
