import Foundation

/// The text form of a report. The feedback email carries it and
/// `scripts/crash/symbolicate.mjs` parses it, so a change here needs the same
/// change there. One fact per line, English, and never translated.
enum DiagnosticReportText {
    static let header = "tidybyte-diagnostics 2"

    /// `text` on one line, without control characters, at most `limit` long.
    static func clean(_ text: String, limit: Int) -> String {
        let breaks = CharacterSet.whitespacesAndNewlines.union(.controlCharacters)
        let words = text.components(separatedBy: breaks).filter { !$0.isEmpty }
        return String(words.joined(separator: " ").prefix(max(0, limit)))
    }

    static func report(for entry: DiagnosticEntry) -> String {
        var lines = [
            "report \(entry.kind) \(entry.date.ISO8601Format())",
            "app \(entry.appVersion) (\(entry.build ?? "?"))",
            "os \(entry.osVersion)",
            "device \(entry.device ?? "?")",
            "detail \(entry.detail)"
        ]
        if let termination = entry.termination { lines.append("termination \(termination)") }
        if let exception = entry.exception {
            lines.append("objc-name \(exception.name)")
            lines.append("objc-class \(exception.className)")
            lines.append("objc-format \(exception.format)")
        }
        lines.append("roots \(entry.roots.isEmpty ? "-" : entry.roots.joined(separator: ","))")
        if let bytes = entry.unparsedTreeBytes { lines.append("tree unparsed \(bytes)") }
        if let thread = entry.thread { lines += threadLines(thread, isCrash: entry.kind == "crash") }
        lines.append("end")
        // A fact that carries a line break must not start a line of its own.
        return lines.map { clean($0, limit: .max) }.joined(separator: "\n")
    }

    /// The newest crashes, then the newest other reports, each newest first: a
    /// few hangs must not push out the crash. A report is included whole or not
    /// at all, because half a stack looks like a complete one. Nil when none fits.
    static func text(for entries: [DiagnosticEntry], limit: Int = 3, maxLength: Int = 20_000) -> String? {
        var parts: [String] = []
        var length = header.count
        let crashes = entries.filter { $0.kind == "crash" }.reversed()
        let others = entries.filter { $0.kind != "crash" }.reversed()
        for entry in (Array(crashes) + Array(others)).prefix(max(0, limit)) {
            let part = report(for: entry)
            guard length + 1 + part.count <= maxLength else { continue }
            parts.append(part)
            length += 1 + part.count
        }
        return parts.isEmpty ? nil : ([header] + parts).joined(separator: "\n")
    }

    /// Binaries first, then frames as `frame <index> <image> <offset>`.
    private static func threadLines(_ thread: DiagnosticThread, isCrash: Bool) -> [String] {
        var images: [String: Int] = [:]
        var imageLines: [String] = []
        var frameLines: [String] = []
        var expected = 0
        for frame in thread.frames {
            if frame.index != expected { frameLines.append("omitted \(thread.omitted)") }
            // The index comes from a file, so it can be any number.
            expected = frame.index == .max ? .max : frame.index + 1
            let image = "\(frame.uuid ?? "-") \(frame.binary)"
            let number = images[image] ?? images.count
            if images[image] == nil {
                images[image] = number
                imageLines.append("image \(number) \(image)")
            }
            frameLines.append("frame \(frame.index) \(number) \(frame.offset.map { String($0) } ?? "-")")
        }
        return ["thread \(isCrash ? "innermost-first" : "payload-order")"] + imageLines + frameLines
    }
}
