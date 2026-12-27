import CoreGraphics
import Foundation

/// A face the People flow can show or rank.
struct FaceItem: Identifiable, Hashable, Sendable {
    var id: String { key }
    let key: String
    let assetId: String
    /// Vision's normalized box. Origin at the bottom left.
    let box: CGRect
    let quality: Float
    let creationDate: Date?
    /// Distance to the nearest confirmed face. nil until ranked.
    var distance: Float?

    /// Stable across runs: the photo and the box, rounded to three decimals.
    static func key(assetId: String, box: CGRect) -> String {
        let parts = [box.minX, box.minY, box.width, box.height].map { String(format: "%.3f", $0) }
        return ([assetId] + parts).joined(separator: "|")
    }
}

/// The people index. Files live in `Application Support/Organize/People/`:
/// `faces.bin` (one Float16 row per face), `faces-index.json` and `persons.json`.
/// Face data is a cache of the photos. A file that does not match the index is
/// cleared, and the next scan rebuilds it.
actor FaceStore {
    static let indexVersion = 1
    static let rowBytes = FaceEmbedder.vectorLength * MemoryLayout<Float16>.size

    /// What the scan knew about one photo when it last analyzed it.
    struct ScanMark: Codable, Equatable, Sendable {
        var modifiedAt: Double?
        var creationDate: Double?
        var revision: Int
        var faceCount: Int
    }

    struct FaceRow: Codable, Equatable, Sendable {
        let assetId: String
        let x: Double
        let y: Double
        let width: Double
        let height: Double
        let quality: Float
        /// Row of `faces.bin`. Equals the position in `Index.faces` once compacted.
        var row: Int
    }

    struct Index: Codable, Equatable {
        var version = FaceStore.indexVersion
        /// Rows of `faces.bin` the index accounts for, including rows no face uses.
        var binRows = 0
        var faces: [FaceRow] = []
        var scans: [String: ScanMark] = [:]
    }

    /// One photo the scan analyzed, with its eligible faces.
    struct PhotoScan: Sendable {
        let assetId: String
        let modifiedAt: Date?
        let creationDate: Date?
        let faces: [FaceRecord]
    }

    struct PersonRecord: Codable, Equatable, Hashable, Sendable, Identifiable {
        var id: UUID
        var name: String
        /// Face keys the user confirmed.
        var confirmedKeys: [String]
        /// Face keys the user marked wrong. Never shown again for this person.
        var rejectedKeys: [String]
    }

    private struct PeopleDocument: Codable {
        var version = FaceStore.indexVersion
        var persons: [PersonRecord] = []
    }

    private let directory: URL
    private var index = Index()
    private var people: [PersonRecord] = []
    private var isReadOnly = false
    /// Changes whenever the set of indexed faces changes. Caches compare it to see whether they are stale.
    private(set) var generation = 0

    init(directory: URL) {
        self.directory = directory
        let indexURL = directory.appending(path: "faces-index.json")
        switch OrganizeFile.load(Index.self, from: indexURL, version: Self.indexVersion) {
        case .empty:
            break
        case .loaded(let loaded):
            index = loaded
        case .newerVersion:
            isReadOnly = true
        }
        if !isReadOnly, !Self.isConsistent(index, binSize: Self.fileSize(directory.appending(path: "faces.bin"))) {
            AppLog.app.error("People face index did not match its file and was cleared")
            index = Index()
            Self.removeFaceFiles(in: directory)
        }
        let personsURL = directory.appending(path: "persons.json")
        if case .loaded(let document) = OrganizeFile.load(PeopleDocument.self, from: personsURL, version: Self.indexVersion) {
            people = document.persons
        }
    }

    // MARK: - Reads

    var assetIdsScanned: Set<String> { Set(index.scans.keys) }

    var faceCount: Int { index.faces.count }

    /// True when the photo was analyzed with this revision and this modification date.
    func isScanned(_ assetId: String, modifiedAt: Date?, revision: Int) -> Bool {
        guard let mark = index.scans[assetId] else { return false }
        return mark.revision == revision && mark.modifiedAt == modifiedAt?.timeIntervalSince1970
    }

    /// Every indexed face, newest photo first, without vectors.
    func faces() -> [FaceItem] {
        index.faces.map(item).sorted {
            switch ($0.creationDate, $1.creationDate) {
            case let (lhs?, rhs?) where lhs != rhs: lhs > rhs
            case (nil, _?): false
            case (_?, nil): true
            default: $0.key < $1.key
            }
        }
    }

    /// Faces for the given keys, with their feature prints as Float32 in the order given.
    /// Keys that are not indexed are skipped.
    func vectors(forKeys keys: [String]) throws -> (faces: [FaceItem], values: [Float]) {
        let byKey = Dictionary(index.faces.map { (key(of: $0), $0) }, uniquingKeysWith: { first, _ in first })
        let found = keys.compactMap { byKey[$0] }
        let values = try readRows(found.map(\.row))
        return (found.map(item), values)
    }

    /// Calls `body` with the indexed faces in blocks of `size`, and their feature prints as Float32, row-major.
    /// Compacts first, so each block is one contiguous read.
    func forEachBlock(size: Int, _ body: ([FaceItem], [Float]) throws -> Void) throws {
        try compact()
        var start = 0
        while start < index.faces.count {
            let end = min(start + size, index.faces.count)
            let block = index.faces[start..<end]
            let values = try readFloats(rowStart: start, count: end - start)
            try body(block.map(item), values)
            start = end
        }
    }

    func persons() -> [PersonRecord] { people }

    // MARK: - Writes

    /// Replaces the faces and scan mark of each photo, then saves. The vectors
    /// reach the file before the index names them.
    func commit(_ photos: [PhotoScan]) throws {
        guard !photos.isEmpty else { return }
        try checkWritable()
        var next = index
        let replaced = Set(photos.map(\.assetId))
        next.faces.removeAll { replaced.contains($0.assetId) }
        var rows: [FaceRow] = []
        var bytes = Data()
        for photo in photos {
            next.scans[photo.assetId] = ScanMark(
                modifiedAt: photo.modifiedAt?.timeIntervalSince1970,
                creationDate: photo.creationDate?.timeIntervalSince1970,
                revision: FaceEmbedder.revision,
                faceCount: photo.faces.count)
            for face in photo.faces {
                rows.append(FaceRow(assetId: photo.assetId, x: face.box.minX, y: face.box.minY,
                                    width: face.box.width, height: face.box.height,
                                    quality: face.quality, row: next.binRows + rows.count))
                bytes.append(face.vector.withUnsafeBufferPointer { Data(buffer: $0) })
            }
        }
        if !bytes.isEmpty {
            try writeBytes(bytes, atRow: next.binRows)
        }
        next.binRows += rows.count
        next.faces.append(contentsOf: rows)
        try saveIndex(next)
        index = next
        generation += 1
    }

    /// Drops the faces and scan marks of deleted photos. Their rows stay in the
    /// file until `compact()`.
    func remove(assetIds: Set<String>) throws {
        guard !assetIds.isEmpty else { return }
        try checkWritable()
        var next = index
        next.faces.removeAll { assetIds.contains($0.assetId) }
        for id in assetIds { next.scans[id] = nil }
        try saveIndex(next)
        index = next
        generation += 1
    }

    /// Rewrites `faces.bin` with live rows only, so each row number is its position again.
    func compact() throws {
        guard index.binRows != index.faces.count else { return }
        try checkWritable()
        let ordered = index.faces.sorted { $0.row < $1.row }
        let bytes = try readRawRows(ordered.map(\.row))
        let temporary = directory.appending(path: "faces.bin.tmp")
        try ensureDirectory()
        try bytes.write(to: temporary, options: .atomic)
        _ = try FileManager.default.replaceItemAt(binURL, withItemAt: temporary)
        var next = index
        next.faces = ordered.enumerated().map { position, face in
            var moved = face
            moved.row = position
            return moved
        }
        next.binRows = ordered.count
        // The file already has the new rows, so memory follows it even when the save fails.
        index = next
        do {
            try saveIndex(next)
        } catch {
            // The saved index names the old rows. Without it, the next launch scans again.
            try? FileManager.default.removeItem(at: indexURL)
            throw error
        }
    }

    func savePerson(_ person: PersonRecord) throws {
        try checkWritable()
        var next = people
        if let existing = next.firstIndex(where: { $0.id == person.id }) {
            next[existing] = person
        } else {
            next.append(person)
        }
        let document = PeopleDocument(persons: next)
        try ensureDirectory()
        try JSONEncoder().encode(document).write(to: directory.appending(path: "persons.json"), options: .atomic)
        people = next
    }

    /// Deletes the whole people directory, including backups and files from a later version.
    /// Nothing is recreated until the next scan.
    func deleteAll() {
        index = Index()
        people = []
        isReadOnly = false
        generation += 1
        try? FileManager.default.removeItem(at: directory)
    }

    // MARK: - Files

    private var binURL: URL { directory.appending(path: "faces.bin") }
    private var indexURL: URL { directory.appending(path: "faces-index.json") }

    private func checkWritable() throws {
        guard !isReadOnly else { throw OrganizeStoreError.readOnly }
    }

    private func saveIndex(_ next: Index) throws {
        try ensureDirectory()
        try JSONEncoder().encode(next).write(to: indexURL, options: .atomic)
    }

    private func writeBytes(_ bytes: Data, atRow row: Int) throws {
        try ensureDirectory()
        if !FileManager.default.fileExists(atPath: binURL.path) {
            FileManager.default.createFile(atPath: binURL.path, contents: nil)
        }
        let handle = try FileHandle(forUpdating: binURL)
        defer { try? handle.close() }
        try handle.seek(toOffset: UInt64(row * Self.rowBytes))
        try handle.write(contentsOf: bytes)
    }

    /// Reads whole rows from the handle's position. Throws on a short read: the
    /// callers index the result by row, so missing bytes would trap later.
    private static func readRows(_ count: Int, from handle: FileHandle) throws -> Data {
        let bytes = try handle.read(upToCount: count * rowBytes) ?? Data()
        guard bytes.count == count * rowBytes else { throw CocoaError(.fileReadCorruptFile) }
        return bytes
    }

    /// The raw Float16 bytes of the given rows, in order.
    private func readRawRows(_ rows: [Int]) throws -> Data {
        guard !rows.isEmpty else { return Data() }
        let handle = try FileHandle(forReadingFrom: binURL)
        defer { try? handle.close() }
        var bytes = Data(capacity: rows.count * Self.rowBytes)
        for row in rows {
            try handle.seek(toOffset: UInt64(row * Self.rowBytes))
            bytes.append(try Self.readRows(1, from: handle))
        }
        return bytes
    }

    /// Float32 values of the given rows, in order.
    private func readRows(_ rows: [Int]) throws -> [Float] {
        Self.floats(from: try readRawRows(rows))
    }

    private func readFloats(rowStart: Int, count: Int) throws -> [Float] {
        let handle = try FileHandle(forReadingFrom: binURL)
        defer { try? handle.close() }
        try handle.seek(toOffset: UInt64(rowStart * Self.rowBytes))
        return Self.floats(from: try Self.readRows(count, from: handle))
    }

    private static func floats(from bytes: Data) -> [Float] {
        bytes.withUnsafeBytes { raw in
            (0..<(raw.count / 2)).map { Float(raw.loadUnaligned(fromByteOffset: $0 * 2, as: Float16.self)) }
        }
    }

    private static func fileSize(_ url: URL) -> Int {
        (try? FileManager.default.attributesOfItem(atPath: url.path)[.size] as? Int) ?? 0
    }

    /// The index may only name rows the file holds, and each face must sit below the row count.
    private static func isConsistent(_ index: Index, binSize: Int) -> Bool {
        guard index.version == indexVersion, index.binRows >= 0, index.binRows * rowBytes <= binSize else { return false }
        return index.faces.allSatisfy { $0.row >= 0 && $0.row < index.binRows }
    }

    /// Clears only the face files. `persons.json` holds the user's names and choices, so it stays.
    private static func removeFaceFiles(in directory: URL) {
        for name in ["faces.bin", "faces.bin.tmp", "faces-index.json"] {
            try? FileManager.default.removeItem(at: directory.appending(path: name))
        }
    }

    /// Creates the people directory and keeps it out of iCloud and device backups.
    private func ensureDirectory() throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var url = directory
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try url.setResourceValues(values)
    }

    private func key(of row: FaceRow) -> String {
        FaceItem.key(assetId: row.assetId, box: CGRect(x: row.x, y: row.y, width: row.width, height: row.height))
    }

    private func item(_ row: FaceRow) -> FaceItem {
        let box = CGRect(x: row.x, y: row.y, width: row.width, height: row.height)
        let created = index.scans[row.assetId]?.creationDate.map(Date.init(timeIntervalSince1970:))
        return FaceItem(key: FaceItem.key(assetId: row.assetId, box: box), assetId: row.assetId, box: box,
                        quality: row.quality, creationDate: created, distance: nil)
    }
}
