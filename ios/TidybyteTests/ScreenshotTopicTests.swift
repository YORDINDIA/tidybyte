import XCTest
@testable import Tidybyte

final class ScreenshotTopicTests: XCTestCase {

    // MARK: - Code

    func testSwiftCodeIsCode() {
        let tokens = ["import UIKit", "struct Card: View {", "let title = \"Hi\"", "var count = 0",
                      "func tap() {", "return count", "}", "}"]
        XCTAssertEqual(ScreenshotTopic.classify(tokens), .code)
    }

    /// Keyword words alone are not enough. The chat has no code symbols.
    func testChatProseWithLetAndReturnIsNotCode() {
        let tokens = ["let me know, I will return the book", "let us go and return home", "let it be"]
        XCTAssertNil(ScreenshotTopic.classify(tokens))
    }

    func testPlainChatIsNil() {
        let tokens = ["hey are you free tonight?", "let's meet at the cafe", "I will bring the book tomorrow"]
        XCTAssertNil(ScreenshotTopic.classify(tokens))
    }

    /// Numbers and "total" alone are not a topic.
    func testStorageDashboardIsNil() {
        let tokens = ["Storage", "Total", "128 GB", "Used 92.4 GB", "Photos 41.2 GB", "Free 35.6 GB"]
        XCTAssertNil(ScreenshotTopic.classify(tokens))
    }

    // MARK: - Shopping

    func testShoppingPageWithCurrencyIsShopping() {
        let tokens = ["Add to Cart", "$24.99", "Free shipping", "Subtotal $24.99"]
        let topic = ScreenshotTopic.classify(tokens)
        XCTAssertEqual(topic, .shopping)
        XCTAssertEqual(topic?.isLessCertain, true)
    }

    func testTwoCurrencySymbolsAloneAreShopping() {
        XCTAssertEqual(ScreenshotTopic.classify(["$4.00", "€5.00"]), .shopping)
    }

    /// One currency symbol repeated is one hit, not two.
    func testOneCurrencySymbolRepeatedIsNotShopping() {
        XCTAssertNil(ScreenshotTopic.classify(["$4.00", "$5.00", "$6.00"]))
    }

    func testCurrencyContributesAtMostTwoHits() {
        // Four currency symbols, no shopping phrase: capped at two hits, which still matches.
        XCTAssertEqual(ScreenshotTopic.classify(["$1 £2 ¥3 ₹4"]), .shopping)
    }

    func testOrderMatchesWholeWordsOnly() {
        XCTAssertNil(ScreenshotTopic.classify(["border", "borderline", "subtotal"]))
        XCTAssertEqual(ScreenshotTopic.classify(["Order #1234", "In stock"]), .shopping)
    }

    func testTotalDoesNotCountAsSubtotal() {
        XCTAssertNil(ScreenshotTopic.classify(["total", "total", "total"]))
    }

    // MARK: - Stored row

    func testScreenshotRowKeepsTheTopicAndNoOCRTokens() throws {
        let photo = OrganizeListedPhoto(id: "s1", creationDate: Date(timeIntervalSince1970: 0), modificationDate: nil,
                                        isScreenshot: true, burstIdentifier: nil, location: nil)
        let result = OrganizeVisionResult(succeeded: true, categoryScores: [:], topLabels: [:],
                                          recognizedText: ["func", "return", "{", "}", "();"])
        let row = OrganizeAnalysis.record(photo, result)
        XCTAssertEqual(row.topic, "code")
        let object = try JSONSerialization.jsonObject(with: JSONEncoder().encode(row)) as? [String: Any]
        XCTAssertNil(object?["k"], "OCR tokens are not stored")
    }
}
