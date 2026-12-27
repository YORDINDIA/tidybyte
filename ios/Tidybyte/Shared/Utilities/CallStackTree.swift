import Foundation

/// One frame of a call stack. The binary UUID and the offset are what
/// `scripts/crash/symbolicate.mjs` needs to find the function and line.
struct DiagnosticFrame: Codable, Equatable, Sendable {
    /// Position in the whole stack, so a cut in the middle stays visible.
    var index: Int
    var binary: String
    var uuid: String?
    var offset: UInt64?
}

/// The attributed thread of a report, in the order MetricKit gave it.
struct DiagnosticThread: Codable, Equatable, Sendable {
    /// The first `headLimit` and last `tailLimit` frames.
    var frames: [DiagnosticFrame]
    /// Frames left out between the two parts.
    var omitted: Int
}

/// Read access to an `MXCallStackTree.jsonRepresentation()`. Every walk is a
/// loop, and no number in the JSON is converted in a way that can trap.
struct CallStackTree {
    static let headLimit = 100
    static let tailLimit = 20
    private static let nameLimit = 40
    /// Keeps a sum of counts far from `Int.max`, whatever the JSON says.
    private static let sampleLimit = 1_000_000

    struct RootFrame: Equatable, Sendable {
        let name: String
        let count: Int
    }

    private let stacks: [[String: Any]]

    /// Nil when the JSON cannot be read. `JSONSerialization` also refuses very
    /// deep nesting, so a stack overflow can end here.
    init?(json: Data) {
        guard let root = try? JSONSerialization.jsonObject(with: json) as? [String: Any],
              let stacks = root["callStacks"] as? [[String: Any]] else { return nil }
        self.stacks = stacks
    }

    /// Root frames of every thread, grouped by binary name. The count is the
    /// frames' `sampleCount` (1 when absent), so a hang tree shows where the
    /// samples were and a crash tree shows its threads.
    func rootFrames(limit: Int = CrashDiagnosticsFormat.rootLimit) -> [RootFrame] {
        var counts: [String: Int] = [:]
        for stack in stacks {
            for frame in Self.frames(from: stack["callStackRootFrames"]) {
                counts[Self.name(of: frame), default: 0] += Self.samples(of: frame)
            }
        }
        let sorted = counts
            .map { RootFrame(name: $0.key, count: $0.value) }
            .sorted { $0.count != $1.count ? $0.count > $1.count : $0.name < $1.name }
        return Array(sorted.prefix(max(0, limit)))
    }

    /// The heaviest path through the thread MetricKit attributes the report to.
    /// Nil when no thread is attributed or it has no frames.
    ///
    /// In a crash tree the root is the innermost frame, the one that was running.
    /// The order in the other kinds of tree is not documented.
    func attributedThread(head: Int = CallStackTree.headLimit, tail: Int = CallStackTree.tailLimit) -> DiagnosticThread? {
        guard let stack = stacks.first(where: { ($0["threadAttributed"] as? Bool) == true }) else { return nil }
        var path: [DiagnosticFrame] = []
        var next = Self.heaviest(Self.frames(from: stack["callStackRootFrames"]))
        while let frame = next {
            path.append(DiagnosticFrame(
                index: path.count,
                binary: Self.name(of: frame),
                uuid: (frame["binaryUUID"] as? String).flatMap(UUID.init(uuidString:))?.uuidString,
                offset: frame["offsetIntoBinaryTextSegment"] as? UInt64
            ))
            next = Self.heaviest(Self.frames(from: frame["subFrames"]))
        }
        guard !path.isEmpty else { return nil }
        let omitted = path.count - head - tail
        guard omitted > 0 else { return DiagnosticThread(frames: path, omitted: 0) }
        return DiagnosticThread(frames: Array(path.prefix(head) + path.suffix(tail)), omitted: omitted)
    }

    /// MetricKit writes frames as an array; a single object is accepted too.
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
        min(max(1, frame["sampleCount"] as? Int ?? 1), sampleLimit)
    }

    private static func name(of frame: [String: Any]) -> String {
        let name = DiagnosticReportText.clean(frame["binaryName"] as? String ?? "", limit: nameLimit)
        return name.isEmpty ? "?" : name
    }
}
