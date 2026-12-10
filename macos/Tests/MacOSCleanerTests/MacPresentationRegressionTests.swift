import AppKit
import Observation
import SwiftUI
@testable import MacOSCleanerAppKit
@testable import MacOSCleanerCore
import XCTest

@MainActor
final class MacPresentationRegressionTests: XCTestCase {
    @Observable
    fileprivate final class ErrorInput {
        var message: String?
        var revision = 0
    }

    private struct AnnouncementProbe: View {
        let input: ErrorInput
        let post: (String) -> Void
        let rendered: (Int) -> Void

        var body: some View {
            Color.clear
                .announceErrors(input.message, post: post)
                .onChange(of: input.revision, initial: true) { _, revision in rendered(revision) }
        }
    }

    func testAnnouncementPostsTheInitialErrorAndEachLaterChangeOnce() {
        for initial in [nil, "startup"] {
            let input = ErrorInput()
            input.message = initial
            var announced: [String] = []
            var rendered = -1
            let probe = AnnouncementProbe(input: input, post: { announced.append($0) }, rendered: { rendered = $0 })
            let host = NSHostingView(rootView: probe)
            let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 80, height: 40),
                                  styleMask: .borderless, backing: .buffered, defer: false)
            window.isReleasedWhenClosed = false
            window.contentView = host
            window.orderFront(nil)
            defer { window.close() }

            var expected: [String] = []
            for (revision, message) in [initial, "next", "next", nil, "next", "last"].enumerated() {
                if let message, revision == 0 || input.message != message { expected.append(message) }
                input.message = message
                input.revision = revision
                let deadline = Date().addingTimeInterval(2)
                while rendered != revision, Date() < deadline {
                    host.layoutSubtreeIfNeeded()
                    RunLoop.main.run(until: Date().addingTimeInterval(0.01))
                }
                XCTAssertEqual(rendered, revision)
                XCTAssertEqual(announced, expected)
            }
        }
    }

    func testInspectorAndConfirmationOnlyOfferQuitForAnIdentifiedProcess() {
        let unknown = String(localized: "The start time of this process is unavailable, so it cannot be quit safely.")
        for pid: pid_t in [14, 519] {
            for seconds: TimeInterval? in [nil, 0, 0.125, 1_700_000_000] {
                let start = seconds.map(Date.init(timeIntervalSince1970:))
                let sample = ProcessSample(pid: pid, name: "Fixture", startedAt: start)
                let inspection = ProcessInspection(
                    pid: pid, parentPID: 1, children: [], commandLine: ["Fixture"], startedAt: start,
                    cpuTimeSeconds: 0, residentBytes: 0, footprintBytes: 0, diskReadBytes: 0, diskWrittenBytes: 0,
                    openFiles: [], listeningPorts: [])
                let inspector = ProcessInspectorView(inspection: inspection) { _, _ in XCTFail("Unexpected quit") }
                let expected = start == nil ? unknown : nil
                XCTAssertEqual(inspector.unavailableReason, expected)
                for force in [false, true] {
                    let sheet = QuitConfirmView(sample: sample, showsForceQuit: force,
                                                onQuit: { XCTFail("Unexpected quit") },
                                                onForceQuit: { XCTFail("Unexpected force quit") })
                    XCTAssertEqual(sheet.unavailableReason, expected)
                }
            }
        }
    }

    func testNarrowProcessTableViewportFitsAcrossTierBoundaries() {
        let widths: [ProcessTableTier: CGFloat] = [.wide: 950, .full: 800, .medium: 650, .compact: 524]
        let table = FittingProcessTable { tier in
            Rectangle().frame(width: widths[tier], height: 30)
        }
        for width: CGFloat in [240, 300, 523, 524, 649, 650, 799, 800, 949, 950] {
            let renderer = ImageRenderer(content: table)
            renderer.proposedSize = ProposedViewSize(width: width, height: 40)
            var size = CGSize.zero
            renderer.render { measured, _ in size = measured }
            XCTAssertGreaterThan(size.width, 0)
            XCTAssertLessThanOrEqual(size.width, width)
            if width < 524 { XCTAssertEqual(size.width, width, accuracy: 1) }
        }
    }
}
