import Foundation
import Photos

/// Counts shown on the People screen.
struct PeopleStatus: Equatable, Sendable {
    let photosScanned: Int
    let faces: Int
}

/// Faces the scan found to look like one person. The best face covers the group.
struct PeopleSeedGroup: Identifiable, Hashable, Sendable {
    /// Best face first.
    let faces: [FaceItem]
    var id: String { faces[0].key }
    var cover: FaceItem { faces[0] }
}

/// A saved person with photos that may be new. Opening it runs the confirm loop from the saved confirmed faces.
struct PeopleSuggestion: Identifiable, Hashable, Sendable {
    let person: FaceStore.PersonRecord
    /// Distinct photos that are not decided yet and look like the person.
    let newPhotoCount: Int
    /// The saved confirmed faces. They seed the confirm loop.
    let confirmed: [FaceItem]
    var id: UUID { person.id }

    /// The top page needs at least this many matches, or there is no suggestion.
    static let minimumTopMatches = 3

    /// The count of undecided photos with a face within `threshold`, or nil when the top page of
    /// `ranking` (nearest first) has too few matches.
    static func newPhotoCount(ranking: [FaceItem], decidedAssets: Set<String>, threshold: Float) -> Int? {
        let fresh = ranking.filter { !decidedAssets.contains($0.assetId) }
        func isMatch(_ face: FaceItem) -> Bool {
            (face.distance ?? .greatestFiniteMagnitude) <= threshold
        }
        guard fresh.prefix(PersonConfirmSession.pageSize).filter(isMatch).count >= minimumTopMatches else { return nil }
        return Set(fresh.filter(isMatch).map(\.assetId)).count
    }
}

/// What the People screens need from the index. Tests use a fake.
protocol PeopleServing: Sendable {
    func status() async -> PeopleStatus
    func scan(progress: @escaping @Sendable (Double) -> Void) async throws -> PeopleScanner.Summary
    /// Every indexed face, newest photo first.
    func allFaces() async -> [FaceItem]
    func seedGroups() async throws -> [PeopleSeedGroup]
    /// Every indexed face outside `confirmed`, nearest to the confirmed set first.
    func rank(confirmed: [FaceItem]) async throws -> [FaceItem]
    /// The saved person whose confirmed faces overlap `keys` most. nil when none does.
    func savedPerson(overlapping keys: [String]) async -> FaceStore.PersonRecord?
    /// Saved people who have an album and whose ranking shows photos that may be new.
    func suggestions() async throws -> [PeopleSuggestion]
    func savePerson(_ person: FaceStore.PersonRecord) async throws
    func deleteAllFaceData() async
}

/// A scan was refused because People (Beta) is off, or because Photos access is not full.
enum PeopleServiceError: Error, Equatable {
    case turnedOff
    case needsFullAccess
}

actor PeopleService: PeopleServing {
    /// Faces per matrix pass when ranking.
    static let rankBlock = 2_048

    private let store: FaceStore
    private let library: PeopleLibrary
    private let scanner: PeopleScanner
    private let isEnabled: @Sendable () -> Bool
    private let hasFullAccess: @Sendable () -> Bool
    private let albumExists: @Sendable (UUID) async -> Bool
    /// Seed groups and the store generation they were computed from.
    private var seedCache: (generation: Int, groups: [PeopleSeedGroup])?
    /// Seed computations run by this service. Tests read it to confirm the cache.
    private(set) var seedComputations = 0
    /// The running scan. The service owns it: leaving the People screen does not stop it, and deleting the data does.
    private var scanTask: Task<PeopleScanner.Summary, Error>?

    /// `isEnabled` gates every scan. `hasFullAccess` gates scans and pruning: limited access lists only some photos.
    /// `albumExists` tells whether a person already has an album.
    init(library: PeopleLibrary, store: FaceStore, isEnabled: @escaping @Sendable () -> Bool,
         hasFullAccess: @escaping @Sendable () -> Bool,
         albumExists: @escaping @Sendable (UUID) async -> Bool = { _ in false }) {
        self.library = library
        self.store = store
        self.isEnabled = isEnabled
        self.hasFullAccess = hasFullAccess
        self.albumExists = albumExists
        scanner = PeopleScanner(library: library, store: store)
    }

    func status() async -> PeopleStatus {
        await pruneDeleted()
        return PeopleStatus(photosScanned: await store.assetIdsScanned.count, faces: await store.faceCount)
    }

    /// Runs the scan in a task that the service owns. A second call joins the running scan.
    func scan(progress: @escaping @Sendable (Double) -> Void) async throws -> PeopleScanner.Summary {
        guard isEnabled() else { throw PeopleServiceError.turnedOff }
        guard hasFullAccess() else { throw PeopleServiceError.needsFullAccess }
        let task = scanTask ?? Task { [scanner] in try await scanner.scan(progress: progress) }
        scanTask = task
        defer { if scanTask == task { scanTask = nil } }
        // Cancelling the caller cancels the scan. Leaving the screen is not a cancel.
        return try await withTaskCancellationHandler {
            try await task.value
        } onCancel: {
            task.cancel()
        }
    }

    func allFaces() async -> [FaceItem] {
        await pruneDeleted()
        return await store.faces()
    }

    /// Reuses the groups until the store's faces change. The first call computes them.
    func seedGroups() async throws -> [PeopleSeedGroup] {
        await pruneDeleted()
        let generation = await store.generation
        if let seedCache, seedCache.generation == generation {
            return seedCache.groups
        }
        seedComputations += 1
        let groups = try await computeSeedGroups()
        seedCache = (generation, groups)
        return groups
    }

    private func computeSeedGroups() async throws -> [PeopleSeedGroup] {
        let best = await store.faces().sorted { $0.quality > $1.quality }.prefix(FaceRanker.seedInputCap)
        let (faces, values) = try await store.vectors(forKeys: best.map(\.key))
        return FaceRanker.seedGroups(vectors: values, qualities: faces.map(\.quality), count: faces.count)
            .map { positions in PeopleSeedGroup(faces: positions.map { faces[$0] }) }
    }

    func rank(confirmed: [FaceItem]) async throws -> [FaceItem] {
        let seeds = try await store.vectors(forKeys: confirmed.map(\.key))
        guard !seeds.faces.isEmpty else { return [] }
        let excluded = Set(seeds.faces.map(\.key))
        var ranked: [FaceItem] = []
        try await store.forEachBlock(size: Self.rankBlock) { faces, values in
            let distances = FaceRanker.nearestSeedDistances(candidates: values, count: faces.count,
                                                            seeds: seeds.values, seedCount: seeds.faces.count)
            for (index, face) in faces.enumerated() where !excluded.contains(face.key) {
                var scored = face
                scored.distance = distances[index]
                ranked.append(scored)
            }
        }
        return ranked.sorted { ($0.distance ?? .greatestFiniteMagnitude, $0.key) < ($1.distance ?? .greatestFiniteMagnitude, $1.key) }
    }

    func savedPerson(overlapping keys: [String]) async -> FaceStore.PersonRecord? {
        let wanted = Set(keys)
        return await store.persons()
            .map { person in (person, person.confirmedKeys.filter { wanted.contains($0) }.count) }
            .filter { $0.1 > 0 }
            .max { $0.1 < $1.1 }?.0
    }

    func suggestions() async throws -> [PeopleSuggestion] {
        await pruneDeleted()
        let faces = await store.faces()
        let assetByKey = Dictionary(faces.map { ($0.key, $0.assetId) }, uniquingKeysWith: { first, _ in first })
        var result: [PeopleSuggestion] = []
        for person in await store.persons() {
            guard !person.name.isEmpty, !person.confirmedKeys.isEmpty, await albumExists(person.id) else { continue }
            let confirmedKeys = Set(person.confirmedKeys)
            let confirmed = faces.filter { confirmedKeys.contains($0.key) }
            // Photos with any confirmed or rejected face are not new, so they never count.
            let decided = Set((person.confirmedKeys + person.rejectedKeys).compactMap { assetByKey[$0] })
            let ranking = try await rank(confirmed: confirmed)
            if let count = PeopleSuggestion.newPhotoCount(ranking: ranking, decidedAssets: decided,
                                                          threshold: FaceRanker.defaultSeedCut) {
                result.append(PeopleSuggestion(person: person, newPhotoCount: count, confirmed: confirmed))
            }
        }
        return result
    }

    func savePerson(_ person: FaceStore.PersonRecord) async throws {
        try await store.savePerson(person)
    }

    /// Stops a running scan and waits for it to end, then deletes every face. No scan writes after this returns.
    func deleteAllFaceData() async {
        let running = scanTask
        running?.cancel()
        _ = try? await running?.value
        await store.deleteAll()
    }

    /// Drops the rows of photos that left the library, then compacts the file. Runs before People reads the index.
    /// Skipped without full access: limited access lists only some photos, so the rest would look deleted.
    private func pruneDeleted() async {
        guard hasFullAccess() else { return }
        let known = await store.assetIdsScanned
        let deleted = known.subtracting(await library.existingIds(Array(known)))
        guard !deleted.isEmpty else { return }
        try? await store.remove(assetIds: deleted)
        try? await store.compact()
    }
}

/// The app's People services. One store, so the scan, the People screens and Settings share its files.
enum PeopleServiceFactory {
    static let store = FaceStore(directory: URL.applicationSupportDirectory.appending(path: "Organize/People", directoryHint: .isDirectory))
    static let shared = PeopleService(
        library: PhotoLibraryService.shared,
        store: store,
        isEnabled: { AppPreferences.peopleBetaEnabled() },
        hasFullAccess: { PHPhotoLibrary.authorizationStatus(for: .readWrite) == .authorized },
        albumExists: { id in
            let directory = URL.applicationSupportDirectory.appending(path: "Organize", directoryHint: .isDirectory)
            let registry = OrganizeRegistry(directory: directory)
            return await registry.document.groups.contains { $0.key == "person.\(id.uuidString)" && !$0.albumIds.isEmpty }
        })
}
