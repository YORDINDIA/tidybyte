import Foundation
import MetricKit

/// One crash, hang, CPU or disk-write report that iOS handed to the app through
/// MetricKit, reduced to a few facts. Nothing here leaves the device: it goes to
/// `AppLog` and to a small file (`CrashDiagnosticsStore`), and the user can send
/// it only by choosing to email feedback.
///
/// Call trees are reduced to binary names and sample counts. No file path, photo
/// name, asset id or user text is kept, because MetricKit does not provide any.
struct DiagnosticEntry: Codable, Equatable, Sendable {
    /// "crash", "hang", "cpu" or "disk".
    var kind: String
    var date: Date
    var appVersion: String
    var osVersion: String
    /// Kind-specific numbers, e.g. `signal=11 type=1 code=0`.
    var detail: String
    /// Root frames of the call tree as `binary:samples`, most samples first.
    var roots: [String]
    /// The binary at the bottom of the attributed thread, when the tree has one.
    var leaf: String?
}

/// Pure formatting for `DiagnosticEntry`, kept apart from MetricKit so tests can
/// feed it JSON without a payload.
enum CrashDiagnosticsFormat {
    /// Entries kept on disk.
    static let entryCap = 20
    /// Root frames listed per entry.
    static let rootLimit = 4
    private static let nameLimit = 40

    struct RootFrame: Equatable, Sendable {
        let name: String
        let count: Int
    }

    /// Root frames of an `MXCallStackTree.jsonRepresentation()`, grouped by
    /// binary name. The count is the frames' `sampleCount` (1 when absent), so a
    /// hang tree shows where the samples were and a crash tree shows its threads.
    static func rootFrames(inCallStackTree json: Data, limit: Int = rootLimit) -> [RootFrame] {
        var counts: [String: Int] = [:]
        for stack in callStacks(in: json) {
            for frame in rootFrames(of: stack) {
                counts[name(of: frame), default: 0] += samples(of: frame)
            }
        }
        let sorted = counts
            .map { RootFrame(name: $0.key, count: $0.value) }
            .sorted { $0.count != $1.count ? $0.count > $1.count : $0.name < $1.name }
        return Array(sorted.prefix(max(0, limit)))
    }

    /// The binary at the bottom of the heaviest path through the thread MetricKit
    /// attributes the report to. Nil when the tree has no attributed thread.
    static func attributedLeaf(inCallStackTree json: Data) -> String? {
        guard let stack = callStacks(in: json).first(where: { ($0["threadAttributed"] as? Bool) == true }),
              var frame = heaviest(rootFrames(of: stack)) else { return nil }
        var depth = 0
        while let next = heaviest(subFrames(of: frame)), depth < 2_000 {
            frame = next
            depth += 1
        }
        return name(of: frame)
    }

    /// One log line. No newline, so it is safe in a log and in a mail body.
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
            result.append(entry("crash", date, diagnostic, diagnostic.callStackTree, detail))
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
        let tree = callStackTree.jsonRepresentation()
        return DiagnosticEntry(
            kind: kind,
            date: date,
            appVersion: diagnostic.applicationVersion,
            osVersion: diagnostic.metaData.osVersion,
            detail: detail,
            roots: rootFrames(inCallStackTree: tree).map { "\($0.name):\($0.count)" },
            leaf: attributedLeaf(inCallStackTree: tree)
        )
    }

    private static func number(_ value: NSNumber?) -> String {
        value.map { String($0.intValue) } ?? "?"
    }

    // MARK: - Call tree JSON

    private static func callStacks(in json: Data) -> [[String: Any]] {
        guard let root = try? JSONSerialization.jsonObject(with: json) as? [String: Any] else { return [] }
        return root["callStacks"] as? [[String: Any]] ?? []
    }

    /// MetricKit writes the roots as an array; a single object is accepted too.
    private static func rootFrames(of stack: [String: Any]) -> [[String: Any]] {
        frames(from: stack["callStackRootFrames"])
    }

    private static func subFrames(of frame: [String: Any]) -> [[String: Any]] {
        frames(from: frame["subFrames"])
    }

    private static func frames(from value: Any?) -> [[String: Any]] {
        if let list = value as? [[String: Any]] { return list }
        if let one = value as? [String: Any] { return [one] }
        return []
    }

    private static func heaviest(_ frames: [[String: Any]]) -> [String: Any]? {
        var best: [String: Any]?
        for frame in frames where best == nil || samples(of: frame) > samples(of: best ?? [:]) {
            best = frame
        }
        return best
    }

    private static func samples(of frame: [String: Any]) -> Int {
        max(1, frame["sampleCount"] as? Int ?? 1)
    }

    private static func name(of frame: [String: Any]) -> String {
        let raw = (frame["binaryName"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return raw.isEmpty ? "?" : String(raw.prefix(nameLimit))
    }
}

/// The last `entryCap` entries, in `Application Support/Diagnostics`. An actor
/// so two payloads delivered together cannot overwrite each other.
actor CrashDiagnosticsStore {
    static let shared = CrashDiagnosticsStore()

    private let fileURL: URL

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
        let merged = CrashDiagnosticsFormat.capped(Self.load(from: fileURL) + new)
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        do {
            try FileManager.default.createDirectory(
                at: fileURL.deletingLastPathComponent(), withIntermediateDirectories: true
            )
            try encoder.encode(merged).write(to: fileURL, options: .atomic)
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

    /// The newest entries as log lines, newest last, for the feedback email.
    static func recentLines(
        limit: Int = 3, from url: URL = CrashDiagnosticsStore.defaultFileURL
    ) -> [String] {
        load(from: url).suffix(max(0, limit)).map(CrashDiagnosticsFormat.line(for:))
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
        guard !entries.isEmpty else { return }
        for entry in entries {
            AppLog.app.error("MetricKit \(CrashDiagnosticsFormat.line(for: entry), privacy: .public)")
        }
        let store = store
        Task { await store.append(entries) }
    }
}
