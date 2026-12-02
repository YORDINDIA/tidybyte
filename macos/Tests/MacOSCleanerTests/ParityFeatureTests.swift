import XCTest
@testable import MacOSCleanerAppKit
@testable import MacOSCleanerCore

final class ParityFeatureTests: XCTestCase {
    func testCloudProviderMetadataUsesStableOAuthAccounts() {
        XCTAssertEqual(CloudProvider.allCases.map(\.id), ["dropbox", "googleDrive", "oneDrive", "box"])
        XCTAssertEqual(CloudProvider.googleDrive.tokenKeychainAccount, "cloud.googleDrive.oauth")
        XCTAssertEqual(CloudProvider.box.accountKeychainAccount, "cloud.box.account")
    }

    func testSlaneToolTitlesRespectLanguageOverrides() {
        XCTAssertEqual(
            AppDestination.systemData.title(language: .german),
            L10n.string("System Data", language: .german)
        )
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
