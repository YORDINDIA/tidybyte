import XCTest
@testable import MacOSCleanerAppKit
@testable import MacOSCleanerCore

final class ParityFeatureTests: XCTestCase {
    func testCloudProviderMetadataUsesStableOAuthAccounts() {
        XCTAssertEqual(CloudProvider.allCases.map(\.id), ["dropbox", "googleDrive", "oneDrive", "box"])
        XCTAssertEqual(CloudProvider.googleDrive.tokenKeychainAccount, "cloud.googleDrive.oauth")
        XCTAssertEqual(CloudProvider.box.accountKeychainAccount, "cloud.box.account")
    }

    func testSlaneToolTitlesRespectLanguageOverrides() throws {
        var privacyTitles = Set<String>()
        for tool in SlaneTool.allCases {
            let destination = try XCTUnwrap(AppDestination(rawValue: tool.rawValue))
            let key = destination.title(language: .english)
            XCTAssertEqual(tool.titleKey, key, tool.rawValue)
            for language in AppLanguage.concreteLanguages {
                let resolved = destination.title(language: language)
                XCTAssertEqual(resolved, L10n.string(key, language: language), "\(tool.rawValue) in \(language.rawValue)")
                if tool == .privacy { privacyTitles.insert(resolved) }
            }
        }
        // Other tools can legitimately fall back to English. Privacy has shipped translations.
        XCTAssertGreaterThan(privacyTitles.count, 1)
    }

    func testDiskHealthUsesFreeSpaceThresholds() {
        let total: Int64 = 100
        XCTAssertEqual(
            DiskGaugeData.health(for: .init(totalBytes: total, freeBytes: 80)),
            .healthy
        )
        XCTAssertEqual(
            DiskGaugeData.health(for: .init(totalBytes: total, freeBytes: 10)),
            .low
        )
        XCTAssertEqual(
            DiskGaugeData.health(for: .init(totalBytes: total, freeBytes: 2)),
            .critical
        )
        XCTAssertEqual(
            DiskGaugeData.health(for: .init(totalBytes: nil, freeBytes: nil)),
            .unavailable
        )
    }

    func testDiskHealthParsesDiskUtilitySMARTStatus() {
        let verified = "<?xml version=\"1.0\"?><plist version=\"1.0\"><dict><key>SMARTStatus</key><string>Verified</string></dict></plist>"
        let failing = "<?xml version=\"1.0\"?><plist version=\"1.0\"><dict><key>SMARTStatus</key><string>Failing</string></dict></plist>"
        let missing = "<?xml version=\"1.0\"?><plist version=\"1.0\"><dict/></plist>"

        XCTAssertEqual(DiskHealthProbe.parse(plistData: Data(verified.utf8)), .healthy)
        XCTAssertEqual(DiskHealthProbe.parse(plistData: Data(failing.utf8)), .failing)
        XCTAssertEqual(DiskHealthProbe.parse(plistData: Data(missing.utf8)), .unavailable)
    }
}
