import AppKit
import Foundation
import SwiftUI
@testable import MacOSCleanerAppKit
@testable import MacOSCleanerCore
import XCTest

@MainActor
final class LocalizedSettingsScreenshotTests: XCTestCase {
    func testCaptureRealLocalizedSettingsWhenRequested() throws {
        let environment = ProcessInfo.processInfo.environment
        let path: String
        if let configured = environment["TIDYBYTE_MAC_LOCALE_SCREENSHOTS"], !configured.isEmpty {
            path = configured
        } else if environment["CI"] == "true" {
            path = URL(fileURLWithPath: FileManager.default.currentDirectoryPath)
                .appendingPathComponent(".build/tidybyte-macos-locale-screenshots")
                .path
        } else {
            throw XCTSkip("Screenshots are captured only in CI or with an artifact destination.")
        }
        let directory = URL(fileURLWithPath: path, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let model = try makeModel()
        defer { model.languageStore.reset() }
        let languages: [AppLanguage] = [.englishAustralia, .englishCanada, .englishUK, .frenchCanada]
        for language in languages {
            model.languageStore.setLanguage(language)
            try captureSettings(model: model, language: language, directory: directory)
        }
    }

    private func captureSettings(model: AppViewModel, language: AppLanguage, directory: URL) throws {
        let size = CGSize(width: 720, height: 680)
        let view = SettingsView(model: model)
            .environment(\.locale, model.languageStore.locale)
            .frame(width: size.width, height: size.height)
        let host = NSHostingView(rootView: view)
        host.frame = NSRect(origin: .zero, size: size)
        let window = NSWindow(
            contentRect: host.frame, styleMask: [.borderless], backing: .buffered, defer: false
        )
        window.isReleasedWhenClosed = false
        defer { window.close() }
        window.appearance = NSAppearance(named: .aqua)
        window.contentView = host
        window.setFrame(NSRect(origin: .zero, size: size), display: true)
        host.layoutSubtreeIfNeeded()
        host.displayIfNeeded()
        RunLoop.main.run(until: Date().addingTimeInterval(0.15))
        let result = try XCTUnwrap(host.bitmapImageRepForCachingDisplay(in: host.bounds))
        host.cacheDisplay(in: host.bounds, to: result)
        XCTAssertGreaterThanOrEqual(result.pixelsWide, Int(size.width))
        XCTAssertGreaterThanOrEqual(result.pixelsHigh, Int(size.height))
        let png = try XCTUnwrap(result.representation(using: .png, properties: [:]))
        try png.write(to: directory.appendingPathComponent("settings-\(language.rawValue).png"))
    }

    private func makeModel() throws -> AppViewModel {
        let store = try SQLiteStore.inMemory()
        let memory = MemoryEngine(store: store)
        return AppViewModel(
            store: store,
            keychain: KeychainStore(inMemory: true),
            memory: memory,
            orchestrator: ScanOrchestrator(store: store, memory: memory),
            executor: TestFixtures.makeExecutor(store: store),
            undoService: UndoManagerService(store: store, memory: memory),
            reportGenerator: ReportGenerator(store: store),
            notifications: NotificationScheduler(),
            planner: PlannerAgent(),
            defaults: makeIsolatedDefaults()
        )
    }
}
