import Foundation

extension StorageSnapshot {
    /// A scan snapshot belongs to exactly one session, not whichever scan wrote last.
    /// Also reconstructs legacy snapshots whose random IDs cannot identify their session.
    public static func forScan(
        _ session: ScanSession, files: [FileRecord], findings: [Finding], projects: [ProjectUnit]
    ) -> StorageSnapshot {
        let rootPaths = Set(session.rootURLs.map(\.path))
        let rootTotals = rootPaths.reduce(into: [String: Int64]()) { totals, path in
            let prefix = path.hasSuffix("/") ? path : path + "/"
            totals[path] = files.reduce(0) { total, file in
                total + (file.displayPath == path || file.displayPath.hasPrefix(prefix) ? max(0, file.sizeBytes) : 0)
            }
        }
        return StorageSnapshot(
            id: session.id, createdAt: session.completedAt ?? session.startedAt,
            totalBytes: files.reduce(0) { $0 + max(0, $1.sizeBytes) },
            bytesByCategory: findings.reduce(into: [:]) { $0[$1.category, default: 0] += $1.bytesReclaimable },
            bytesByRootPath: rootTotals,
            bytesByProject: projects.reduce(into: [:]) { $0[$1.name, default: 0] += $1.totalBytes },
            removedBytesThroughApp: 0)
    }
}
