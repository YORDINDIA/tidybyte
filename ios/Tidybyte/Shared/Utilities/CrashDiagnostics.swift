import Foundation
import MetricKit

/// One crash, hang, CPU or disk-write report that iOS handed to the app through
/// MetricKit, reduced to a few facts. Nothing here leaves the device: it goes to
/// `AppLog` and to a small file (`CrashDiagnosticsStore`), and the user can send
/// it only by choosing to email feedback.
///
/// Kept: binary names, binary UUIDs, offsets, counts and codes, plus short copies
/// of the termination reason and of an Objective-C exception's name, class and
/// format string. MetricKit also supplies the composed exception message and its
/// arguments. Those can contain file names or other user text, so they are never
/// read (`CrashDiagnosticsFormat.entries(from:)`). A format string is normally a
/// constant from the framework's or the app's code, but nothing guarantees it.
///
/// Fields added after the first version are optional, so older files still decode.
struct DiagnosticEntry: Codable, Equatable, Sendable {
    struct ObjCException: Codable, Equatable, Sendable {
        var name: String
        var className: String
        var format: String
    }

    /// "crash", "hang", "cpu" or "disk".
    var kind: String
    var date: Date
    var appVersion: String
    var osVersion: String
    /// Kind-specific numbers, e.g. `signal=11 type=1 code=0`.
    var detail: String
    /// Root frames of the call tree as `binary:samples`, most samples first.
    var roots: [String]
    /// The binary that was running when the app crashed. Nil for other kinds.
    /// Entries saved before `thread` existed hold the outermost binary instead.
    var leaf: String?
    var build: String?
    var device: String?
    var termination: String?
    var exception: ObjCException?
    var thread: DiagnosticThread?
    /// Size of a call tree that could not be read.
    var unparsedTreeBytes: Int?
}

/// Pure formatting for `DiagnosticEntry`, kept apart from MetricKit so tests can
/// feed it JSON without a payload.
enum CrashDiagnosticsFormat {
    /// Entries kept on disk.
    static let entryCap = 20
    /// Root frames listed per entry.
    static let rootLimit = 4
    /// Characters kept of a version, model or exception name, and of longer text.
    private static let shortLimit = 80
    private static let longLimit = 300

    /// `entry` with the facts of its call tree. When the tree cannot be read the
    /// rest of the entry stays, with the size of the tree as a note.
    static func adding(callStackTree json: Data, to entry: DiagnosticEntry) -> DiagnosticEntry {
        var entry = entry
        guard let tree = CallStackTree(json: json) else {
            entry.unparsedTreeBytes = json.count
            return entry
        }
        entry.roots = tree.rootFrames().map { "\($0.name):\($0.count)" }
        entry.thread = tree.attributedThread()
        entry.leaf = entry.kind == "crash" ? entry.thread?.frames.first?.binary : nil
        return entry
    }

    /// One log line. No newline, so it is safe in a log.
    static func line(for entry: DiagnosticEntry) -> String {
        var parts = [
            entry.date.ISO8601Format(),
            entry.kind,
            "v\(entry.appVersion)",
            entry.osVersion,
            entry.detail,
            "roots=" + (entry.roots.isEmpty ? "-" : entry.roots.joined(separator: ","))
        ]
        if let leaf = entry.leaf { parts.append("leaf=\(leaf)") }
        return parts.joined(separator: " ")
            .replacingOccurrences(of: "\n", with: " ")
            .replacingOccurrences(of: "\r", with: " ")
    }

    /// The newest `limit` entries; the oldest come first in the list.
    static func capped(_ entries: [DiagnosticEntry], limit: Int = entryCap) -> [DiagnosticEntry] {
        Array(entries.suffix(max(0, limit)))
    }

    // MARK: - MetricKit

    static func entries(from payload: MXDiagnosticPayload) -> [DiagnosticEntry] {
        let date = payload.timeStampEnd
        var result: [DiagnosticEntry] = []
        for diagnostic in payload.crashDiagnostics ?? [] {
            let detail = "signal=\(number(diagnostic.signal)) type=\(number(diagnostic.exceptionType)) code=\(number(diagnostic.exceptionCode))"
            var crash = entry("crash", date, diagnostic, diagnostic.callStackTree, detail)
            crash.termination = diagnostic.terminationReason.map { DiagnosticReportText.clean($0, limit: longLimit) }
            // Never `composedMessage` or `arguments`: they can hold user text.
            crash.exception = diagnostic.exceptionReason.map {
                DiagnosticEntry.ObjCException(
                    name: DiagnosticReportText.clean($0.exceptionName, limit: shortLimit),
                    className: DiagnosticReportText.clean($0.className, limit: shortLimit),
                    format: DiagnosticReportText.clean($0.formatString, limit: longLimit)
                )
            }
            result.append(crash)
        }
        for diagnostic in payload.hangDiagnostics ?? [] {
            let seconds = diagnostic.hangDuration.converted(to: .seconds).value
            result.append(entry("hang", date, diagnostic, diagnostic.callStackTree, "duration=\(String(format: "%.1f", seconds))s"))
        }
        for diagnostic in payload.cpuExceptionDiagnostics ?? [] {
            let cpu = diagnostic.totalCPUTime.converted(to: .seconds).value
            let sampled = diagnostic.totalSampledTime.converted(to: .seconds).value
            result.append(entry("cpu", date, diagnostic, diagnostic.callStackTree, "cpu=\(String(format: "%.0f", cpu))s sampled=\(String(format: "%.0f", sampled))s"))
        }
        for diagnostic in payload.diskWriteExceptionDiagnostics ?? [] {
            let megabytes = diagnostic.totalWritesCaused.converted(to: .megabytes).value
            result.append(entry("disk", date, diagnostic, diagnostic.callStackTree, "writes=\(String(format: "%.0f", megabytes))MB"))
        }
        return result
    }

    private static func entry(_ kind: String, _ date: Date, _ diagnostic: MXDiagnostic, _ callStackTree: MXCallStackTree, _ detail: String) -> DiagnosticEntry {
        let metaData = diagnostic.metaData
        let entry = DiagnosticEntry(
            kind: kind,
            date: date,
            appVersion: DiagnosticReportText.clean(diagnostic.applicationVersion, limit: shortLimit),
            osVersion: DiagnosticReportText.clean(metaData.osVersion, limit: shortLimit),
            detail: detail,
            roots: [],
            leaf: nil,
            build: DiagnosticReportText.clean(metaData.applicationBuildVersion, limit: shortLimit),
            device: DiagnosticReportText.clean(metaData.deviceType, limit: shortLimit)
        )
        return adding(callStackTree: callStackTree.jsonRepresentation(), to: entry)
    }

    private static func number(_ value: NSNumber?) -> String {
        value.map { String($0.int64Value) } ?? "?"
    }
}

/// The last `entryCap` entries, in `Application Support/Diagnostics`.
///
/// A lock and not an actor: the write must finish before `didReceive` returns.
/// iOS does not deliver a payload twice, and an app that crashes at launch may
/// never reach a task that was queued for later. The lock also stops two payloads
/// delivered together from overwriting each other.
final class CrashDiagnosticsStore: Sendable {
    static let shared = CrashDiagnosticsStore()

    private let fileURL: URL
    private let lock = NSLock()

    init(fileURL: URL = CrashDiagnosticsStore.defaultFileURL) {
        self.fileURL = fileURL
    }

    static var defaultFileURL: URL {
        URL.applicationSupportDirectory
            .appending(path: "Diagnostics", directoryHint: .isDirectory)
            .appending(path: "MetricKitDiagnostics.json", directoryHint: .notDirectory)
    }

    func append(_ new: [DiagnosticEntry]) {
        guard !new.isEmpty else { return }
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        do {
            try lock.withLock {
                let merged = CrashDiagnosticsFormat.capped(Self.load(from: fileURL) + new)
                try FileManager.default.createDirectory(
                    at: fileURL.deletingLastPathComponent(), withIntermediateDirectories: true
                )
                try encoder.encode(merged).write(to: fileURL, options: .atomic)
            }
        } catch {
            AppLog.app.error("Could not save diagnostics: \(error.localizedDescription, privacy: .public)")
        }
    }

    /// Reads the file directly. Writes replace it atomically, so a read sees the
    /// old list or the new one, never half of either. An unreadable file is empty.
    static func load(from url: URL = CrashDiagnosticsStore.defaultFileURL) -> [DiagnosticEntry] {
        guard let data = try? Data(contentsOf: url) else { return [] }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        return (try? decoder.decode([DiagnosticEntry].self, from: data)) ?? []
    }
}

/// Receives MetricKit diagnostics. iOS delivers them on the launch after the
/// event, so the subscriber must exist before the first scene appears.
final class CrashDiagnosticsSubscriber: NSObject, MXMetricManagerSubscriber, Sendable {
    static let shared = CrashDiagnosticsSubscriber()

    /// Registers once per process, however often `start()` is called.
    private static let registration: Void = {
        MXMetricManager.shared.add(CrashDiagnosticsSubscriber.shared)
    }()

    static func start() {
        _ = registration
    }

    private let store: CrashDiagnosticsStore

    init(store: CrashDiagnosticsStore = .shared) {
        self.store = store
        super.init()
    }

    func didReceive(_ payloads: [MXDiagnosticPayload]) {
        let entries = payloads.flatMap(CrashDiagnosticsFormat.entries(from:))
        // Saved first, so a crash that follows at once cannot lose the report.
        store.append(entries)
        for entry in entries {
            AppLog.app.error("MetricKit \(CrashDiagnosticsFormat.line(for: entry), privacy: .public)")
        }
    }
}
