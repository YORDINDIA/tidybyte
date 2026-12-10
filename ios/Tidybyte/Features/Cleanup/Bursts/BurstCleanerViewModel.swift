import SwiftUI

@Observable
@MainActor
final class BurstCleanerViewModel {
    var groups: [BurstGroup] = [] {
        didSet {
            updateDerivedTotals()
            refreshSortedGroups()
            saveChoices()
        }
    }
    /// Display order. The sort is stable, so Most Items keeps the stored
    /// order between equal groups, and a group a delete shrank moves down.
    var groupSortOrder: GroupSortOrder = .mostItems {
        didSet { refreshSortedGroups() }
    }
    /// Cached: the list reads it on every render, and only a change to the
    /// groups or the order can change it.
    private(set) var sortedGroups: [BurstGroup] = []

    private func refreshSortedGroups() {
        sortedGroups = groupSortOrder.sorted(groups) { $0.assets }
    }
    var isLoading = true
    private(set) var hasLoadedGroups = false
    var selectedForDeletion: Set<String> = [] {
        didSet { saveChoices() }
    }
    var errorMessage: String?
    var statusMessage: String?
    var isDeleting = false

    /// Group ids where the user explicitly picked a best frame via `setBest`.
    /// `refresh()` keeps those stored picks instead of recomputing them
    /// (LF-01); `BestAssetSelector` remains the fallback for untouched groups.
    private(set) var manuallySetBest: Set<String> = [] {
        didSet { saveChoices() }
    }

    /// Group ids where the user interacted (toggled selection or set best).
    /// `deleteSelected()`/`refresh()` only re-arm non-best frames for groups the
    /// user never touched, so explicit keep/deselect choices survive (LF-02).
    private(set) var touchedGroups: Set<String> = [] {
        didSet { saveChoices() }
    }

    /// When the stored burst choices were last written or restored.
    private(set) var savedScanDate: Date?

    // MARK: - Saved choices

    static let savedName = "bursts"

    /// The user's choices. Bursts are read again from the library on every
    /// load (it is fast), so only the choices are saved.
    struct SavedChoices: Codable, Sendable {
        let selected: Set<String>
        let touchedGroups: Set<String>
        /// Group id → the best frame the user picked.
        let manualBests: [String: String]
    }

    private func saveChoices() {
        // Nothing is decided before the first load; saving then would wipe the
        // file. Limited access shows only some bursts: saving that would too.
        guard hasLoadedGroups, SavedScanStore.canTrustLibrary() else { return }
        let bests = Dictionary(
            groups.filter { manuallySetBest.contains($0.id) }.map { ($0.id, $0.bestAssetId) },
            uniquingKeysWith: { first, _ in first }
        )
        SavedScanStore.save(
            SavedChoices(selected: selectedForDeletion, touchedGroups: touchedGroups, manualBests: bests),
            name: Self.savedName
        )
        savedScanDate = .now
    }

    /// The first load after a launch puts the saved choices back: picked best
    /// frames that still exist, and the picks of groups the user touched.
    /// Untouched groups get the usual suggestion, as on a refresh.
    private func applySavedChoices(_ saved: SavedChoices) {
        let groupIds = Set(groups.map(\.id))
        // Only a picked frame that is still in its group stays the user's pick.
        var pickedGroups: Set<String> = []
        groups = groups.map { group in
            var group = group
            if let best = saved.manualBests[group.id], group.assets.contains(where: { $0.id == best }) {
                group.bestAssetId = best
                pickedGroups.insert(group.id)
            }
            return group
        }
        manuallySetBest = pickedGroups
        touchedGroups = saved.touchedGroups.intersection(groupIds)
        selectedForDeletion = Self.mergedSelection(
            oldSelection: saved.selected,
            survivingIds: Set(groups.flatMap { $0.assets.map(\.id) }),
            touchedGroups: touchedGroups,
            groups: groups
        )
    }

    private let fetchBursts: @Sendable () async -> [String: [AssetSummary]]
    /// The in-flight load or refresh. A second call waits for it instead of
    /// starting a second fetch, so the two cannot apply results out of order.
    private var fetchTask: Task<Void, Never>?

    init(fetchBursts: @escaping @Sendable () async -> [String: [AssetSummary]] = {
        await PhotoLibraryService.shared.fetchBurstPhotos()
    }) {
        self.fetchBursts = fetchBursts
    }

    var totalBurstCount: Int {
        groups.reduce(0) { $0 + $1.assets.count }
    }

    /// Frames Auto-Clean would suggest: all but the keeper, never a favorite.
    /// This is the passive "N removable" summary. It is NOT what Auto-Clean
    /// deletes — use `autoCleanArmedCount` for the confirm and the enable check.
    var deletableCount: Int { autoCleanIds.count }

    /// Exactly what Auto-Clean will really delete: untouched groups contribute
    /// their suggestions, touched groups only the user's surviving picks. The
    /// confirm count and the button's enable check must use this, or a touched
    /// group makes the alert over-count and leaves the button live for a
    /// zero-delete no-op.
    var autoCleanArmedCount: Int {
        Self.autoCleanArmedIds(
            groups: groups,
            touchedGroups: touchedGroups,
            selection: selectedForDeletion
        ).count
    }

    /// True when the armed set contains a favorite. Auto-Clean never suggests
    /// one, but an explicit Select All (or a manual pick) arms it — and the
    /// confirm must not then promise "Favorites are kept".
    var autoCleanArmedIncludesFavorite: Bool {
        let armed = Self.autoCleanArmedIds(
            groups: groups,
            touchedGroups: touchedGroups,
            selection: selectedForDeletion
        )
        return groups.contains { group in
            group.assets.contains { armed.contains($0.id) && $0.isFavorite }
        }
    }

    var allNonBestSelected: Bool {
        !nonBestIds.isEmpty && nonBestIds.isSubset(of: selectedForDeletion)
    }

    /// Select All: every frame but the keepers (favorites included: this is an
    /// explicit choice). Counts as touching every group, so a refresh keeps it.
    func selectAllNonBest() {
        selectedForDeletion.formUnion(nonBestIds)
        touchedGroups.formUnion(groups.map(\.id))
    }

    func deselectAll() {
        selectedForDeletion.removeAll()
        touchedGroups.formUnion(groups.map(\.id))
    }

    /// Totals derived from `groups`. Stored, because the view reads them on
    /// every render and `groups` changes far less often.
    private(set) var savingsBytes: Int64 = 0
    /// Exactly what Auto-Clean deletes: in every burst, all frames but the
    /// starred keeper, never a favorite. This is the SUGGESTION set — the
    /// delete itself arms `autoCleanArmedIds` (see `autoCleanArmedCount`), which
    /// differs for a touched group.
    private(set) var autoCleanIds: Set<String> = []
    private var nonBestIds: Set<String> = []

    private func updateDerivedTotals() {
        var suggested = Set<String>(), nonBest = Set<String>(), bytes: Int64 = 0
        for group in groups {
            let groupSuggested = BurstSelectionPolicy.suggestedIds(in: group)
            suggested.formUnion(groupSuggested)
            nonBest.formUnion(Self.nonBestAssetIds(in: group))
            bytes += group.assets.filter { groupSuggested.contains($0.id) }.reduce(0) { $0 + $1.fileSize }
        }
        autoCleanIds = suggested
        nonBestIds = nonBest
        savingsBytes = bytes
    }

    var selectedSavingsBytes: Int64 {
        groups.reduce(Int64(0)) { total, group in
            total + group.assets.filter { selectedForDeletion.contains($0.id) }
                .reduce(0) { subtotal, asset in subtotal + asset.fileSize }
        }
    }

    var selectedCount: Int {
        selectedForDeletion.count
    }

    func loadIfNeeded() async {
        guard !hasLoadedGroups else { return }
        await load()
    }

    func load() async {
        await runFetch(showsLoading: true, preservingUserState: false)
    }

    /// Re-fetch without flipping `isLoading`, so existing content stays under the pull-to-refresh
    /// spinner. User best picks and explicit selection choices are preserved (LF-01).
    func refresh() async {
        await runFetch(showsLoading: false, preservingUserState: true)
    }

    /// Runs one fetch at a time. A call made while one is in flight waits for
    /// it and returns; it does not start a second fetch.
    private func runFetch(showsLoading: Bool, preservingUserState: Bool) async {
        if let fetchTask {
            await fetchTask.value
            return
        }
        let task = Task { [fetchBursts] in
            if showsLoading { isLoading = true }
            errorMessage = nil
            let burstGroups = await fetchBursts()
            // The first load after a launch puts the saved choices back.
            let savedRecord = hasLoadedGroups || !SavedScanStore.canTrustLibrary()
                ? nil
                : await SavedScanStore.load(SavedChoices.self, name: Self.savedName)
            let saved = savedRecord?.payload
            savedScanDate = savedRecord?.savedAt
            apply(BurstSelectionPolicy.rebuildGroups(from: burstGroups), preservingUserState: preservingUserState, saved: saved)
            hasLoadedGroups = true
            isLoading = false
        }
        fetchTask = task
        await task.value
        fetchTask = nil
    }

    /// Shared load/refresh pipeline (de-slop D3). On a fresh load, non-best
    /// frames are pre-selected. On a refresh, selection is merged against the
    /// previous state so explicit deselects/selects survive (LF-01).
    private func apply(_ newGroups: [BurstGroup], preservingUserState: Bool, saved: SavedChoices? = nil) {
        guard preservingUserState else {
            groups = newGroups
            if let saved {
                applySavedChoices(saved)
            } else {
                selectNonBestFrames()
            }
            return
        }
        let oldGroups = groups
        let oldGroupIds = Set(oldGroups.map(\.id))
        let oldSelection = selectedForDeletion
        groups = Self.preservingManualBests(in: newGroups, oldGroups: oldGroups, manuallySetBest: manuallySetBest)
        let survivingIds = Set(groups.flatMap { $0.assets.map(\.id) })
        // Groups that just appeared get the default treatment; everything else
        // keeps exactly what the user chose.
        let newlyAppearedIds = Set(newGroups.map(\.id)).subtracting(oldGroupIds)
        selectedForDeletion = Self.mergedSelection(
            oldSelection: oldSelection,
            survivingIds: survivingIds,
            touchedGroups: touchedGroups.subtracting(newlyAppearedIds),
            groups: groups
        )
    }

    func toggleSelection(_ assetId: String) {
        selectedForDeletion.toggle(assetId)
        if let group = groups.first(where: { $0.assets.contains(where: { $0.id == assetId }) }) {
            touchedGroups.insert(group.id)
        }
    }

    /// Every frame in the burst except the keeper is marked.
    func isGroupSelected(_ group: BurstGroup) -> Bool {
        SelectionState(ids: selectedForDeletion).isGroupMarked(group.assets.map(\.id), keeper: group.bestAssetId)
    }

    /// The burst's Select control: marks every frame but the keeper (favorites
    /// included, as Select All does), or clears them when all are marked.
    /// Touches the group, so a refresh keeps the choice.
    func toggleGroupSelection(_ group: BurstGroup) {
        // The current copy: "Keep as Best" may have moved the keeper since the caller read it.
        guard let group = groups.first(where: { $0.id == group.id }) else { return }
        var state = SelectionState(ids: selectedForDeletion)
        state.toggleGroup(group.assets.map(\.id), keeper: group.bestAssetId)
        selectedForDeletion = state.ids
        touchedGroups.insert(group.id)
    }

    /// Marks the frame as the group's best. The previous best is *not*
    /// force-inserted into the deletion set: if the user explicitly deselected
    /// it (or never armed it) it stays kept (LF-12). The new best is always
    /// removed from the deletion set.
    func setBest(assetId: String, in groupId: String) {
        guard let index = groups.firstIndex(where: { $0.id == groupId }),
              groups[index].assets.contains(where: { $0.id == assetId }) else { return }
        let oldBest = groups[index].bestAssetId
        guard oldBest != assetId else { return }
        groups[index].bestAssetId = assetId
        manuallySetBest.insert(groupId)
        touchedGroups.insert(groupId)

        selectedForDeletion.remove(assetId)
        // oldBest stays in (or out of) the selection exactly as the user left it.
    }

    /// Returns how many frames PhotoKit really deleted (0 on a decline, a
    /// failure, or ids that were already gone).
    @discardableResult
    func deleteSelected() async -> Int {
        guard !selectedForDeletion.isEmpty, !isDeleting else { return 0 }
        errorMessage = nil
        isDeleting = true
        defer { isDeleting = false }
        // D7: capture BOTH the deleted set and the user's selection BEFORE the
        // await. Snapshotting after the delete let toggles made during the
        // deletion window be treated as deleted — frames vanished from the UI
        // while still existing in the library.
        let deleted = selectedForDeletion
        let oldSelection = selectedForDeletion
        // Sizes captured before the await (the frames are gone afterwards).
        let sizeById = groups.reduce(into: [String: Int64]()) { result, group in
            for asset in group.assets { result[asset.id] = asset.fileSize }
        }
        let outcome = await CleanupDeletion.delete(
            requestedIds: deleted,
            kind: .bursts,
            sizeById: sizeById,
            apply: { applyPostDeleteState(removed: $0, previousSelection: oldSelection) }
        )
        errorMessage = outcome.errorMessage
        return outcome.deleted.count
    }

    /// The notice for bursts that shrank to a single frame — `nil` when none
    /// did, so a delete that collapses nothing leaves any earlier message alone.
    ///
    /// Singular and plural are separate keys: the singular reads as a sentence
    /// ("1 burst …"), so it cannot share a counted template.
    static func collapseNotice(burstCount: Int) -> String? {
        switch burstCount {
        case 0: nil
        case 1: L10n.string("1 burst cleaned down to a single photo.")
        default: L10n.format("%lld bursts cleaned down to single photos.", burstCount)
        }
    }

    /// Shared post-delete pipeline: collapses groups, re-picks keepers, and
    /// merges the surviving selection (used by both full success and partial
    /// failure so the UI state matches the library in every path).
    private func applyPostDeleteState(removed: Set<String>, previousSelection: Set<String>) {
        var collapsedToSingleFrame = 0
        groups = groups.compactMap { group in
            let remaining = group.assets.filter { !removed.contains($0.id) }
            guard remaining.count > 1 else {
                if remaining.count == 1 { collapsedToSingleFrame += 1 }
                manuallySetBest.remove(group.id)
                return nil
            }
            let bestAssetId: String
            if remaining.contains(where: { $0.id == group.bestAssetId }) {
                bestAssetId = group.bestAssetId
            } else {
                // The manually picked frame left the group: the fallback
                // re-pick is automatic, so drop the "your choice" flag.
                manuallySetBest.remove(group.id)
                guard let newBest = BestAssetSelector.bestByMetadata(from: remaining) else {
                    return nil
                }
                bestAssetId = newBest.id
            }
            return BurstGroup(id: group.id, assets: remaining, bestAssetId: bestAssetId)
        }
        // Bursts reduced to a single frame are no longer "bursts" and drop out
        // of the list; let the user know rather than having them silently vanish.
        if let notice = Self.collapseNotice(burstCount: collapsedToSingleFrame) {
            statusMessage = notice
        }
        // LF-02: never blanket re-select. Untouched groups get all non-best
        // re-armed; touched groups keep exactly the user's surviving choices.
        let survivingIds = Set(groups.flatMap { $0.assets.map(\.id) })
        selectedForDeletion = Self.mergedSelection(
            oldSelection: previousSelection,
            survivingIds: survivingIds,
            touchedGroups: touchedGroups,
            groups: groups
        )
    }

    /// Exactly what Auto-Clean arms: untouched groups contribute their
    /// suggestions; touched groups contribute only the user's surviving picks,
    /// so a frame the user explicitly kept is never re-armed. Pure for tests.
    static func autoCleanArmedIds(
        groups: [BurstGroup],
        touchedGroups: Set<String>,
        selection: Set<String>
    ) -> Set<String> {
        groups.reduce(into: Set<String>()) { armed, group in
            if touchedGroups.contains(group.id) {
                armed.formUnion(selection.intersection(group.assets.map(\.id)).subtracting([group.bestAssetId]))
            } else {
                armed.formUnion(BurstSelectionPolicy.suggestedIds(in: group))
            }
        }
    }

    /// Deletes the armed set through the shared pipeline. Returns how many
    /// frames really left the library (0 on a decline or a failure).
    @discardableResult
    func autoCleanAll() async -> Int {
        let previousSelection = selectedForDeletion
        let armed = Self.autoCleanArmedIds(
            groups: groups,
            touchedGroups: touchedGroups,
            selection: previousSelection
        )
        guard !armed.isEmpty else { return 0 }
        selectedForDeletion = armed
        let removed = await deleteSelected()
        if removed == 0 {
            let survivors = Set(groups.flatMap { $0.assets.map(\.id) })
            selectedForDeletion = previousSelection.intersection(survivors)
        }
        return removed
    }

    /// Deletes a single burst frame (used by the in-preview Delete action),
    /// rebuilding its group and dropping the group if it collapses to a single
    /// frame. Other groups' selections are left untouched.
    func deleteAsset(
        id: String,
        fromGroup groupId: String,
        performDelete: @MainActor ([String]) async throws -> PhotoDeletionOutcome = {
            try await PhotoLibraryService.shared.deleteAssets(identifiers: $0)
        }
    ) async -> Bool {
        guard !isDeleting else { return !groups.contains(where: { $0.assets.contains(where: { $0.id == id }) }) }
        errorMessage = nil
        isDeleting = true
        defer { isDeleting = false }
        let sizeById = groups.reduce(into: [String: Int64]()) { result, group in
            for asset in group.assets { result[asset.id] = asset.fileSize }
        }
        let outcome = await CleanupDeletion.delete(
            requestedIds: [id],
            kind: .bursts,
            sizeById: sizeById,
            performDelete: performDelete,
            apply: { deletedIds in
                guard deletedIds.contains(id) else { return }
                selectedForDeletion.remove(id)
                guard let index = groups.firstIndex(where: { $0.id == groupId }) else { return }
                let remaining = groups[index].assets.filter { $0.id != id }
                if remaining.count > 1 {
                    let bestAssetId: String
                    if remaining.contains(where: { $0.id == groups[index].bestAssetId }) {
                        bestAssetId = groups[index].bestAssetId
                    } else {
                        // The manually picked frame was deleted: the fallback
                        // re-pick is automatic, so drop the "your choice" flag.
                        // `remaining` holds at least two frames, so the ladder
                        // always has a winner.
                        manuallySetBest.remove(groupId)
                        bestAssetId = (BestAssetSelector.bestByMetadata(from: remaining) ?? remaining[0]).id
                    }
                    groups[index] = BurstGroup(id: groupId, assets: remaining, bestAssetId: bestAssetId)
                } else {
                    // No longer a burst once it's down to one frame — drop the group,
                    // and say so: an auto-clean route emits this same notice, so the
                    // row vanishing must not depend on which button was pressed.
                    // Derived from what is left rather than hardcoded to 1: an
                    // empty remainder is a group that simply went away, which
                    // claims nothing.
                    for asset in remaining { selectedForDeletion.remove(asset.id) }
                    manuallySetBest.remove(groupId)
                    groups.remove(at: index)
                    // Nil-preserving, like `applyPostDeleteState`: an empty
                    // remainder is a group that simply went away and claims
                    // nothing, so it must not clear a collapse notice an earlier
                    // frame in the same batch already posted.
                    if let notice = Self.collapseNotice(burstCount: remaining.count) {
                        statusMessage = notice
                    }
                }
            }
        )
        errorMessage = outcome.errorMessage
        return !groups.contains(where: { $0.assets.contains(where: { $0.id == id }) })
    }

    // MARK: - Selection helpers

    private func selectNonBestFrames() {
        selectedForDeletion = groups.reduce(into: Set<String>()) { result, group in
            result.formUnion(BurstSelectionPolicy.suggestedIds(in: group))
        }
    }

    /// Merges a previous selection into the current survivor set (LF-01/LF-02):
    /// the user's explicit picks survive by intersection, and non-best frames
    /// are (re-)armed only for groups the user never interacted with.
    static func mergedSelection(
        oldSelection: Set<String>,
        survivingIds: Set<String>,
        touchedGroups: Set<String>,
        groups: [BurstGroup]
    ) -> Set<String> {
        var merged = oldSelection.intersection(survivingIds)
        for group in groups where !touchedGroups.contains(group.id) {
            merged.formUnion(BurstSelectionPolicy.suggestedIds(in: group))
        }
        // A keeper is never marked. A refresh can move the best to a frame the
        // user had already marked (a favorite or a Photos pick), so drop it here.
        merged.subtract(groups.map(\.bestAssetId))
        return merged
    }

    /// Carries a user's manually-set best frames across a refresh, as long as
    /// the picked frame still exists in the freshly-fetched group (LF-01).
    static func preservingManualBests(
        in newGroups: [BurstGroup],
        oldGroups: [BurstGroup],
        manuallySetBest: Set<String>
    ) -> [BurstGroup] {
        guard !manuallySetBest.isEmpty else { return newGroups }
        var keepers: [String: String] = [:]
        for group in oldGroups where manuallySetBest.contains(group.id) && keepers[group.id] == nil {
            keepers[group.id] = group.bestAssetId
        }
        return newGroups.map { group in
            guard let oldBest = keepers[group.id],
                  group.assets.contains(where: { $0.id == oldBest })
            else { return group }
            return BurstGroup(id: group.id, assets: group.assets, bestAssetId: oldBest)
        }
    }

    private static func nonBestAssetIds(in group: BurstGroup) -> Set<String> {
        Set(group.assets.compactMap { $0.id == group.bestAssetId ? nil : $0.id })
    }
}
