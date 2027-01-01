import Foundation
import SwiftData

/// What the user chose for one photo in one swipe deck.
enum SwipeDeckDecision: String, Sendable {
    case keep
    case skip
    case album
    /// Marked for deletion. Nothing is deleted until the user confirms.
    case marked
    /// Live Photo deck: convert to a still.
    case convert
    /// Live Photo deck: keep as a Live Photo.
    case keepLive
}

/// One decision in one saved swipe deck. A deck (All Media, Blurry, the Live
/// Photo review, ...) remembers its decisions across app quits until the user
/// resets swipe sessions in Settings or starts a finished deck over.
///
/// `SwipeRecord` stays the app-wide swipe history ("Not Swiped Yet"). This
/// table is per deck, and it also holds the photos marked for deletion, which
/// `SwipeRecord` leaves out on purpose.
@Model
final class SwipeDeckEntry {
    /// `SwipeFilter.deckKey`, or the key a Cleanup tool passes for its deck.
    var deckKey: String
    var assetLocalIdentifier: String
    /// `SwipeDeckDecision` raw value.
    var decision: String
    var decidedAt: Date

    init(deckKey: String, assetLocalIdentifier: String, decision: SwipeDeckDecision, decidedAt: Date = .now) {
        self.deckKey = deckKey
        self.assetLocalIdentifier = assetLocalIdentifier
        self.decision = decision.rawValue
        self.decidedAt = decidedAt
    }

    var deckDecision: SwipeDeckDecision? { SwipeDeckDecision(rawValue: decision) }
}

/// The values of one `SwipeDeckEntry` row. Safe to hold across an `await` or a
/// delete, where reading the row itself can trap.
struct SavedSwipeDecision: Sendable, Equatable {
    let assetId: String
    let decision: SwipeDeckDecision
}

/// Reads and writes `SwipeDeckEntry` rows. Saves at once, so a quit or a crash
/// keeps every decision made so far.
@MainActor
enum SwipeDeckStore {
    /// The deck key of the Live Photo convert review.
    static let livePhotosKey = "livePhotos"

    /// Every decision in the deck, oldest first.
    static func decisions(deckKey: String, context: ModelContext) -> [SwipeDeckEntry] {
        let descriptor = FetchDescriptor<SwipeDeckEntry>(predicate: #Predicate { $0.deckKey == deckKey })
        return ((try? context.fetch(descriptor)) ?? []).sorted { $0.decidedAt < $1.decidedAt }
    }

    /// `decisions`, copied out of the store. A row this version cannot read is
    /// left out, so its photo comes back for review instead of staying hidden.
    static func savedDecisions(deckKey: String, context: ModelContext) -> [SavedSwipeDecision] {
        decisions(deckKey: deckKey, context: context).compactMap { entry in
            entry.deckDecision.map { SavedSwipeDecision(assetId: entry.assetLocalIdentifier, decision: $0) }
        }
    }

    /// Saves one decision, replacing an earlier one for the same photo in this
    /// deck. Anything but a delete mark also clears that photo's delete marks in
    /// other decks: a keep, file or skip always wins over an earlier mark, so a
    /// photo kept here is never deleted from a deck the user left for later.
    /// Returns false when the store could not save.
    @discardableResult
    static func record(_ decision: SwipeDeckDecision, assetId: String, deckKey: String, context: ModelContext) -> Bool {
        let marked = SwipeDeckDecision.marked.rawValue
        let existing = (try? context.fetch(FetchDescriptor<SwipeDeckEntry>(
            predicate: #Predicate { $0.assetLocalIdentifier == assetId }
        ))) ?? []
        for entry in existing where entry.deckKey == deckKey || (decision != .marked && entry.decision == marked) {
            context.delete(entry)
        }
        context.insert(SwipeDeckEntry(deckKey: deckKey, assetLocalIdentifier: assetId, decision: decision))
        return save(context)
    }

    /// Removes this deck's decisions for the given photos (an undo, an unmark).
    @discardableResult
    static func remove(
        assetIds: Set<String>, deckKey: String, context: ModelContext, matching decision: SwipeDeckDecision? = nil,
        fetch: (ModelContext, FetchDescriptor<SwipeDeckEntry>) throws -> [SwipeDeckEntry] = { try $0.fetch($1) }
    ) -> Bool {
        guard !assetIds.isEmpty else { return true }
        let ids = Array(assetIds)
        do {
            let entries = try fetch(context, FetchDescriptor<SwipeDeckEntry>(
                predicate: #Predicate { $0.deckKey == deckKey && ids.contains($0.assetLocalIdentifier) }
            ))
            for entry in entries where decision == nil || entry.deckDecision == decision {
                context.delete(entry)
            }
        } catch {
            AppLog.app.error("Reading swipe decisions for removal failed: \(error.localizedDescription, privacy: .public)")
            return false
        }
        return save(context)
    }

    /// A partial lookup can be followed by a permission upgrade before its
    /// result reaches the main actor. Only a full-access lookup can prove loss.
    static func pruneMissingMarks(requested: Set<String>, found: Set<String>, hadFullAccess: Bool, context: ModelContext) {
        guard hadFullAccess, SavedScanStore.canTrustLibrary() else { return }
        removeEverywhere(assetIds: requested.subtracting(found), context: context)
    }

    /// Removes the photos from every deck: they left the library.
    @discardableResult
    static func removeEverywhere(assetIds: Set<String>, context: ModelContext) -> Bool {
        guard !assetIds.isEmpty else { return true }
        let ids = Array(assetIds)
        let entries = (try? context.fetch(FetchDescriptor<SwipeDeckEntry>(
            predicate: #Predicate { ids.contains($0.assetLocalIdentifier) }
        ))) ?? []
        entries.forEach(context.delete)
        return save(context)
    }

    /// Removes every decision of one kind from the deck ("Keep All Items" drops
    /// the delete marks; "Start Over" drops the rest).
    static func remove(_ kinds: Set<SwipeDeckDecision>, deckKey: String, context: ModelContext) {
        for entry in decisions(deckKey: deckKey, context: context) {
            if let kind = entry.deckDecision, kinds.contains(kind) { context.delete(entry) }
        }
        save(context)
    }

    /// The photos this deck has marked for deletion.
    static func markedIds(deckKey: String, context: ModelContext) -> Set<String> {
        let marked = SwipeDeckDecision.marked.rawValue
        let entries = (try? context.fetch(FetchDescriptor<SwipeDeckEntry>(
            predicate: #Predicate { $0.deckKey == deckKey && $0.decision == marked }
        ))) ?? []
        return Set(entries.map(\.assetLocalIdentifier))
    }

    /// Photos marked for deletion, per deck. Drives the "N marked" line on the
    /// Swipe home cards.
    static func markedByDeck(context: ModelContext) -> [String: Set<String>] {
        let marked = SwipeDeckDecision.marked.rawValue
        let entries = (try? context.fetch(FetchDescriptor<SwipeDeckEntry>(
            predicate: #Predicate { $0.decision == marked }
        ))) ?? []
        return entries.reduce(into: [:]) { $0[$1.deckKey, default: []].insert($1.assetLocalIdentifier) }
    }

    @discardableResult
    private static func save(_ context: ModelContext) -> Bool {
        do {
            try context.save()
            return true
        } catch {
            AppLog.app.error("Saving a swipe deck decision failed: \(error.localizedDescription, privacy: .public)")
            return false
        }
    }
}
