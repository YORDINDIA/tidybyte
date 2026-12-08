import Foundation
import Photos

/// Keeps a Cleanup tool's last scan and its checked items on disk, so both
/// survive a quit. One JSON file per name in Application Support (iOS may purge
/// Caches). Settings > Clear Saved Scans removes them all.
///
/// A file records the settings that produced it (`stamp`, such as the blur
/// sensitivity). A load with a different stamp, or from an older file format,
/// returns nil, so a tool never shows results its current settings would not
/// produce.
///
/// Encoding, writing and reading run on one serial queue, off the main thread
/// and in call order: a load always sees every save made before it.
@MainActor
enum SavedScanStore {
    /// The access scope that produced a resumable scan checkpoint. Limited
    /// access is valid for preserving visible work, but a missing asset is
    /// never evidence that the user deleted it.
    enum ScanScope: String, Codable, Sendable {
        case full
        case limited
    }

    /// Generic progress metadata shared by every scanner. The tool owns the
    /// payload so each scanner can persist its own cursor and partial results.
    struct ScanCheckpoint<Payload: Codable & Sendable>: Codable, Sendable {
        let runID: UUID
        let startedAt: Date
        let updatedAt: Date
        let stamp: String
        let phase: String
        let cursor: Int
        let processedCount: Int
        let totalCount: Int
        let progress: Float
        let libraryEpoch: Int
        let scope: ScanScope
        let payload: Payload
    }

    /// Bump when a payload changes shape: older files then stop loading.
    static let formatVersion = 1
    /// Progress has its own version so adding checkpoints does not invalidate
    /// completed scan files written with `formatVersion`.
    static let checkpointFormatVersion = 1

    /// Where the files live. Tests point it at a temporary folder.
    static var directory: URL = URL.applicationSupportDirectory.appending(path: "SavedScans", directoryHint: .isDirectory)

    /// Off in unit tests, which run inside the app: a save from one test must
    /// not change what another test loads. The store's own tests turn it on
    /// with a temporary `directory`.
    static var isEnabled = ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] == nil

    /// True when PhotoKit sees the whole library. With limited access a photo
    /// missing from a read may still exist, so nothing is restored (a restore
    /// drops missing photos and saves the shorter list) and picks are not
    /// saved (the visible picks would replace the full set). Tests replace it.
    static var canTrustLibrary: () -> Bool = {
        CompressionJournal.canReadLibrary(PHPhotoLibrary.authorizationStatus(for: .readWrite))
    }

    /// Progress checkpoints may be stored with full or limited Photos access.
    /// The default rejects denied and undetermined states.
    static var canPersistScan: () -> Bool = {
        currentScanScope() != nil
    }

    private nonisolated static let queue = DispatchQueue(label: "SavedScanStore", qos: .utility)

    /// The identity of the checkpoint last written to a file by this process.
    /// A later save compares against it instead of reading and decoding the
    /// whole previous file, which on a large library is megabytes per write.
    private struct CheckpointHeader: Sendable {
        let runID: UUID
        let startedAt: Date
        let updatedAt: Date
    }

    /// Touched only from `queue`, which serializes every read and write.
    private nonisolated(unsafe) static var lastWrittenHeaders: [String: CheckpointHeader] = [:]
    /// Main-actor timestamps prevent a late callback from recreating a file
    /// after its scan was cleared. A newer run starts after the clear and is
    /// still allowed to create a fresh checkpoint.
    private static var checkpointClearDates: [String: Date] = [:]
    /// A Settings > Clear Saved Scans operation removes every checkpoint. Keep
    /// a tombstone per directory so a callback from any pre-clear run cannot
    /// recreate one of those files after the directory deletion is queued.
    private static var checkpointClearAllDates: [URL: Date] = [:]

    private struct Envelope<Payload: Codable>: Codable {
        let version: Int
        let savedAt: Date
        let stamp: String
        let payload: Payload
    }

    private struct CheckpointEnvelope<Payload: Codable>: Codable {
        let version: Int
        let checkpoint: Payload
    }

    static func save<Payload: Codable & Sendable>(_ payload: Payload, name: String, stamp: String = "") {
        guard isEnabled else { return }
        let folder = directory, file = url(name), version = formatVersion
        queue.async {
            let envelope = Envelope(version: version, savedAt: .now, stamp: stamp, payload: payload)
            do {
                try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
                try JSONEncoder().encode(envelope).write(to: file, options: [.atomic])
            } catch {
                AppLog.data.error("Saving \(name, privacy: .public) failed: \(error.localizedDescription, privacy: .public)")
            }
        }
    }

    /// The saved payload and when it was saved, or nil when there is none, it
    /// cannot be read, or it was made with other settings or an older format.
    static func load<Payload: Codable & Sendable>(_ type: Payload.Type, name: String, stamp: String = "") async -> (payload: Payload, savedAt: Date)? {
        guard isEnabled else { return nil }
        let file = url(name), version = formatVersion
        return await withCheckedContinuation { continuation in
            queue.async {
                guard let data = try? Data(contentsOf: file),
                      let envelope = try? JSONDecoder().decode(Envelope<Payload>.self, from: data),
                      envelope.version == version, envelope.stamp == stamp else {
                    continuation.resume(returning: nil)
                    return
                }
                continuation.resume(returning: (envelope.payload, envelope.savedAt))
            }
        }
    }

    /// The checked items of a tool, saved on every change.
    static func saveSelection(_ ids: Set<String>, name: String) {
        guard canTrustLibrary() else { return }
        save(ids.sorted(), name: "\(name).selection")
    }

    static func selection(name: String) async -> Set<String> {
        guard canTrustLibrary() else { return [] }
        return Set(await load([String].self, name: "\(name).selection")?.payload ?? [])
    }

    /// A first load can lose ownership while its selection file is being read.
    /// Only the winning load installs and persists the still-listed picks.
    static func restoreFirstSelection(
        name: String, pending: () -> Bool, listed: () -> [String],
        read: @MainActor (String) async -> Set<String> = SavedScanStore.selection(name:),
        apply: (Set<String>) -> Void
    ) async {
        guard pending(), !Task.isCancelled else { return }
        let saved = await read(name)
        guard pending(), !Task.isCancelled else { return }
        let picks = saved.intersection(listed())
        apply(picks)
        saveSelection(picks, name: name)
    }

    /// Maps a PhotoKit authorization status to a scope that is safe to store
    /// with a progress checkpoint. Denied and unknown states cannot produce a
    /// usable checkpoint.
    nonisolated static func scanScope(for status: PHAuthorizationStatus) -> ScanScope? {
        switch status {
        case .authorized: .full
        case .limited: .limited
        default: nil
        }
    }

    static func currentScanScope() -> ScanScope? {
        scanScope(for: PHPhotoLibrary.authorizationStatus(for: .readWrite))
    }

    /// Saves one resumable progress checkpoint. A newer run replaces an older
    /// checkpoint, while late writes from an older run are ignored.
    static func saveCheckpoint<Payload: Codable & Sendable>(
        _ payload: Payload,
        name: String,
        stamp: String = "",
        phase: String,
        cursor: Int,
        processedCount: Int,
        totalCount: Int,
        progress: Float,
        libraryEpoch: Int,
        scope: ScanScope,
        runID: UUID,
        startedAt: Date
    ) {
        guard isEnabled, canPersistScan() else { return }
        let folder = directory
        let file = checkpointURL(name)
        let version = checkpointFormatVersion
        let clearDate = checkpointClearDates[name]
        let clearAllDate = checkpointClearAllDates[folder]
        queue.async {
            let checkpoint = ScanCheckpoint(
                runID: runID,
                startedAt: startedAt,
                updatedAt: .now,
                stamp: stamp,
                phase: phase,
                cursor: cursor,
                processedCount: processedCount,
                totalCount: totalCount,
                progress: progress,
                libraryEpoch: libraryEpoch,
                scope: scope,
                payload: payload
            )
            if let clearDate, checkpoint.startedAt <= clearDate { return }
            if let clearAllDate, checkpoint.startedAt <= clearAllDate { return }
            guard shouldWriteCheckpoint(checkpoint, version: version, file: file) else { return }
            writeCheckpoint(checkpoint, version: version, folder: folder, file: file, name: name)
        }
    }

    /// Loads a progress checkpoint. The caller decides whether an in-progress
    /// or completed checkpoint is appropriate for the current screen.
    static func loadCheckpoint<Payload: Codable & Sendable>(
        _ type: Payload.Type,
        name: String,
        stamp: String = ""
    ) async -> ScanCheckpoint<Payload>? {
        guard isEnabled else { return nil }
        let file = checkpointURL(name)
        let version = checkpointFormatVersion
        return await withCheckedContinuation { continuation in
            queue.async {
                guard let checkpoint: ScanCheckpoint<Payload> = readCheckpoint(version: version, file: file),
                      checkpoint.stamp == stamp else {
                    continuation.resume(returning: nil)
                    return
                }
                continuation.resume(returning: checkpoint)
            }
        }
    }

    /// Removes a progress checkpoint. The queue ordering keeps a prior save
    /// ahead of this clear, so completed scans cannot leave stale progress.
    static func removeCheckpoint(name: String) {
        guard isEnabled else { return }
        checkpointClearDates[name] = .now
        let file = checkpointURL(name)
        queue.async {
            lastWrittenHeaders[file.path] = nil
            try? FileManager.default.removeItem(at: file)
        }
    }

    /// Complete summaries for saved ids, read off the main thread. Ids no longer
    /// in the library are missing from the result.
    static func summaries(for ids: [String]) async -> [String: AssetSummary] {
        let service = PhotoLibraryService.shared
        return await Task.detached(priority: .userInitiated) { service.fetchSummaries(for: ids) }.value
    }

    /// Returns once every queued write is on disk. The app calls it, under a
    /// background-task assertion, when it moves to the background.
    nonisolated static func flush() async {
        await withCheckedContinuation { continuation in
            queue.async { continuation.resume() }
        }
    }

    /// True when a photo's modification date matches the one saved with the
    /// scan, so the scan still describes it. Within a millisecond: a date can
    /// lose sub-microsecond digits in a JSON round trip.
    nonisolated static func sameModification(_ saved: Date?, _ current: Date?) -> Bool {
        switch (saved, current) {
        case (nil, nil): true
        case let (saved?, current?): abs(saved.timeIntervalSince(current)) < 0.001
        default: false
        }
    }

    /// Settings > Clear Saved Scans.
    static func removeAll() {
        checkpointClearDates.removeAll()
        let folder = directory
        checkpointClearAllDates[folder] = .now
        queue.async {
            lastWrittenHeaders.removeAll()
            try? FileManager.default.removeItem(at: folder)
        }
    }

    private static func url(_ name: String) -> URL {
        directory.appending(path: "\(name).json", directoryHint: .notDirectory)
    }

    private static func checkpointURL(_ name: String) -> URL {
        directory.appending(path: "\(name).progress.json", directoryHint: .notDirectory)
    }

    private nonisolated static func readCheckpoint<Payload: Codable>(version: Int, file: URL) -> ScanCheckpoint<Payload>? {
        guard let data = try? Data(contentsOf: file),
              let envelope = try? JSONDecoder().decode(CheckpointEnvelope<ScanCheckpoint<Payload>>.self, from: data),
              envelope.version == version else { return nil }
        return envelope.checkpoint
    }

    /// The header of the checkpoint on disk. A file this process wrote is
    /// answered from memory (while the file still exists), so only the first
    /// save of a run reads the file, and then only its header fields.
    private nonisolated static func currentCheckpointHeader(version: Int, file: URL) -> CheckpointHeader? {
        if let cached = lastWrittenHeaders[file.path], FileManager.default.fileExists(atPath: file.path) {
            return cached
        }
        lastWrittenHeaders[file.path] = nil
        guard let data = try? Data(contentsOf: file),
              let envelope = try? JSONDecoder().decode(HeaderEnvelope.self, from: data),
              envelope.version == version else { return nil }
        return CheckpointHeader(
            runID: envelope.checkpoint.runID,
            startedAt: envelope.checkpoint.startedAt,
            updatedAt: envelope.checkpoint.updatedAt
        )
    }

    /// Only the fields `shouldWriteCheckpoint` compares. Decoding ignores the
    /// payload, so no result array is built.
    private struct HeaderEnvelope: Decodable {
        struct Fields: Decodable {
            let runID: UUID
            let startedAt: Date
            let updatedAt: Date
        }
        let version: Int
        let checkpoint: Fields
    }

    private nonisolated static func shouldWriteCheckpoint<Payload: Codable>(
        _ incoming: ScanCheckpoint<Payload>,
        version: Int,
        file: URL
    ) -> Bool {
        guard let current = currentCheckpointHeader(version: version, file: file) else { return true }
        if current.runID == incoming.runID {
            return incoming.updatedAt >= current.updatedAt
        }
        // A newly started run has a later start time. Older runs can finish
        // unwinding after cancellation, so their writes must be discarded.
        return incoming.startedAt > current.startedAt
    }

    private nonisolated static func writeCheckpoint<Payload: Codable>(
        _ checkpoint: ScanCheckpoint<Payload>,
        version: Int,
        folder: URL?,
        file: URL,
        name: String
    ) {
        do {
            if let folder {
                try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            }
            let envelope = CheckpointEnvelope(version: version, checkpoint: checkpoint)
            try JSONEncoder().encode(envelope).write(to: file, options: [.atomic])
            lastWrittenHeaders[file.path] = CheckpointHeader(
                runID: checkpoint.runID, startedAt: checkpoint.startedAt, updatedAt: checkpoint.updatedAt
            )
        } catch {
            lastWrittenHeaders[file.path] = nil
            AppLog.data.error("Saving checkpoint \(name, privacy: .public) failed: \(error.localizedDescription, privacy: .public)")
        }
    }
}
