import XCTest
@testable import Tidybyte

final class TitleValidatorTests: XCTestCase {
    /// Paris, May 10–15, 2024: one place, one year.
    private var parisFacts: OrganizeFacts {
        OrganizeFacts(placeName: "Paris",
                      firstDate: LocalDay.noon(PlaceTestFixtures.day(2024, 5, 10)),
                      lastDate: LocalDay.noon(PlaceTestFixtures.day(2024, 5, 15)))
    }

    private func verdict(_ raw: String, facts: OrganizeFacts? = nil, taken: [String] = []) -> String? {
        TitleValidator.accept(raw, facts: facts ?? parisFacts, taken: taken)
    }

    func testAcceptsPlainTitlesThatKeepThePlaceAndYear() {
        for title in ["Paris in May 2024", "Paris, 10–15 May 2024", "Paris 2024 (Trip)", "Café Paris 2024"] {
            XCTAssertNotNil(verdict(title), "should accept: \(title)")
        }
    }

    func testTrimsSurroundingWhitespace() {
        XCTAssertEqual(verdict("  Paris in May 2024 \n"), "Paris in May 2024")
    }

    func testRejectsEmptyAndWhitespaceOnly() {
        XCTAssertNil(verdict(""))
        XCTAssertNil(verdict("   "))
    }

    func testRejectsControlCharactersAndNewlines() {
        XCTAssertNil(verdict("Paris\nin May 2024"))
        XCTAssertNil(verdict("Paris\tin May 2024"))
        XCTAssertNil(verdict("Paris\u{2028}in May 2024"))
    }

    func testRejectsEmoji() {
        XCTAssertNil(verdict("Paris 2024 🗼"))
        XCTAssertNil(verdict("Paris 2024 🇫🇷"))
        XCTAssertNil(verdict("Paris 2024 ©"))
        XCTAssertNil(verdict("Paris\u{200D}2024"))
        XCTAssertNil(verdict("Paris 2024\u{FE0F}"))
    }

    func testRejectsLengthOverFortyCharacters() {
        let forty = "Paris 2024 " + String(repeating: "x", count: 29)
        XCTAssertEqual(forty.count, 40)
        XCTAssertNotNil(verdict(forty))
        XCTAssertNil(verdict(forty + "x"))
    }

    func testLengthCountsCharactersNotBytes() {
        // 40 characters, 80 bytes.
        XCTAssertNotNil(verdict(String(repeating: "é", count: 40), facts: OrganizeFacts()))
        XCTAssertNil(verdict(String(repeating: "é", count: 41), facts: OrganizeFacts()))
    }

    func testRejectsDigitsOnly() {
        XCTAssertNil(verdict("2024", facts: OrganizeFacts()))
        XCTAssertNil(verdict("20 24", facts: OrganizeFacts()))
    }

    func testRejectsQuotesOrBracketsWrappingTheWholeTitle() {
        for title in ["\"Paris 2024\"", "“Paris 2024”", "'Paris 2024'", "(Paris 2024)", "[Paris 2024]",
                      "「Paris 2024」", "«Paris 2024»"] {
            XCTAssertNil(verdict(title), "should reject: \(title)")
        }
    }

    func testAcceptsQuotesOrBracketsThatDoNotWrapTheWholeTitle() {
        XCTAssertNotNil(verdict("\"Paris\" and \"Rome\" 2024"))
        XCTAssertNotNil(verdict("(Paris) and (Rome) 2024"))
        XCTAssertNotNil(verdict("'90s Paris 2024"))
    }

    func testRejectsTitlesWithoutLettersOrDigits() {
        XCTAssertNil(verdict("...", facts: OrganizeFacts()))
        XCTAssertNil(verdict("—", facts: OrganizeFacts()))
    }

    func testRequiresThePlaceName() {
        XCTAssertNil(verdict("Rome in May 2024"))
        XCTAssertNil(verdict("Parisian May 2024"), "the place must match a whole word")
    }

    func testPlaceMatchIgnoresCaseAndDiacritics() {
        let zurich = OrganizeFacts(placeName: "Zürich")
        XCTAssertNotNil(verdict("zurich trip", facts: zurich))
        XCTAssertNotNil(verdict("Zürich trip", facts: zurich))
        let saoPaulo = OrganizeFacts(placeName: "São Paulo")
        XCTAssertNotNil(verdict("Sao Paulo weekend", facts: saoPaulo))
    }

    func testRequiresTheYearWhenFactsSpanOneYear() {
        XCTAssertNil(verdict("Paris in May"))
        XCTAssertNil(verdict("Paris in May 2025"))
        XCTAssertNil(verdict("Paris in May 12024"), "the year must be a whole word")
    }

    func testYearIsNotRequiredWhenFactsSpanTwoYears() {
        let across = OrganizeFacts(placeName: "Paris",
                                   firstDate: LocalDay.noon(PlaceTestFixtures.day(2023, 12, 30)),
                                   lastDate: LocalDay.noon(PlaceTestFixtures.day(2024, 1, 2)))
        XCTAssertNotNil(verdict("Paris New Year", facts: across))
    }

    func testNoDatesMeansNoYearRule() {
        XCTAssertNotNil(verdict("Paris", facts: OrganizeFacts(placeName: "Paris")))
        XCTAssertNil(verdict("Paris 2024", facts: OrganizeFacts(placeName: "Paris")), "no dates, so a year is invented")
    }

    func testEveryYearInTheTitleIsInTheFactsSpan() {
        let across = OrganizeFacts(placeName: "Paris",
                                   firstDate: LocalDay.noon(PlaceTestFixtures.day(2023, 12, 30)),
                                   lastDate: LocalDay.noon(PlaceTestFixtures.day(2024, 1, 2)))
        XCTAssertNotNil(verdict("Paris 2023 to 2024", facts: across))
        XCTAssertNil(verdict("Paris 2019 to 2024", facts: across), "2019 is outside the span")
        XCTAssertNil(verdict("Paris 2024 2025", facts: across), "2025 is outside the span")
    }

    func testRejectsTitlesEqualToTakenTitlesAfterNormalization() {
        XCTAssertNil(verdict("paris in may 2024", taken: ["Paris in May 2024"]))
        XCTAssertNil(verdict("Paris in May 2024!", taken: ["Paris in May 2024"]))
        XCTAssertNil(verdict("Cafe Paris 2024", taken: ["Café Paris 2024"]))
    }

    func testAcceptsTitlesThatOnlyResembleTakenTitles() {
        XCTAssertNotNil(verdict("Paris in May 2024", taken: ["Paris in June 2024"]))
        XCTAssertNotNil(verdict("Paris 2024 food", taken: ["Paris 2024"]))
    }

    func testSingleYearHelperReadsOnlyDatedFacts() {
        XCTAssertEqual(TitleValidator.singleYear(parisFacts, calendar: TitleValidator.utcCalendar), 2024)
        XCTAssertNil(TitleValidator.singleYear(OrganizeFacts(), calendar: TitleValidator.utcCalendar))
    }
}
