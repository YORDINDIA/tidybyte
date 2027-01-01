import XCTest
@testable import Tidybyte

/// Crash reports keep enough to find the line that failed, survive odd input and
/// have the text form that `scripts/crash/symbolicate.mjs` parses.
final class CrashReportTests: XCTestCase {
    private static let uuid = "6490A8DD-3A0A-3168-9C49-FC1B8357CCEB"

    private func entry(_ kind: String = "crash") -> DiagnosticEntry {
        DiagnosticEntry(
            kind: kind, date: Date(timeIntervalSince1970: 0), appVersion: "1.5.2",
            osVersion: "iPhone OS 26.6 (23G71)", detail: "signal=11 type=1 code=1", roots: [], leaf: nil,
            build: "24", device: "iPhone18,1"
        )
    }

    /// A single thread as nested JSON, innermost frame first.
    private func nestedTree(depth: Int) -> Data {
        var json = ""
        for index in 0..<depth {
            json += #"{"binaryName":"Tidybyte","binaryUUID":"\#(Self.uuid)","offsetIntoBinaryTextSegment":\#(index)"#
            if index < depth - 1 { json += #","subFrames":["# }
        }
        json += "}" + String(repeating: "]}", count: max(0, depth - 1))
        return Data(#"{"callStacks":[{"threadAttributed":true,"callStackRootFrames":[\#(json)]}]}"#.utf8)
    }

    // MARK: - Call tree

    func testFramesKeepTheUUIDAndTheOffset() {
        let json = Data(#"""
        {"callStacks":[{"threadAttributed":true,"callStackRootFrames":[
          {"binaryName":"Tidybyte","binaryUUID":"6490a8dd-3a0a-3168-9c49-fc1b8357cceb",
           "offsetIntoBinaryTextSegment":9007199254740993,"subFrames":[{"offsetIntoBinaryTextSegment":4294967296}]}]}]}
        """#.utf8)
        XCTAssertEqual(CallStackTree(json: json)?.attributedThread()?.frames, [
            DiagnosticFrame(index: 0, binary: "Tidybyte", uuid: Self.uuid, offset: 9_007_199_254_740_993),
            DiagnosticFrame(index: 1, binary: "?", uuid: nil, offset: 4_294_967_296)
        ])
    }

    func testOddNumbersAndTypesDoNotTrap() throws {
        for value in ["-1", "1.5", "1e300", "99999999999999999999999", "null", #""x""#, "[]", "{}"] {
            let json = Data("""
            {"callStacks":[{"threadAttributed":true,"callStackRootFrames":[
              {"binaryName":"A","binaryUUID":"no","offsetIntoBinaryTextSegment":\(value),"sampleCount":\(value)}]}]}
            """.utf8)
            let tree = try XCTUnwrap(CallStackTree(json: json), value)
            XCTAssertEqual(
                tree.attributedThread()?.frames,
                [DiagnosticFrame(index: 0, binary: "A", uuid: nil, offset: nil)], value
            )
            XCTAssertEqual(tree.rootFrames().map(\.name), ["A"], value)
        }
        let huge = Data(#"""
        {"callStacks":[{"callStackRootFrames":[{"binaryName":"A","sampleCount":9223372036854775807},
          {"binaryName":"A","sampleCount":9223372036854775807}]}]}
        """#.utf8)
        XCTAssertEqual(CallStackTree(json: huge)?.rootFrames().count, 1)
    }

    func testALongStackKeepsItsTwoEnds() throws {
        let tree = try XCTUnwrap(CallStackTree(json: nestedTree(depth: 10)))
        let thread = try XCTUnwrap(tree.attributedThread(head: 3, tail: 2))
        XCTAssertEqual(thread.frames.map(\.index), [0, 1, 2, 8, 9])
        XCTAssertEqual(thread.omitted, 5)
        XCTAssertEqual(tree.attributedThread(head: 8, tail: 2)?.omitted, 0)
        XCTAssertEqual(tree.attributedThread(head: 8, tail: 2)?.frames.count, 10)
    }

    /// Foundation may refuse nesting this deep. Either result keeps the metadata.
    func testAVeryDeepTreeKeepsTheMetadata() {
        let json = nestedTree(depth: 2_000)
        let result = CrashDiagnosticsFormat.adding(callStackTree: json, to: entry())
        XCTAssertEqual(result.detail, "signal=11 type=1 code=1")
        XCTAssertEqual(result.build, "24")
        if let thread = result.thread {
            XCTAssertEqual(thread.frames.count + thread.omitted, 2_000)
        } else {
            XCTAssertEqual(result.unparsedTreeBytes, json.count)
        }
    }

    // MARK: - Text

    /// The same text is the fixture of `scripts/crash/symbolicate.test.mjs`.
    func testReportTextMatchesTheScriptFormat() {
        var crash = entry()
        crash.termination = "Namespace RUNNINGBOARD, Code 0xdead10cc"
        crash.exception = DiagnosticEntry.ObjCException(
            name: "NSInvalidArgumentException", className: "NSException", format: "bad %@\nreport hang x"
        )
        crash.roots = ["libsystem_kernel.dylib:1"]
        crash.thread = DiagnosticThread(frames: [
            DiagnosticFrame(index: 0, binary: "libsystem_kernel.dylib", uuid: nil, offset: 5),
            DiagnosticFrame(index: 1, binary: "Tidybyte", uuid: Self.uuid, offset: 912_168),
            DiagnosticFrame(index: 7, binary: "Tidybyte", uuid: Self.uuid, offset: nil)
        ], omitted: 5)
        XCTAssertEqual(DiagnosticReportText.text(for: [crash]), """
        tidybyte-diagnostics 2
        report crash 1970-01-01T00:00:00Z
        app 1.5.2 (24)
        os iPhone OS 26.6 (23G71)
        device iPhone18,1
        detail signal=11 type=1 code=1
        termination Namespace RUNNINGBOARD, Code 0xdead10cc
        objc-name NSInvalidArgumentException
        objc-class NSException
        objc-format bad %@ report hang x
        roots libsystem_kernel.dylib:1
        thread innermost-first
        image 0 - libsystem_kernel.dylib
        image 1 6490A8DD-3A0A-3168-9C49-FC1B8357CCEB Tidybyte
        frame 0 0 5
        frame 1 1 912168
        omitted 5
        frame 7 1 -
        end
        """)
    }

    /// The saved file can be damaged, and the feedback screen reads it.
    func testExtremeFrameIndexesDoNotTrap() throws {
        var crash = entry()
        crash.thread = DiagnosticThread(frames: [Int.max, .max, .min].map {
            DiagnosticFrame(index: $0, binary: "Tidybyte", uuid: Self.uuid, offset: 1)
        }, omitted: 1)
        let text = try XCTUnwrap(DiagnosticReportText.text(for: [crash]))
        XCTAssertTrue(text.contains("frame \(Int.max) 0 1"))
        XCTAssertTrue(text.contains("frame \(Int.min) 0 1"))
    }

    func testMailTextIsNewestFirstAndBounded() throws {
        let reports = (0..<5).map { index -> DiagnosticEntry in
            var report = entry("hang")
            report.detail = "n=\(index)"
            return report
        }
        XCTAssertNil(DiagnosticReportText.text(for: []))
        let text = try XCTUnwrap(DiagnosticReportText.text(for: reports))
        XCTAssertEqual(text.components(separatedBy: "\n").filter { $0.hasPrefix("detail") }, ["detail n=4", "detail n=3", "detail n=2"])

        // Only whole reports are dropped.
        let one = try XCTUnwrap(DiagnosticReportText.text(for: reports, limit: 1))
        XCTAssertEqual(DiagnosticReportText.text(for: reports, maxLength: one.count), one)
        XCTAssertNil(DiagnosticReportText.text(for: reports, maxLength: one.count - 1))
    }

    func testLaterHangsDoNotPushACrashOutOfTheMail() throws {
        let text = try XCTUnwrap(DiagnosticReportText.text(for: [entry("crash"), entry("hang"), entry("hang"), entry("disk")]))
        let kinds = text.components(separatedBy: "\n").filter { $0.hasPrefix("report ") }.map { $0.split(separator: " ")[1] }
        XCTAssertEqual(kinds, ["crash", "disk", "hang"])
    }

    func testTheLargestReportFitsTheMail() {
        var crash = entry()
        crash.termination = String(repeating: "t", count: 300)
        crash.thread = DiagnosticThread(frames: (0..<120).map {
            DiagnosticFrame(
                index: $0, binary: String(repeating: "b", count: 37) + String($0 + 100),
                uuid: UUID().uuidString, offset: .max
            )
        }, omitted: 0)
        XCTAssertNotNil(DiagnosticReportText.text(for: [crash]))
    }

    func testCleanTextIsOneShortLine() {
        XCTAssertEqual(DiagnosticReportText.clean(" a\r\nb\u{2028}c\td\u{1B}[0m ", limit: 80), "a b c d [0m")
        XCTAssertEqual(DiagnosticReportText.clean("abcdef", limit: 3), "abc")
    }

    // MARK: - File

    func testEntriesSavedByAnOlderVersionStillLoad() throws {
        let file = FileManager.default.temporaryDirectory
            .appending(path: "diagnostics-\(UUID().uuidString).json", directoryHint: .notDirectory)
        defer { try? FileManager.default.removeItem(at: file) }
        try Data(#"""
        [{"kind":"crash","date":"1970-01-01T00:00:00Z","appVersion":"1.5.0","osVersion":"iOS 26.6",
          "detail":"signal=11 type=1 code=0","roots":["Tidybyte:1"],"leaf":"dyld"}]
        """#.utf8).write(to: file)

        // Synchronous: the data is on disk when `append` returns.
        CrashDiagnosticsStore(fileURL: file).append([entry()])
        let loaded = CrashDiagnosticsStore.load(from: file)
        XCTAssertEqual(loaded.count, 2)
        XCTAssertEqual(loaded.first?.roots, ["Tidybyte:1"])
        XCTAssertNil(loaded.first?.thread)
        XCTAssertEqual(loaded.last, entry())
    }
}
