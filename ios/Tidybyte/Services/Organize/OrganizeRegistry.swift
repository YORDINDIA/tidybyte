import Foundation

/// Versioned JSON files for Organize. Shared by the registry and the journal.
enum OrganizeFile {
    typealias Writer = @Sendable (Data, URL) throws -> Void

    static let atomicWrite: Writer = { data, url in
        try data.write(to: url, options: .atomic)
    }

    enum LoadResult<Document> {
        /// No file, or a file that was backed up as corrupt. Start empty and write.
        case empty
        case loaded(Document)
        /// Written by a newer app. Read only; never overwritten.
        case newerVersion
    }

    /// Reads only the version, so a newer file of another shape is not mistaken for a corrupt one.
    private struct VersionHeader: Decodable {
        let version: Int
    }

    static func load<Document: Decodable>(_ type: Document.Type, from url: URL, version: Int) -> LoadResult<Document> {
        guard FileManager.default.fileExists(atPath: url.path) else { return .empty }
        guard let data = try? Data(contentsOf: url) else {
            backUpCorrupt(url)
            return .empty
        }
        if let header = try? JSONDecoder().decode(VersionHeader.self, from: data) {
            if header.version > version { return .newerVersion }
            if header.version == version, let document = try? JSONDecoder().decode(Document.self, from: data) {
                return .loaded(document)
            }
        }
        backUpCorrupt(url)
        return .empty
    }

    /// Copies a file that this version cannot read to `<name>.bak`, replacing any earlier backup.
    static func backUpCorrupt(_ url: URL) {
        let backup = url.appendingPathExtension("bak")
        try? FileManager.default.removeItem(at: backup)
        do {
            try FileManager.default.copyItem(at: url, to: backup)
            AppLog.app.error("Organize file was unreadable and was backed up: \(url.lastPathComponent, privacy: .public)")
        } catch {
            AppLog.app.error("Organize file was unreadable and the backup failed: \(url.lastPathComponent, privacy: .public)")
        }
    }
}

/// Thrown when a store cannot save. The file on disk is left as it was.
enum OrganizeStoreError: Error {
    case readOnly
    /// The journal has no run with the given id.
    case noRun
}

/// One group TidyByte knows about: a candidate it has proposed or written.
struct OrganizeGroup: Codable, Equatable, Sendable {
    var id: UUID
    var kind: OrganizeKind
    var key: String
    var title: String
    var titleIsUserEdited: Bool
    var memberIds: [String]
    /// Photos the user removed from this group. Never re-added.
    var excludedIds: [String]
    /// Albums TidyByte created or filled for this group, oldest first.
    var albumIds: [String]
    /// Member count when the user dismissed the group. nil when not dismissed.
    var dismissedAtCount: Int?
    var lastSeen: Date
}

struct OrganizeRegistryDocument: Codable, Equatable, Sendable {
    var version = OrganizeRegistry.formatVersion
    var groups: [OrganizeGroup] = []
    /// Every album TidyByte created, across runs.
    var createdAlbumIds: [String] = []
    /// The "TidyByte" folder, when TidyByte made or reused one.
    var folderId: String?
}

/// Remembers which albums TidyByte made for which group, so a later run links to
/// them. File: `Application Support/Organize/registry.json`.
actor OrganizeRegistry {
    static let formatVersion = 1

    private let fileURL: URL
    private let write: OrganizeFile.Writer
    private(set) var document: OrganizeRegistryDocument
    private(set) var isReadOnly: Bool

    init(directory: URL, write: @escaping OrganizeFile.Writer = OrganizeFile.atomicWrite) {
        fileURL = directory.appending(path: "registry.json")
        self.write = write
        switch OrganizeFile.load(OrganizeRegistryDocument.self, from: fileURL, version: Self.formatVersion) {
        case .empty:
            document = OrganizeRegistryDocument()
            isReadOnly = false
        case .loaded(let loaded):
            document = loaded
            isReadOnly = false
        case .newerVersion:
            document = OrganizeRegistryDocument()
            isReadOnly = true
        }
    }

    /// Applies `change` and saves it. Throws when the file is read-only or cannot
    /// be written. The state is then unchanged.
    func update(_ change: (inout OrganizeRegistryDocument) -> Void) throws {
        guard !isReadOnly else { throw OrganizeStoreError.readOnly }
        var next = document
        change(&next)
        let data = try JSONEncoder().encode(next)
        try FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        try write(data, fileURL)
        document = next
    }

    /// A dismissed group stays hidden until its member count is over its count at
    /// dismissal and has grown by at least 50%.
    static func staysDismissed(_ group: OrganizeGroup, currentCount: Int) -> Bool {
        guard let dismissed = group.dismissedAtCount else { return false }
        return !(currentCount > dismissed && 2 * currentCount >= 3 * dismissed)
    }
}
