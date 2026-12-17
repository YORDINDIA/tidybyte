import Foundation

/// What the analysis pipeline learned about one photo. One line of `analysis.log`.
///
/// Coordinates are never stored. Location is read from PhotoKit on each run.
/// Keys are short because a 27,000-photo library writes one of these per photo.
struct LibraryAnalysisRecord: Codable, Equatable, Sendable {
    enum CodingKeys: String, CodingKey {
        case id = "i", modified = "m", pipeline = "p", unavailable = "u"
        case scores = "s", labels = "l", topic = "t"
    }

    /// PhotoKit local identifier.
    let id: String
    /// Modification date when analyzed. A different date means the photo changed.
    let modified: Date?
    /// `OrganizeAnalysis.pipelineVersion` that wrote the row.
    let pipeline: Int
    /// No readable image (iCloud-only, or a failed decode). Retried on each run.
    var unavailable = false
    /// Gated score per category key. Only keys that matched are present.
    var scores: [String: Float] = [:]
    /// Top Vision labels (confidence 0.10 or more, at most 12), rounded to 2 decimals.
    var labels: [String: Float] = [:]
    /// Screenshots only: the `ScreenshotTopic` raw value.
    var topic: String?
}

/// Per-photo analysis rows, kept in `Application Support/Organize/analysis.log`.
///
/// Format: JSON lines. The first line is a header (`format`, `version`). Each
/// later line is one `LibraryAnalysisRecord`, with keys sorted. A later line for
/// the same id replaces the earlier one. Lines are used instead of a binary
/// format because a torn append leaves one partial last line, which `load`
/// cuts off, and the file can be read in any text editor.
///
/// A header of an older version is replaced with an empty file, so its rows are
/// gone. A header of a newer version, or a corrupt file, is backed up to
/// `analysis.log.bak` and the store starts empty. Rows are regenerated from the
/// photos, so nothing is lost. The file is excluded from backup.
actor LibraryAnalysisStore {
    /// 2 removed the face fields and the OCR tokens. A version 1 file is replaced, not backed up.
    static let formatVersion = 2
    /// Rows per append. Each append is one write, so a crash loses at most one batch.
    static let batchSize = 200
    private static let formatName = "tidybyte.organize.analysis"

    /// The app's store, so the Organize screen and Smart Categories share one copy in memory.
    static let shared = LibraryAnalysisStore(directory: URL.applicationSupportDirectory
        .appending(path: "Organize", directoryHint: .isDirectory))

    private struct Header: Codable, Equatable {
        let format: String
        let version: Int
    }

    private let directory: URL
    private var fileURL: URL { directory.appending(path: "analysis.log") }
    private var isLoaded = false
    private(set) var records: [String: LibraryAnalysisRecord] = [:]

    init(directory: URL) {
        self.directory = directory
    }

    /// Reads the file once. Cuts a partial last line off and drops rows that do not decode.
    /// A read error throws and leaves the store unloaded, so a later call reads again.
    func load() throws {
        guard !isLoaded else { return }
        records = try readRows()
        isLoaded = true
    }

    /// Adds rows, in batches of `batchSize`. Each batch is one write.
    func append(_ rows: [LibraryAnalysisRecord]) throws {
        try load()
        guard !rows.isEmpty else { return }
        let encoder = Self.encoder()
        var start = 0
        while start < rows.count {
            let end = min(start + Self.batchSize, rows.count)
            var lines = Data()
            for row in rows[start..<end] {
                lines.append(try encoder.encode(row))
                lines.append(0x0A)
            }
            try writeAppending(lines)
            start = end
        }
        for row in rows {
            records[row.id] = row
        }
    }

    /// Rewrites the file with the latest row of each id in `ids`. Rows for other
    /// ids (deleted photos) and superseded lines are dropped.
    func compact(keeping ids: Set<String>) throws {
        try load()
        let kept = records.values.filter { ids.contains($0.id) }.sorted { $0.id < $1.id }
        let encoder = Self.encoder()
        var data = try encoder.encode(Header(format: Self.formatName, version: Self.formatVersion))
        data.append(0x0A)
        for row in kept {
            data.append(try encoder.encode(row))
            data.append(0x0A)
        }
        try replaceFile(with: data)
        records = Dictionary(uniqueKeysWithValues: kept.map { ($0.id, $0) })
    }

    // MARK: - Private

    /// The rows in the file. Throws only when the file exists and cannot be read.
    private func readRows() throws -> [String: LibraryAnalysisRecord] {
        guard FileManager.default.fileExists(atPath: fileURL.path) else { return [:] }
        let data = try Data(contentsOf: fileURL)
        guard !data.isEmpty else {
            try writeEmpty()
            return [:]
        }
        guard let lastNewline = data.lastIndex(of: 0x0A) else {
            try resetWithBackup()
            return [:]
        }

        let complete = data[...lastNewline]
        let lines = complete.split(separator: 0x0A)
        let decoder = JSONDecoder()
        guard let first = lines.first, let header = try? decoder.decode(Header.self, from: first),
              header.format == Self.formatName else {
            try resetWithBackup()
            return [:]
        }
        if header.version < Self.formatVersion {
            // Written before the current fields. Replaced, not backed up: it may hold data this version does not keep.
            try writeEmpty()
            return [:]
        }
        guard header.version == Self.formatVersion else {
            try resetWithBackup()
            return [:]
        }
        if complete.count < data.count {
            try replaceFile(with: complete)
        }
        var rows: [String: LibraryAnalysisRecord] = [:]
        for line in lines.dropFirst() {
            if let record = try? decoder.decode(LibraryAnalysisRecord.self, from: line) {
                rows[record.id] = record
            }
        }
        return rows
    }

    private static func encoder() -> JSONEncoder {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return encoder
    }

    private func writeAppending(_ lines: Data) throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        if !FileManager.default.fileExists(atPath: fileURL.path) {
            try writeEmpty()
        }
        let handle = try FileHandle(forWritingTo: fileURL)
        defer { try? handle.close() }
        try handle.seekToEnd()
        try handle.write(contentsOf: lines)
        try handle.synchronize()
    }

    /// Writes a file that holds only the header.
    private func writeEmpty() throws {
        var data = try Self.encoder().encode(Header(format: Self.formatName, version: Self.formatVersion))
        data.append(0x0A)
        try replaceFile(with: data)
    }

    /// Replaces the file atomically, then keeps the new file out of backups. Its rows
    /// are regenerated from the photos, so it is cache, not user data.
    private func replaceFile(with data: Data) throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try data.write(to: fileURL, options: .atomic)
        var url = fileURL
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? url.setResourceValues(values)
    }

    /// Backs up a file this version cannot read, then starts empty.
    private func resetWithBackup() throws {
        OrganizeFile.backUpCorrupt(fileURL)
        try writeEmpty()
    }
}
