import Foundation

/// Shared "mark for deletion" selection rules for the Duplicates and Similar
/// Photos tools (de-slop: both finder view models previously duplicated this
/// logic). A small value type over `Set<String>` — the view models keep their
/// public `selectedForDeletion` set (pinned by tests and used in SwiftUI
/// bindings) and funnel every mutation through this helper so the two tools
/// behave identically. Bursts keeps its own selection flow but shares
/// `selectNonBest` and the group Select (`toggleGroup`).
struct SelectionState {
    private(set) var ids: Set<String> = []

    init(ids: Set<String> = []) {
        self.ids = ids
    }

    mutating func toggle(_ id: String) {
        ids.toggle(id)
    }

    /// After a group's best asset changes, the new best leaves the deletion set.
    /// The previous best stays as the user left it, so a group can keep several
    /// photos instead of forcing a single survivor.
    mutating func setBest(newBest: String, oldBest: String, groupAssets _: [AssetSummary]) {
        guard newBest != oldBest else { return }
        ids.remove(newBest)
    }

    /// The group header's Select: every asset but the keeper is marked.
    func isGroupMarked(_ assetIds: [String], keeper: String) -> Bool {
        let extras = assetIds.filter { $0 != keeper }
        return !extras.isEmpty && extras.allSatisfy(ids.contains)
    }

    /// Marks every asset in the group but the keeper, favorites included (an
    /// explicit choice for one group), or clears them when all are marked. The
    /// keeper never stays marked.
    mutating func toggleGroup(_ assetIds: [String], keeper: String) {
        let extras = Set(assetIds).subtracting([keeper])
        if isGroupMarked(assetIds, keeper: keeper) {
            ids.subtract(extras)
        } else {
            ids.formUnion(extras)
        }
        ids.remove(keeper)
    }

    /// Suggested selection: every non-best asset across groups, except
    /// favorites. A favorite is never marked for deletion unless the user
    /// taps it.
    mutating func selectNonBest(assets: [AssetSummary], bestAssetId: String) {
        for asset in assets where asset.id != bestAssetId && !asset.isFavorite {
            ids.insert(asset.id)
        }
    }
}
